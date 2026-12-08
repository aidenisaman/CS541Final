package poc.mesh

import org.automerge.AmValue
import org.automerge.ObjectId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Two replicas wired through in-memory queues instead of a data channel. */
class CrdtNodeTest {
    private val toHost = ArrayDeque<ByteArray>()
    private val toJoin = ArrayDeque<ByteArray>()
    private val host = CrdtNode("host", "join", eventCap = 1000) { toJoin.add(it) }
    private val join = CrdtNode("join", "host", eventCap = 1000) { toHost.add(it) }

    @After
    fun free() {
        host.free()
        join.free()
    }

    @Test
    fun concurrentUpdatesBurstsAndTrimsConverge() {
        // Nothing is sent until flush, so all of these changes are concurrent.
        repeat(50) { host.update(); join.update() }
        host.burst(600)
        join.burst(600)
        host.burst(600) // host's list goes to 1200 and is trimmed to 1000: tombstones
        assertEquals(0, toHost.size + toJoin.size)

        settle()

        assertEquals(1250, host.seq)
        assertEquals(host.seq.toLong(), join.peerSeq)
        assertEquals(join.seq.toLong(), host.peerSeq)
        for (doc in listOf(host.doc, join.doc)) {
            assertEquals(1000L, doc.length(listId(doc, "host/events")))
            assertEquals(600L, doc.length(listId(doc, "join/events")))
        }
        assertEquals(host.doc.keys(ObjectId.ROOT).get().toSet(), join.doc.keys(ObjectId.ROOT).get().toSet())
        assertEquals(host.doc.getHeads().toSet(), join.doc.getHeads().toSet())
    }

    @Test
    fun keyValueApiConverges() {
        host.update() // benchmark keys must not show up in the key-value API
        host.put("site/1", "ok")
        host.put("site/2", "ok")
        join.put("crew/7", "on shift")
        host.put("site/3", "from host") // same key on both nodes, concurrently
        join.put("site/3", "from join")
        host.delete("never/written") // deleting a missing key is a no-op
        settle()

        for (n in listOf(host, join)) {
            assertEquals("on shift", n.get("crew/7"))
            assertEquals(listOf("site/1", "site/2", "site/3"), n.scan("site/").keys.toList())
            assertEquals(listOf("crew/7", "site/1", "site/2", "site/3"), n.scan().keys.toList())
        }
        assertEquals(host.get("site/3"), join.get("site/3")) // one winner, the same on both

        host.delete("site/1")
        host.delete("site/2") // concurrent with the put below, which hasn't been seen yet
        join.put("site/2", "updated")
        settle()

        for (n in listOf(host, join)) {
            assertNull(n.get("site/1"))
            assertEquals("updated", n.get("site/2"))
        }
        assertEquals(host.scan(), join.scan())
        assertEquals(host.seq.toLong(), join.peerSeq) // key-value writes count as ops for sync lag
        assertEquals(join.seq.toLong(), host.peerSeq)
    }

    /** One round = both sync timers fire once, then everything in flight is delivered. Repeats until quiet. */
    private fun settle() {
        var rounds = 0
        do {
            check(rounds++ < 100) { "sync did not settle" }
            host.flush()
            join.flush()
            val sent = toHost.size + toJoin.size
            while (toHost.isNotEmpty()) host.receive(toHost.removeFirst())
            while (toJoin.isNotEmpty()) join.receive(toJoin.removeFirst())
        } while (sent > 0)
    }

    private fun listId(doc: org.automerge.Document, key: String) =
        (doc.get(ObjectId.ROOT, key).get() as AmValue.List).id
}
