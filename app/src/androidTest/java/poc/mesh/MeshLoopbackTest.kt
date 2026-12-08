package poc.mesh

import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport

/**
 * Both peers in one process on one device: the real signaling socket, ICE, DTLS, SCTP and Automerge,
 * over the device's own interface instead of Wi-Fi. One clock for both sides, so one-way sync
 * latency can be measured directly. Results go to logcat under the tag "meshbench".
 */
@RunWith(AndroidJUnit4::class)
class MeshLoopbackTest {
    private fun report(line: String) = Log.i("meshbench", line)

    @Test
    fun twoPeersConnectSyncAndConverge() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val hostEngine = Executors.newSingleThreadScheduledExecutor()
        val joinEngine = Executors.newSingleThreadScheduledExecutor()
        val hs = Stats()
        val js = Stats()
        val host = MeshSync(ctx, "host", null, hostEngine, hs)
        val join = MeshSync(ctx, "join", "127.0.0.1", joinEngine, js)

        val t0 = SystemClock.elapsedRealtime()
        val hostConnect = Executors.newSingleThreadExecutor().submit { host.connect() }
        join.connect()
        hostConnect.get(60, TimeUnit.SECONDS)
        report("connect_ms=${SystemClock.elapsedRealtime() - t0}")
        waitUntil(10_000) { hs.msgsRx.get() > 0 && js.msgsRx.get() > 0 } // initial sync exchange done

        // One-way latency: host commits one op, wait until the joiner has applied it. Sequential, no load.
        // Includes the wait for the next 1 s sync tick, so expect about 0-1 s.
        val lat = LongArray(20)
        for (i in lat.indices) {
            val t = System.nanoTime()
            hostEngine.submit { host.update() }.get()
            val target = hs.opsLocal.get()
            waitUntil(5_000) { js.peerSeq.get() >= target }
            lat[i] = System.nanoTime() - t
        }
        lat.sort()
        report("latency_ms min=${lat[0] / 1_000_000} p50=${lat[10] / 1_000_000} max=${lat[19] / 1_000_000} n=20")

        // Profile 1: 5 ops/s per node for 60 s. CPU covers both nodes plus the test harness.
        val before = snapshot(hs, js)
        val cpu0 = Process.getElapsedCpuTime()
        val wall0 = SystemClock.elapsedRealtime()
        val tickH = hostEngine.scheduleAtFixedRate(hs.guarded("update") { host.update() }, 0, 200, TimeUnit.MILLISECONDS)
        val tickJ = joinEngine.scheduleAtFixedRate(js.guarded("update") { join.update() }, 0, 200, TimeUnit.MILLISECONDS)
        Thread.sleep(60_000)
        tickH.cancel(false)
        tickJ.cancel(false)
        val cpuMs = Process.getElapsedCpuTime() - cpu0
        val wallMs = SystemClock.elapsedRealtime() - wall0
        waitUntil(10_000) { js.peerSeq.get() == hs.opsLocal.get() && hs.peerSeq.get() == js.opsLocal.get() }
        val after = snapshot(hs, js)
        val ops = after[0] - before[0]
        report("continuous ops=$ops msgs=${after[1] - before[1]} payload_bytes=${after[2] - before[2]} " +
            "bytes_per_op=${(after[2] - before[2]) / ops} cpu_ms=$cpuMs wall_ms=$wallMs " +
            "cpu_pct_of_all_cores=${"%.2f".format(100.0 * cpuMs / wallMs / Runtime.getRuntime().availableProcessors())}")

        // Profile 2: a 500-op burst on both nodes at once, timed until both replicas hold everything.
        val b0 = snapshot(hs, js)
        val tb = SystemClock.elapsedRealtime()
        hostEngine.submit { host.burst(500) }
        joinEngine.submit { join.burst(500) }
        waitUntil(30_000) { hs.opsLocal.get() == b0[3] + 500 && js.opsLocal.get() == b0[4] + 500 &&
            js.peerSeq.get() == hs.opsLocal.get() && hs.peerSeq.get() == js.opsLocal.get() }
        val b1 = snapshot(hs, js)
        report("burst converge_ms=${SystemClock.elapsedRealtime() - tb} msgs=${b1[1] - b0[1]} payload_bytes=${b1[2] - b0[2]}")

        // Database API over the real channel: a put on one peer is readable on the other, and so is a delete.
        val tk = SystemClock.elapsedRealtime()
        host.put("site/1", "ok")
        waitUntil(5_000) { join.get("site/1") == "ok" }
        join.delete("site/1")
        waitUntil(5_000) { host.get("site/1") == null }
        assertEquals(host.scan(), join.scan())
        report("kv put_then_delete_round_trip_ms=${SystemClock.elapsedRealtime() - tk}")
        // Called from the engine thread itself, e.g. from a scheduled task: must not deadlock.
        hostEngine.submit { host.put("site/2", "from engine") }.get(5, TimeUnit.SECONDS)
        waitUntil(5_000) { join.get("site/2") == "from engine" }

        assertEquals(0L, hs.errors.get() + js.errors.get())
        assertEquals(hs.opsLocal.get(), js.peerSeq.get())
        assertEquals(js.opsLocal.get(), hs.peerSeq.get())
        report("events host=${hs.events.joinToString(";")} join=${js.events.joinToString(";")}")

        for (e in listOf(hostEngine, joinEngine)) { e.shutdownNow(); e.awaitTermination(5, TimeUnit.SECONDS) }
        host.close()
        join.close()
    }

    /** [0] ops both nodes, [1] msgs sent both, [2] payload bytes sent both, [3] host ops, [4] join ops */
    private fun snapshot(hs: Stats, js: Stats) = longArrayOf(
        hs.opsLocal.get() + js.opsLocal.get(), hs.msgsTx.get() + js.msgsTx.get(),
        hs.bytesTx.get() + js.bytesTx.get(), hs.opsLocal.get(), js.opsLocal.get(),
    )

    private fun waitUntil(timeoutMs: Long, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (!cond()) {
            assertTrue("timed out", SystemClock.elapsedRealtime() < end)
            LockSupport.parkNanos(100_000)
        }
    }
}
