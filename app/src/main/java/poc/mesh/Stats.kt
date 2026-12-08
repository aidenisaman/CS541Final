package poc.mesh

import android.util.Log
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

/** Counters the sync backends bump and the telemetry sampler reads, once a second, from its own thread. */
class Stats {
    val opsLocal = AtomicLong()
    val peerSeq = AtomicLong()
    val msgsTx = AtomicLong()
    val msgsRx = AtomicLong()
    val bytesTx = AtomicLong()
    val bytesRx = AtomicLong()
    val errors = AtomicLong()

    /** Drained into the next CSV row's `events` column. */
    val events = ConcurrentLinkedQueue<String>()

    fun event(e: String) {
        events.add(e)
        Log.i("meshpoc", e)
    }

    /** Wraps a scheduled task: an uncaught exception would silently cancel it for the rest of a 4 h run. */
    fun guarded(name: String, task: () -> Unit) = Runnable {
        try {
            task()
        } catch (e: Exception) {
            errors.incrementAndGet()
            event("${name}_failed:${e.javaClass.simpleName}")
            Log.e("meshpoc", name, e)
        }
    }
}

interface Backend {
    fun update()
    fun burst(n: Int)
    fun close()
}
