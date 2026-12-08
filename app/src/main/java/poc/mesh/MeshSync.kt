package poc.mesh

import android.content.Context
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

private const val SIGNAL_PORT = 8765
private const val MAX_MSG = 256 * 1024 // libwebrtc's default SCTP max-message-size
private const val SYNC_INTERVAL_MS = 1000L // batch window: at most one sync message per second per node
private var webRtcReady = false

/**
 * Carries a [CrdtNode]'s sync messages over a WebRTC data channel (SCTP over DTLS, reliable and ordered).
 *
 * Signaling is one offer/answer swap over a plain TCP socket on the LAN: the host listens, the joiner
 * dials, and the socket is closed once the swap is done. ICE is non-trickle with no STUN/TURN, so only
 * host candidates are used and no internet or server is needed.
 *
 * Every [CrdtNode] call runs on [engine], so the document is only touched from one thread.
 * Once the channel is open, [CrdtNode.flush] runs every [SYNC_INTERVAL_MS]; writes and receives send nothing.
 */
class MeshSync(
    ctx: Context,
    private val role: String,
    private val hostIp: String?,
    private val engine: ScheduledExecutorService,
    private val stats: Stats,
) : Backend {
    private val node = CrdtNode(role, if (role == "host") "join" else "host", send = ::send)
    // The engine is single-threaded, and its tasks can't kill the thread (failures stay in their futures).
    private val engineThread = engine.submit(Callable { Thread.currentThread() }).get()
    private val gathered = CompletableFuture<Unit>()
    private val open = CompletableFuture<Unit>()
    private val factory: PeerConnectionFactory
    private val pc: PeerConnection
    private val dc: DataChannel

    init {
        if (!webRtcReady) {
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(ctx.applicationContext).createInitializationOptions())
            webRtcReady = true
        }
        factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        pc = factory.createPeerConnection(PeerConnection.RTCConfiguration(emptyList()), object : PeerConnection.Observer {
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) {
                if (s == PeerConnection.IceGatheringState.COMPLETE) gathered.complete(Unit)
            }
            override fun onConnectionChange(s: PeerConnection.PeerConnectionState) = stats.event("pc_$s")
            override fun onSignalingChange(s: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceCandidate(c: IceCandidate) {}
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>) {}
            override fun onAddStream(s: MediaStream) {}
            override fun onRemoveStream(s: MediaStream) {}
            override fun onDataChannel(d: DataChannel) {}
            override fun onRenegotiationNeeded() {}
        }) ?: error("createPeerConnection failed")
        // Pre-negotiated with the same id on both sides, so neither side waits for onDataChannel.
        dc = pc.createDataChannel("sync", DataChannel.Init().apply { ordered = true; negotiated = true; id = 0 })
        dc.registerObserver(object : DataChannel.Observer {
            override fun onMessage(b: DataChannel.Buffer) {
                val msg = ByteArray(b.data.remaining()).also { b.data.get(it) } // buffer is only valid during this call
                stats.msgsRx.incrementAndGet()
                stats.bytesRx.addAndGet(msg.size.toLong())
                // runCatching: execute() is rejected only once the run is shutting down.
                runCatching { engine.execute(stats.guarded("receive") { node.receive(msg); stats.peerSeq.set(node.peerSeq) }) }
            }
            override fun onStateChange() {
                stats.event("dc_${dc.state()}")
                if (dc.state() == DataChannel.State.OPEN) open.complete(Unit)
            }
            override fun onBufferedAmountChange(previous: Long) {}
        })
    }

    /** Signals, then blocks until the data channel is open. */
    fun connect() {
        if (role == "host") ServerSocket(SIGNAL_PORT).use { server ->
            server.soTimeout = 300_000
            server.accept().use { s ->
                val offer = sdp { pc.createOffer(it, MediaConstraints()) }!!
                DataOutputStream(s.getOutputStream()).writeUTF(setLocal(offer))
                sdp { pc.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, DataInputStream(s.getInputStream()).readUTF())) }
            }
        } else dial().use { s ->
            sdp { pc.setRemoteDescription(it, SessionDescription(SessionDescription.Type.OFFER, DataInputStream(s.getInputStream()).readUTF())) }
            val answer = sdp { pc.createAnswer(it, MediaConstraints()) }!!
            DataOutputStream(s.getOutputStream()).writeUTF(setLocal(answer))
        }
        open.get(30, TimeUnit.SECONDS)
        engine.scheduleAtFixedRate(stats.guarded("flush") { node.flush() }, 0, SYNC_INTERVAL_MS, TimeUnit.MILLISECONDS)
    }

    override fun update() {
        node.update()
        stats.opsLocal.set(node.seq.toLong())
    }

    override fun burst(n: Int) {
        node.burst(n)
        stats.opsLocal.set(node.seq.toLong())
    }

    // Database API for app code: see CrdtNode. Safe from any thread: each call runs on [engine] and blocks until done.
    fun put(key: String, value: String) = onEngine { node.put(key, value); stats.opsLocal.set(node.seq.toLong()) }
    fun delete(key: String) = onEngine { node.delete(key); stats.opsLocal.set(node.seq.toLong()) }
    fun get(key: String): String? = onEngine { node.get(key) }
    fun scan(prefix: String = ""): Map<String, String> = onEngine { node.scan(prefix) }

    /** Runs inline when already on [engine]: waiting on its own queue would deadlock. */
    private fun <T> onEngine(f: () -> T): T =
        if (Thread.currentThread() === engineThread) f()
        else try {
            engine.submit(Callable(f)).get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }

    /** Call only after [engine] has stopped, so nothing else is touching the document. */
    override fun close() {
        dc.unregisterObserver()
        dc.dispose()
        pc.dispose()
        factory.dispose()
        node.free()
    }

    // shortcut: no chunking or resend; a message over 256 KiB is counted as an error and the run is suspect.
    // Add chunking if send_failed ever shows up in a CSV.
    private fun send(msg: ByteArray) {
        val ok = msg.size <= MAX_MSG && dc.send(DataChannel.Buffer(ByteBuffer.wrap(msg), true))
        if (!ok) {
            stats.errors.incrementAndGet()
            stats.event("send_failed_${msg.size}B")
        }
        stats.msgsTx.incrementAndGet()
        stats.bytesTx.addAndGet(msg.size.toLong())
    }

    /** The joiner may start first, so keep retrying for ~5 min. */
    private fun dial(): Socket {
        repeat(150) {
            try {
                return Socket(hostIp ?: error("join needs --es peer <host ip>"), SIGNAL_PORT)
            } catch (e: IOException) {
                Thread.sleep(2000)
            }
        }
        error("could not reach host $hostIp:$SIGNAL_PORT")
    }

    /** Sets the local description and waits for ICE gathering, so the SDP carries every candidate. */
    private fun setLocal(d: SessionDescription): String {
        sdp { pc.setLocalDescription(it, d) }
        gathered.get(30, TimeUnit.SECONDS)
        return pc.localDescription.description
    }

    /** Turns WebRTC's callback-style SDP calls into a blocking call. Returns the description for create*, null for set*. */
    private fun sdp(call: (SdpObserver) -> Unit): SessionDescription? {
        val f = CompletableFuture<SessionDescription?>()
        call(object : SdpObserver {
            override fun onCreateSuccess(d: SessionDescription) { f.complete(d) }
            override fun onSetSuccess() { f.complete(null) }
            override fun onCreateFailure(e: String) { f.completeExceptionally(IllegalStateException(e)) }
            override fun onSetFailure(e: String) { f.completeExceptionally(IllegalStateException(e)) }
        })
        return f.get(10, TimeUnit.SECONDS)
    }
}
