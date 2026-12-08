package poc.mesh

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Writes one CSV row per second, on its own thread. Only cheap reads (sticky intent, BatteryManager
 * properties, sysfs files, process counters), so the sampler itself barely moves the numbers.
 * Values are raw: units for current_now and thermal zones vary by vendor and are normalised in analysis.
 */
class Telemetry(
    ctx: Context,
    file: File,
    private val stats: Stats,
    private val engine: ScheduledThreadPoolExecutor,
) : AutoCloseable {
    private val app = ctx.applicationContext
    private val bm = app.getSystemService(BatteryManager::class.java)
    private val pm = app.getSystemService(PowerManager::class.java)
    private val uid = Process.myUid()
    private val cores = Runtime.getRuntime().availableProcessors()

    // Zone lists differ per device and some are blocked by SELinux: keep the ones readable now.
    private val zones = (File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") } ?: emptyArray())
        .sortedBy { it.name.removePrefix("thermal_zone").toIntOrNull() }
        .mapNotNull { z ->
            runCatching {
                val temp = File(z, "temp").also { it.readText() }
                "tz${z.name.removePrefix("thermal_zone")}_${File(z, "type").readText().trim().replace(',', '_')}" to temp
            }.getOrNull()
        }

    private val out = file.bufferedWriter()
    private val t0 = SystemClock.elapsedRealtime()
    private var lastWall = t0
    private var lastCpu = Process.getElapsedCpuTime()
    private val timer = Executors.newSingleThreadScheduledExecutor()

    init {
        out.write(
            "ts_ms,elapsed_s,cpu_pct,batt_pct,current_now,charge_uah,voltage_mv,batt_temp_c,plugged,thermal_status," +
                "thermal_headroom,heap_kb,native_heap_kb,uid_tx_bytes,uid_rx_bytes,ops_local,peer_seq,msgs_tx,msgs_rx," +
                "payload_tx_bytes,payload_rx_bytes,errors,engine_queue," + zones.joinToString("") { "${it.first}," } + "events\n",
        )
        out.flush()
        timer.scheduleAtFixedRate(stats.guarded("sample", ::sample), 1, 1, TimeUnit.SECONDS)
    }

    private fun sample() {
        val now = SystemClock.elapsedRealtime()
        val cpu = Process.getElapsedCpuTime()
        // This process's CPU as a share of all cores. Apps cannot read system-wide /proc/stat since Android 8.
        val cpuPct = Math.round(10_000.0 * (cpu - lastCpu) / ((now - lastWall) * cores)) / 100.0
        lastCpu = cpu
        lastWall = now
        val b = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))!!
        val rt = Runtime.getRuntime()
        val row = listOf(
            System.currentTimeMillis(), (now - t0) / 1000, cpuPct,
            100 * b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) / b.getIntExtra(BatteryManager.EXTRA_SCALE, 100),
            bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
            bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER),
            b.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1),
            b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0,
            b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
            pm.currentThermalStatus,
            if (Build.VERSION.SDK_INT >= 30) pm.getThermalHeadroom(0) else Float.NaN,
            (rt.totalMemory() - rt.freeMemory()) / 1024, Debug.getNativeHeapAllocatedSize() / 1024,
            TrafficStats.getUidTxBytes(uid), TrafficStats.getUidRxBytes(uid),
            stats.opsLocal.get(), stats.peerSeq.get(), stats.msgsTx.get(), stats.msgsRx.get(),
            stats.bytesTx.get(), stats.bytesRx.get(), stats.errors.get(),
            engine.queue.size, // timers plus pending receives; climbs steadily once the engine can't keep up
        ) + zones.map { (_, f) -> runCatching { f.readText().trim() }.getOrDefault("") } +
            generateSequence { stats.events.poll() }.joinToString(";").replace(',', ' ')
        out.write(row.joinToString(","))
        out.newLine()
        out.flush() // a killed process loses at most one row
    }

    /** Writes a last row (so pending events such as `stop` land) and closes the file. */
    override fun close() {
        timer.shutdown()
        timer.awaitTermination(5, TimeUnit.SECONDS)
        stats.guarded("sample", ::sample).run()
        out.close()
    }
}
