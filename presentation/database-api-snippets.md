# Database interface: code snippets

Verbatim excerpts from the source, for slides or handouts. Slide 4 of the deck ("The Database Interface") shows a shortened version of sections 1 and 2.

## 1. How app code uses it

A usage example; it isn't copied from the source. `mesh` is the running `MeshSync`.

```kotlin
mesh.put("site/12", "status=clear")   // write locally; reaches the other phone on the next 1 s sync
mesh.get("site/12")                   // "status=clear", or null; reads the local replica
mesh.scan("site/")                    // every key starting with "site/" and its value, in key order
mesh.delete("site/12")
```

## 2. The API on the replica

Each key is a plain string value in the shared Automerge document, under `kv/` so it can't collide with the benchmark's keys. Each write is one Automerge change.

From [app/src/main/java/poc/mesh/CrdtNode.kt](../app/src/main/java/poc/mesh/CrdtNode.kt) lines 11–12, 75–99:

```kotlin
/** App data lives at the root under this prefix, apart from the benchmark's `<node>/...` keys. */
private const val KV = "kv/"

// ...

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
```

## 3. Safe from any thread

The document may only be touched from the engine thread, so each public call is handed to that thread and waits for the result. A call already on the engine thread runs directly, which avoids a deadlock.

From [app/src/main/java/poc/mesh/MeshSync.kt](../app/src/main/java/poc/mesh/MeshSync.kt) lines 47–48, 122–135:

```kotlin
// The engine is single-threaded, and its tasks can't kill the thread (failures stay in their futures).
private val engineThread = engine.submit(Callable { Thread.currentThread() }).get()

// ...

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
```

## 4. Test: the conflict rules

Two replicas, synced through in-memory queues. The test covers the same key written on both at once, delete against a concurrent put, and deleting a key that doesn't exist.

From [app/src/test/java/poc/mesh/CrdtNodeTest.kt](../app/src/test/java/poc/mesh/CrdtNodeTest.kt) lines 45–75:

```kotlin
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
```

## 5. Test: over real WebRTC on Android

Both peers in one process, over the real data channel. Result from the release build on the emulator, 2026-12-01:

```
12-01 10:29:33.222  3559  3572 I meshbench: kv put_then_delete_round_trip_ms=1981
```

From [app/src/androidTest/java/poc/mesh/MeshLoopbackTest.kt](../app/src/androidTest/java/poc/mesh/MeshLoopbackTest.kt) lines 83–93:

```kotlin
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
```

## 6. For comparison: the baseline hub's interface

In the hub-and-spoke baseline, the "database" is an append-only log of ops in the server's memory. Phones POST their writes and poll for everyone else's.

From [server/hub.py](../server/hub.py) lines 5–6, 20–32:

```python
POST /ops                 body: JSON array of ops {"n": node, "k": key, "v": value, "s": seq}
GET  /ops?since=N&node=X  -> {"cursor": end, "ops": ops after N not written by X}; since=-1 returns just the cursor

# ...

def do_POST(self):
    batch = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
    with lock:
        ops.extend(batch)
    self.reply({"ok": True})

def do_GET(self):
    q = parse_qs(urlparse(self.path).query)
    since, node = int(q["since"][0]), q["node"][0]
    with lock:
        new = [o for o in ops[since:] if o["n"] != node] if since >= 0 else []
        cursor = len(ops)
    self.reply({"cursor": cursor, "ops": new})
```
