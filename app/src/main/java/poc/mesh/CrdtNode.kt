package poc.mesh

import org.automerge.AmValue
import org.automerge.Document
import org.automerge.ObjectId
import org.automerge.ObjectType
import org.automerge.SyncState
import org.automerge.Transaction
import kotlin.random.Random

/** App data lives at the root under this prefix, apart from the benchmark's `<node>/...` keys. */
private const val KV = "kv/"

/**
 * One replica of the shared Automerge document, plus its sync state with the single peer.
 * Not thread-safe: the caller confines every call to one thread.
 *
 * Writes don't send anything; the caller calls [flush] on a timer. Applying a sync message costs
 * more the longer the history, mostly per message, so one message per interval beats one per op
 * (TEST_REPORT.md §6.3).
 *
 * Each node writes only keys prefixed with its own id. Two nodes creating the same map key
 * concurrently would make Automerge keep one object and silently drop the other's writes.
 */
class CrdtNode(
    private val id: String,
    private val peer: String,
    private val eventCap: Int = 1000,
    private val send: (ByteArray) -> Unit,
) {
    val doc = Document()
    private val sync = SyncState()
    private var events: ObjectId? = null
    private var seqWritten = 0

    /** Ops this node has written. */
    var seq = 0
        private set

    /** Peer's op count as of the last [flush] that reached this replica. */
    var peerSeq = 0L
        private set

    /** Profile 1: one asset-position update (100 assets per node, overwritten in turn). */
    fun update() {
        seq++
        doc.startTransaction().use { tx ->
            tx.set(ObjectId.ROOT, "$id/asset/${seq % 100}", "${Random.nextDouble(-90.0, 90.0)},${Random.nextDouble(-180.0, 180.0)}")
            tx.commit()
        }
    }

    /**
     * Profile 2: [n] inserts, each its own change, then trim the list back to [eventCap].
     * The trim's deletes leave tombstones in the history: the state bloat the PoC watches.
     */
    fun burst(n: Int) {
        val list = events ?: doc.startTransaction().use { tx ->
            tx.set(ObjectId.ROOT, "$id/events", ObjectType.LIST).also { tx.commit() }
        }.also { events = it }
        repeat(n) {
            seq++
            doc.startTransaction().use { tx ->
                tx.insert(list, tx.length(list), "evt-$seq")
                tx.commit()
            }
        }
        val extra = doc.length(list) - eventCap
        if (extra > 0) doc.startTransaction().use { tx ->
            repeat(extra.toInt()) { tx.delete(list, 0) }
            tx.commit()
        }
    }

    // Key-value API. Unlike the benchmark keys, any node may write any key: values are plain strings, not
    // objects, so concurrent puts to one key keep a single winner, the same on every replica.

    fun put(key: String, value: String) = write { it.set(ObjectId.ROOT, KV + key, value) }

    /** Removes only the value this replica has seen, so a concurrent put on the peer survives it. */
    fun delete(key: String) = write { it.delete(ObjectId.ROOT, KV + key) }

    fun get(key: String): String? = (doc.get(ObjectId.ROOT, KV + key).orElse(null) as? AmValue.Str)?.value

    /** Every key starting with [prefix] and its value, in key order. */
    fun scan(prefix: String = ""): Map<String, String> =
        doc.mapEntries(ObjectId.ROOT).get()
            .filter { it.key.startsWith(KV + prefix) }
            .sortedBy { it.key }
            .associate { it.key.removePrefix(KV) to (it.value as AmValue.Str).value }

    /** One op, one change, counted in [seq] like the benchmark writes. */
    private fun write(op: (Transaction) -> Unit) {
        seq++
        doc.startTransaction().use { tx ->
            op(tx)
            tx.commit()
        }
    }

    fun receive(msg: ByteArray) {
        doc.receiveSyncMessage(sync, msg)
        (doc.get(ObjectId.ROOT, "$peer/seq").orElse(null) as? AmValue.Int)?.let { peerSeq = it.value }
    }

    /**
     * Records this node's op count, then sends the peer whatever it is missing, if anything.
     * The count is written here rather than per op: a key overwritten on every op doubled the
     * per-op sync cost (TEST_REPORT.md §6.3).
     */
    fun flush() {
        if (seq != seqWritten) {
            doc.startTransaction().use { tx ->
                tx.set(ObjectId.ROOT, "$id/seq", seq)
                tx.commit()
            }
            seqWritten = seq
        }
        doc.generateSyncMessage(sync).ifPresent { send(it) }
    }

    fun free() {
        sync.free()
        doc.free()
    }
}
