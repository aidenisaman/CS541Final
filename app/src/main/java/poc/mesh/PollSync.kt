package poc.mesh

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Hub-and-spoke baseline for the battery comparison: writes are POSTed to the hub as they happen,
 * reads are a GET poll every second. The hub is server/hub.py.
 *
 * Plain HTTP while the mesh pays for DTLS: this favours the baseline, so a mesh pass is conservative.
 */
class PollSync(
    private val node: String,
    private val hub: String,
    engine: ScheduledExecutorService,
    private val stats: Stats,
) : Backend {
    private var seq = 0
    private var cursor = -1 // -1 asks the hub for its current end, skipping ops left over from earlier runs
    private val poller = engine.scheduleAtFixedRate(stats.guarded("poll", ::poll), 0, 1, TimeUnit.SECONDS)

    override fun update() {
        seq++
        post("""[{"n":"$node","k":"asset/${seq % 100}","v":"${Random.nextDouble(-90.0, 90.0)},${Random.nextDouble(-180.0, 180.0)}","s":$seq}]""")
    }

    /** One batch POST: a data dump, as a REST client would send it. */
    override fun burst(n: Int) {
        val first = seq + 1
        seq += n
        post((first..seq).joinToString(",", "[", "]") { """{"n":"$node","k":"events","v":"evt-$it","s":$it}""" })
    }

    override fun close() {
        poller.cancel(false)
    }

    private fun poll() {
        val res = JSONObject(http("GET", "$hub/ops?since=$cursor&node=$node", null))
        cursor = res.getInt("cursor")
        val ops = res.getJSONArray("ops")
        for (i in 0 until ops.length()) stats.peerSeq.accumulateAndGet(ops.getJSONObject(i).getLong("s"), ::maxOf)
    }

    private fun post(body: String) {
        stats.opsLocal.set(seq.toLong())
        http("POST", "$hub/ops", body)
    }

    private fun http(method: String, url: String, body: String?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 5000
        c.readTimeout = 5000
        if (body != null) {
            val bytes = body.toByteArray()
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(bytes) }
            stats.bytesTx.addAndGet(bytes.size.toLong())
        }
        stats.msgsTx.incrementAndGet()
        if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
        val res = c.inputStream.use { it.readBytes() }
        stats.msgsRx.incrementAndGet()
        stats.bytesRx.addAndGet(res.size.toLong())
        return res.decodeToString()
    }
}
