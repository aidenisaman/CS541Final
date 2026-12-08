package poc.mesh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * One benchmark run per service lifetime: telemetry + optional sync backend + synthetic workload,
 * as a foreground service with a partial wake lock so Doze and screen-off don't throttle it.
 * Stops itself after `minutes`. Config comes from the intent extras (see README).
 */
class BenchService : Service() {
    private val stats = Stats()
    // One thread for the workload and all CRDT/HTTP work. A concrete class so telemetry can read its backlog.
    private val engine = ScheduledThreadPoolExecutor(1)
    @Volatile private var telemetry: Telemetry? = null
    @Volatile private var backend: Backend? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val cfg = intent?.extras ?: Bundle()
        val mode = cfg.getString("mode", "idle")
        // startForeground must follow every startForegroundService call, even a duplicate one.
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("run", "Benchmark run", NotificationManager.IMPORTANCE_MIN))
        val note = Notification.Builder(this, "run")
            .setContentTitle("Mesh PoC run: $mode")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .build()
        startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (wake != null) return START_NOT_STICKY // a run is already going
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "meshpoc:run").apply { acquire() }
        thread(name = "run-setup") { start(cfg, mode) }
        return START_NOT_STICKY
    }

    private fun start(cfg: Bundle, mode: String) {
        try {
            val role = cfg.getString("role", "host")
            val workload = if (mode == "idle") "none" else cfg.getString("workload", "continuous")
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            telemetry = Telemetry(this, File(getExternalFilesDir(null), "${mode}_${workload}_${role}_$stamp.csv"), stats, engine)
            stats.event("start_${mode}_${workload}_$role")
            val b = when (mode) {
                "idle" -> null
                "mesh" -> MeshSync(this, role, cfg.getString("peer"), engine, stats).also { backend = it; it.connect() }
                "poll" -> PollSync(role, cfg.getString("hub") ?: error("poll needs --es hub http://<laptop ip>:8080"), engine, stats).also { backend = it }
                else -> error("unknown mode $mode")
            }
            stats.event("workload_start")
            when (workload) {
                "none" -> {}
                "continuous" -> {
                    val rate = cfg.getString("rate", "5").toDouble()
                    engine.scheduleAtFixedRate(stats.guarded("update") { b!!.update() }, 0, (1_000_000 / rate).toLong(), TimeUnit.MICROSECONDS)
                }
                "burst" -> {
                    val size = cfg.getString("size", "500").toInt()
                    val every = cfg.getString("every", "60").toLong()
                    engine.scheduleAtFixedRate(stats.guarded("burst") { stats.event("burst"); b!!.burst(size) }, 0, every, TimeUnit.SECONDS)
                }
                else -> error("unknown workload $workload")
            }
            engine.schedule({ stopSelf() }, cfg.getString("minutes", "240").toLong(), TimeUnit.MINUTES)
        } catch (e: Exception) {
            stats.event("run_failed:${e.javaClass.simpleName}:${e.message}")
            Log.e("meshpoc", "run failed", e)
            stopSelf()
        }
    }

    override fun onDestroy() {
        engine.shutdownNow()
        engine.awaitTermination(10, TimeUnit.SECONDS)
        backend?.close()
        stats.event("stop")
        telemetry?.close()
        wake?.release()
    }
}
