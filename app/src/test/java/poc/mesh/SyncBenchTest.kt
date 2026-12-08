package poc.mesh

import org.automerge.Document
import org.automerge.SyncState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Plays each workload profile through two replicas in simulated time, second by second as the app
 * does it: the second's writes, then both sync timers fire once and the messages are delivered
 * instantly. Prints how the state, the sync traffic and the per-op cost grow, then measures
 * reconciliation: a replica that missed the last 10 min, and a brand-new replica.
 *
 * 1 simulated hour by default; `./gradlew :app:testDebugUnitTest -PbenchHours=4` for a full block.
 * Timings are desktop-JVM numbers; only the sizes and trends carry over to the phones.
 */
class SyncBenchTest {
    private val hours = System.getProperty("bench.hours", "1").toInt()

    /** Also appended to app/build/bench-results.md as it goes: Gradle only shows test stdout at the end. */
    private fun out(line: String) {
        println(line)
        java.io.File("build/bench-results.md").appendText(line + "\n")
    }

    @Test
    fun continuousProfile() = simulate("continuous (5 ops/s per node)") { _, h, j -> repeat(5) { h.update(); j.update() } }

    @Test
    fun burstProfile() = simulate("burst (500 ops per node every 60 s)") { s, h, j -> if (s % 60 == 0) { h.burst(500); j.burst(500) } }

    private fun simulate(name: String, second: (Int, CrdtNode, CrdtNode) -> Unit) {
        val toHost = ArrayDeque<ByteArray>()
        val toJoin = ArrayDeque<ByteArray>()
        var msgs = 0L
        var bytes = 0L
        var maxMsg = 0
        fun count(m: ByteArray) { msgs++; bytes += m.size; maxMsg = maxOf(maxMsg, m.size) }
        val host = CrdtNode("host", "join") { count(it); toJoin.add(it) }
        val join = CrdtNode("join", "host") { count(it); toHost.add(it) }
        fun syncRound() {
            host.flush()
            join.flush()
            while (toHost.isNotEmpty()) host.receive(toHost.removeFirst())
            while (toJoin.isNotEmpty()) join.receive(toJoin.removeFirst())
        }

        val seconds = hours * 3600
        val checkpoint = seconds / 6
        out("BENCH $name, $hours h, sync once per second")
        out("| sim time | ops, both nodes | sync msgs | sync MB | largest msg KB | saved doc KB | us per op this interval (desktop) |")
        out("|---|---|---|---|---|---|---|")
        var lastNanos = 0L
        var lastOps = 0
        var stale: Document? = null
        var syncNanos = 0L
        for (s in 0 until seconds) {
            val t = System.nanoTime()
            second(s, host, join)
            syncRound()
            syncNanos += System.nanoTime() - t
            if (s == seconds - 600) stale = join.doc.fork() // goes offline 10 min before the end
            if ((s + 1) % checkpoint == 0) {
                val ops = host.seq + join.seq
                out("| ${(s + 1) / 60} min | $ops | $msgs | ${"%.2f".format(bytes / 1e6)} | ${"%.1f".format(maxMsg / 1024.0)} | " +
                    "${host.doc.save().size / 1024} | ${"%.0f".format((syncNanos - lastNanos) / 1e3 / (ops - lastOps))} |")
                lastNanos = syncNanos
                lastOps = ops
            }
        }
        repeat(3) { syncRound() } // let the last second's ops and counters reach both sides
        assertEquals(host.seq.toLong(), join.peerSeq)
        assertEquals(join.seq.toLong(), host.peerSeq)
        out("BENCH per-op cost (commit + sync + apply on the peer), desktop: ${"%.1f".format(syncNanos / 1e3 / (host.seq + join.seq))} us")

        val saved = host.doc.save()
        val t = System.nanoTime()
        Document.load(saved).free()
        out("BENCH cold load of the final ${saved.size / 1024} KB doc: ${(System.nanoTime() - t) / 1_000_000} ms")
        catchUp("replica offline for the last 10 min", host.doc, stale!!)
        catchUp("brand-new replica", host.doc, Document())
        host.free(); join.free()
    }

    /** Syncs [behind] up to [ahead] with fresh sync states, as a reconnect would, and prints the traffic. */
    private fun catchUp(label: String, ahead: Document, behind: Document) {
        val sa = SyncState()
        val sb = SyncState()
        var msgs = 0
        var bytes = 0L
        var max = 0
        while (true) {
            val m1 = ahead.generateSyncMessage(sa)
            m1.ifPresent { behind.receiveSyncMessage(sb, it); msgs++; bytes += it.size; max = maxOf(max, it.size) }
            val m2 = behind.generateSyncMessage(sb)
            m2.ifPresent { ahead.receiveSyncMessage(sa, it); msgs++; bytes += it.size; max = maxOf(max, it.size) }
            if (m1.isEmpty && m2.isEmpty) break
        }
        assertEquals(ahead.getHeads().toSet(), behind.getHeads().toSet())
        out("BENCH catch-up, $label: $msgs msgs, ${bytes / 1024} KB total, largest ${max / 1024} KB (data channel limit 256 KB)")
        behind.free()
    }
}
