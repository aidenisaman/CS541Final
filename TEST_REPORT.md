# Serverless Mesh Database PoC: Test Report

**Date:** 2026-11-25
**Build under test:** `poc.mesh` 0.1 (automerge-java 0.0.9 / Automerge core 0.8.0, stream-webrtc-android 1.3.10)
**Raw data:** [test-results/](test-results/)

> **Update, same day:** the fixes recommended in §9 are now in: no per-op counter, sync batched to once per second, and the CPU criterion settled as "whole phone" with an added check that the sync engine keeps up. Everything was re-tested, including a full simulated 4-hour block. **See §12.** Sections 1–11 describe the build *before* the fixes and are kept as the record of what was found.

---

## 1. Summary

This report covers every test that can run without the two ruggedized Android phones: the CRDT logic on a desktop JVM, the analysis pipeline, a long simulated sync benchmark, the real WebRTC + Automerge stack on an Android 15 emulator, and three short app runs through the foreground service.

**The software works.** All 10 tests passed. On Android, two peers connected in 194 ms, a synced op reached the other replica in 3.4 ms (median), and two concurrent 500-op bursts converged in 145 ms with zero errors. The foreground service, the 1 Hz telemetry, the poll baseline and the CSV analysis all ran end to end.

**The tests also found a problem the hardware runs would have hit.** The CPU cost of syncing one op is not constant: it grows linearly as the document's history grows. In a simulated hour of the continuous profile (5 ops/s per node), the cost per op went from 3.1 ms in the first 10 minutes to 23.5 ms in the last 10, on a desktop CPU. Extrapolated to a 4-hour block, each node would need roughly half of a desktop core. On a phone that is 2–4× slower than this desktop, that is 1–2 full cores, which is more than the single-threaded sync engine can deliver. The engine would fall behind partway through the block.

The cause is in Automerge itself, not in our code or the Java binding: the JavaScript build of Automerge 3.5.0 behaves the same way. Two of our own choices make it worse, and both can be fixed:

- A counter key (`<node>/seq`) that the test harness overwrites on every op roughly doubles the growth rate.
- Syncing after every single op, instead of batching, multiplies a per-call cost that also grows with history.

In micro-benchmarks, removing the counter and batching sync to once per second cut the per-op cost about 3× and the growth rate about 12×.

Three more findings:

- **Reconnecting would fail.** Catching up a replica after a disconnect produces one sync message of 335 KB to 1.5 MB. The WebRTC data channel accepts at most 256 KB per message.
- **The CPU criterion, as `analyze.py` computes it, cannot fail.** It divides CPU by the number of cores. A single-threaded engine on an 8-core phone tops out at 12.5% of total CPU, so it would "pass" the 15-point limit even while saturated and falling behind.
- **Battery and thermal could not be measured.** The emulator's battery and temperature are simulated constants. All three success criteria still need the real phones.

**Recommendation:** make the two small fixes above (drop the per-op counter, batch sync to 1 s), fix how the CPU criterion is judged, and run the loopback test once on a rugged phone to get real ARM numbers. Then start the 4-hour hardware blocks. Section 9 has the full list.

---

## 2. What was tested, and where

| Layer | What | Environment |
|---|---|---|
| CRDT logic | Two `CrdtNode` replicas wired through in-memory queues | Desktop JVM |
| Sync scaling | 1 simulated hour of each workload profile, plus reconnect catch-up | Desktop JVM |
| Root cause | Per-call timing of Automerge, across library versions and fixes | Desktop JVM + Node.js |
| Transport | Real signaling socket, ICE, DTLS, SCTP and Automerge between two peers in one process | Android 15 emulator |
| App | Foreground service, telemetry, workload, poll baseline, CSV output | Android 15 emulator |
| Analysis | `analyze.py` self-test, and a run on the emulator CSVs | Python 3.12 |

### 2.1 Environment

| Item | Value |
|---|---|
| Host | Windows 10 Pro 19045, AMD Ryzen 5 3600 (6 cores / 12 threads), 32 GB RAM |
| JDK / build | Android Studio JBR 21.0.3, Gradle 8.9, AGP 8.7.2, Kotlin 2.0.21 |
| Emulator | `Medium_Phone_API_35`: Android 15 (API 35), x86_64, 6 vCPUs |
| Emulator limits | Simulated battery (100%, charge counter fixed at 10,000 µAh, constant current), thermal zones blocked by SELinux, no Wi-Fi radio |
| Python | 3.12.10 |
| Node.js | 24.16.0 (for the JavaScript Automerge comparison) |
| Libraries compared | automerge-java 0.0.9 (core 0.8.0, the version the app uses), automerge-java 0.0.7 (core 0.5.7), `@automerge/automerge` JS 2.2.9 and 3.5.0 |

### 2.2 Units used in this report

- **µs per op / ms per op:** total CPU time spent on one op across *both* replicas: the commit on the writer, generating sync messages, and applying the op on the peer.
- **Per-node CPU:** each node writes 5 ops/s and applies the peer's 5 ops/s, so per-node CPU per second ≈ 5 × (cost per op).
- **% of one core / % of all cores:** the app's `cpu_pct` column is the process's CPU time divided by wall time and by the number of cores. Multiply by the core count to get "% of one core". Section 8.4 explains why the difference matters.
- **Desktop numbers are not phone numbers.** Byte counts and growth trends carry over to the phones; absolute timings do not.

---

## 3. Results at a glance

| # | Test | Where | Result | Notes |
|---|---|---|---|---|
| T1 | CRDT convergence (`CrdtNodeTest`) | JVM | **PASS** (0.7 s) | Concurrent writes, bursts and tombstone trims converge |
| T2 | Analysis self-test | Python | **PASS** | All six PASS/FAIL verdicts correct on synthetic data |
| T3 | Sync benchmark, continuous profile, 1 simulated hour | JVM | **PASS** (489 s) | Converges, but cost per op grows 3.1 → 23.5 ms (**finding F1**) |
| T4 | Sync benchmark, burst profile, 1 simulated hour | JVM | **PASS** (17 s) | 207 → 319 µs per op; largest message 77 KB |
| T5 | Reconnect catch-up (offline 10 min, and brand-new replica) | JVM | **PASS in memory** | 335 KB – 1.5 MB in one message, over the 256 KB channel limit (**F3**) |
| T6 | Mesh loopback on Android (`MeshLoopbackTest`) | Emulator | **PASS** (61 s) | Connect 194 ms, p50 latency 3.4 ms, 0 errors |
| T7 | App run: idle, 3 min | Emulator | **PASS** | Telemetry overhead 0.44% of one core |
| T8 | App run: poll + continuous, 3 min | Emulator | **PASS** | 901 ops sent, 892 peer ops received, 0 errors |
| T9 | App run: poll + burst every 30 s, 3 min | Emulator | **PASS** | 3,500 ops sent, all 3,000 peer ops received |
| T10 | Analysis on the emulator CSVs | Python | **PASS** | Correctly handles missing battery data; no verdicts without mesh runs |
| D1 | Root-cause micro-benchmarks | JVM + Node | Diagnostic | Section 6 |
| — | **Success criteria on rugged hardware** | — | **NOT RUN** | Needs the two phones |

---

## 4. Functional tests

### T1: CRDT convergence

[CrdtNodeTest.kt](app/src/test/java/poc/mesh/CrdtNodeTest.kt) wires two replicas together through in-memory queues. Each replica runs the same `CrdtNode` code the app uses. The test:

1. Has both replicas write 50 asset updates each, interleaved, before either sees the other's messages, so every change is concurrent.
2. Has `host` burst 600 ops, `join` burst 600, then `host` burst another 600. The host's event list reaches 1,200 entries and is trimmed back to 1,000, which leaves tombstones.
3. Delivers every queued message until both sides are quiet.

**Checks that passed:**
- Each side's view of the other's op count matches exactly (1,250 host ops, 650 join ops).
- Both replicas hold the same set of root keys and the same document heads (the hashes identifying their latest changes).
- The host's list is 1,000 long on *both* replicas and the joiner's is 600, so the trim replicated correctly.
- The exchange settled well under the 10,000-step guard.

### T2: Analysis self-test

`python analysis/analyze.py --selftest` builds synthetic CSVs for five runs (idle, poll and mesh, for each profile) where the right verdict is known in advance. It passed:

| Case | Mesh vs baseline | Expected | Got |
|---|---|---|---|
| continuous, CPU | +3 points over idle | PASS | PASS |
| continuous, battery | +8% over poll | PASS | PASS |
| continuous, thermal | +2 °C over idle | PASS | PASS |
| burst, CPU | +19 points | FAIL | FAIL |
| burst, battery | +25% | FAIL | FAIL |
| burst, thermal | +6 °C | FAIL | FAIL |

It also checks that thermal readings in millidegrees (`35000`) and degrees (`30.0`) are both converted correctly.

### T6: Mesh loopback on Android

[MeshLoopbackTest.kt](app/src/androidTest/java/poc/mesh/MeshLoopbackTest.kt) runs both peers inside the app's process on one device: the real TCP signaling swap, ICE, the DTLS handshake, SCTP, and Automerge. Traffic goes over the device's own network interface instead of Wi-Fi. Because both sides share one clock, one-way sync latency can be measured directly, which two separate phones can't do.

| Measurement | Result |
|---|---|
| Connection set-up (offer/answer swap + ICE + DTLS + data channel open) | **194 ms** |
| One-way sync latency, 200 sequential ops (commit → peer has applied it) | p50 **3.4 ms**, p95 **4.7 ms**, max 20.0 ms |
| Continuous profile, 60 s, both nodes at 5 ops/s | 600 ops, 1,208 messages, 252 KB sync payload (**420 B per op**) |
| CPU during that minute (both nodes + test harness, **debug build**) | 4,167 ms over 60.0 s = **6.9% of one core** (1.16% of all 6 cores), about 3.5% of one core per node |
| Burst profile: 500 ops on each node at once | **converged in 145 ms**, 8 messages, 46 KB payload |
| Errors | 0 |
| Connection events, both sides | `pc_CONNECTING → pc_CONNECTED → dc_OPEN` |

This is the first time the joiner role and a full WebRTC connection have run. Earlier smoke tests had only checked that the host produced a valid offer.

Caveats:
- The document is small here (about 1,800 ops), so these are early-run costs.
- It is a debug build, which inflates CPU.
- Loopback leaves out Wi-Fi latency, Wi-Fi power-save and packet loss.

### T7–T9: App runs through the foreground service

These runs used the release APK, started exactly as the README describes (`am start -S … --es mode …`), for 3 minutes each. For the poll runs, a small script ([fakepeer.py](test-results/microbench/fakepeer.py)) played the second phone against the hub: 5 ops/s for continuous, and a 500-op batch every 30 s for burst.

| Run | CPU, % of all cores (mean / p95 / max) | % of one core (mean) | Ops sent | Peer ops received | HTTP requests | Sync payload tx / rx | On-wire tx / rx (UID counters) | Errors |
|---|---|---|---|---|---|---|---|---|
| idle | 0.074 / 0.07 / 6.11 | 0.44 | – | – | – | – | 0 / 0 | 0 |
| poll + continuous | 0.247 / 0.30 / 9.26 | 1.48 | 901 | 892 | 1,082 | 72 KB / 67 KB | 403 KB / 308 KB | 0 |
| poll + burst (every 30 s) | 0.100 / 0.12 / 6.90 | 0.60 | 3,500 | 3,000 | 188 | 173 KB / 177 KB | 208 KB / 229 KB | 0 |

What these runs show:
- **The service runs as designed.** It started as a `connectedDevice` foreground service, held its wake lock, wrote 181 rows in 3 minutes (one per second, plus a final row with the `stop` event), and stopped itself on time.
- **Telemetry is cheap.** The idle run, which does nothing except sample telemetry, used 0.44% of one core. The design doc's "telemetry interference" risk (§7) is under control for the sampler itself. The single high sample in each run (6–9%) is start-up, in the first row.
- **The poll baseline works in both directions.** Writes reached the hub, and the peer's ops came back through the 1 s poll. The continuous run's 26-op gap (918 sent by the fake peer, 892 seen) is the hub skipping ops posted before the client's first poll (by design: `since=-1`) plus the final second.
- **HTTP overhead is large on the wire:** 403 KB transmitted for 72 KB of JSON, about 448 B per op. For comparison, the mesh's Automerge sync payload is about 420 B per op before SCTP/DTLS/UDP headers. Radio traffic per op is likely similar in both modes, so the battery comparison will probably depend more on CPU and on how often the radio wakes than on bytes.
- **The emulator's battery and thermal values are fixed** (`charge_uah` stays at 10,000, `batt_temp_c` stays at 25.0, `thermal_status` stays at 0). No `tz*` columns appear because SELinux blocks the thermal zones, which some real devices also do.

A first poll + continuous run was discarded: the fake peer sent only 83 ops in 3 minutes because of a Windows `localhost` delay in the test harness (finding F5). The run in the table is the re-run.

### T10: Analysis on the emulator CSVs

```
run                                          hours   cpu%   mAh/h   %/h  maxT     ops    peer  err
idle_none_host_20261125-152231.csv            0.05   0.07       -   0.0  25.0       0       0    0
poll_burst_host_20261125-152903.csv           0.05   0.10       -   0.0  25.0    3500    3000    0
poll_continuous_host_20261125-153236.csv      0.05   0.25       -   0.0  25.0     901     892    0

nothing to compare yet: needs idle_none and/or poll_<workload> runs next to the mesh runs
```

The script read real device CSVs and fell back correctly when the charge counter didn't move (`mAh/h` shows `-`). It gave no verdicts because there's no mesh run from the app: a mesh run through the service needs two devices.

---

## 5. Sync scaling benchmark (T3, T4)

[SyncBenchTest.kt](app/src/test/java/poc/mesh/SyncBenchTest.kt) runs the app's real `CrdtNode` workload in simulated time: messages are delivered instantly and nothing sleeps, so an hour of workload runs in minutes. It records traffic, document size and cost per op every 10 simulated minutes.

It was planned for a full 4-hour block. A first attempt was stopped after 60 simulated minutes because cost per op was growing so fast that 4 hours would have taken several hours of real time. The test now simulates 1 hour per profile. Those first 60 minutes matched this run.

### 5.1 Continuous profile (5 ops/s per node)

| Sim time | Ops, both nodes | Sync messages | Sync traffic | Largest message | Saved document | Cost per op, this interval |
|---|---|---|---|---|---|---|
| 10 min | 6,000 | 12,130 | 2.53 MB | 0.3 KB | 126 KB | **3.1 ms** |
| 20 min | 12,000 | 24,286 | 5.08 MB | 0.3 KB | 247 KB | **8.0 ms** |
| 30 min | 18,000 | 36,450 | 7.63 MB | 0.3 KB | 371 KB | **11.6 ms** |
| 40 min | 24,000 | 48,590 | 10.18 MB | 0.3 KB | 496 KB | **15.4 ms** |
| 50 min | 30,000 | 60,724 | 12.74 MB | 0.3 KB | 613 KB | **19.5 ms** |
| 60 min | 36,000 | 72,844 | 15.29 MB | 0.3 KB | 742 KB | **23.5 ms** |

- **Traffic is steady:** about 2 messages per op (the change plus an acknowledgement) and 425 B of sync payload per op. Messages stay tiny.
- **The document grows about 21 B per op:** 742 KB after an hour, so roughly 3 MB after a 4-hour block. Memory and storage are not the problem.
- **CPU is the problem.** Cost per op rises by about 0.41 ms every simulated minute, a straight line. At 60 minutes, each node is spending 5 × 23.5 ≈ 118 ms of desktop CPU per second, or 12% of one core. Extrapolated to the end of a 4-hour block, that becomes about 97 ms per op, or **about 49% of one desktop core per node.** Section 8.1 covers what this means on a phone.
- Cold-loading the final 742 KB document takes 216 ms.

### 5.2 Burst profile (500 ops per node every 60 s)

| Sim time | Ops, both nodes | Sync messages | Sync traffic | Largest message | Saved document | Cost per op, this interval |
|---|---|---|---|---|---|---|
| 10 min | 10,000 | 42 | 1.38 MB | 74.6 KB | 34 KB | 207 µs |
| 20 min | 20,000 | 84 | 2.94 MB | 75.6 KB | 68 KB | 229 µs |
| 30 min | 30,000 | 124 | 4.51 MB | 76.1 KB | 133 KB | 256 µs |
| 40 min | 40,000 | 164 | 6.09 MB | 76.6 KB | 177 KB | 273 µs |
| 50 min | 50,000 | 204 | 7.67 MB | 76.6 KB | 221 KB | 291 µs |
| 60 min | 60,000 | 244 | 9.26 MB | 76.6 KB | 261 KB | 319 µs |

- **Per op, this profile is much cheaper than the continuous one** (15× at 10 minutes, 74× by 60 minutes), because each sync call carries 500 changes instead of one. It still grows, by about 2.2 µs per simulated minute, which would reach roughly 0.7 ms per op by hour 4. At that point each node would spend about 0.36 s of desktop CPU per burst.
- **One sync message per node per burst, about 77 KB** (roughly 153 B per op, including the trim deletes). That is comfortably under the 256 KB limit. It puts the ceiling at **roughly 1,700 ops per node per burst** before a single message breaks the limit. The design doc says "500+"; anything much larger needs chunking.
- **The trims really do leave tombstones,** yet the document is only 261 KB after an hour: sequential list inserts and range deletes compress well.
- Cold-loading the final 261 KB document takes 310 ms.

### 5.3 Reconnect catch-up (T5)

At the end of each simulated hour, the test also measured what a reconnection would cost. It used fresh sync states, as a new connection would:

| Scenario | Profile | Messages | Total traffic | Largest single message | Fits the 256 KB data-channel limit? |
|---|---|---|---|---|---|
| Replica offline for the last 10 min | continuous | 4 | 1,255 KB | **1,174 KB** | **No** |
| Brand-new replica joins a 1 h document | continuous | 4 | 830 KB | **786 KB** | **No** |
| Replica offline for the last 10 min | burst | 4 | 1,664 KB | **1,529 KB** | **No** |
| Brand-new replica joins a 1 h document | burst | 4 | 408 KB | **335 KB** | **No** |

In memory, every catch-up converged correctly in 4 messages. On a device, though, almost all of the catch-up comes as one message that's too big for a WebRTC data channel: the SDP the app negotiates advertises `max-message-size:262144`. `MeshSync.send()` would log `send_failed`, and the peers would never converge.

The app doesn't reconnect yet, so this doesn't affect the planned 4-hour blocks. It does block the "post-disconnection reconciliation" scenario the burst profile is meant to model (§5.1 of the design doc).

---

## 6. Where the time goes (diagnostic D1)

To find out why cost per op grows, a standalone harness ([Micro.java](test-results/microbench/Micro.java), [micro.mjs](test-results/microbench/micro.mjs)) timed each Automerge call separately. The workload matched the app: two writers, 100 rotating asset keys per node, and a `<node>/seq` counter overwritten on every op. All values are µs per op; the left column is ops written per node so far.

### 6.1 The app's library (automerge-java 0.0.9, core 0.8.0), syncing after every op, as the app does today

| Ops per node | commit | generate sync msg | receive sync msg | **total** |
|---|---|---|---|---|
| 1,000 | 1,374 | 279 | 1,874 | 3,527 |
| 2,000 | 1,531 | 346 | 3,410 | 5,287 |
| 3,000 | 1,449 | 331 | 4,510 | 6,290 |
| 4,000 | 1,447 | 310 | 5,637 | 7,394 |
| 5,000 | 1,389 | 303 | 6,699 | 8,391 |
| 6,000 | 1,433 | 322 | 8,153 | **9,908** |

Committing a local change costs a flat ~1.4 ms. **Receiving the peer's change is what grows,** by about 1.25 ms per 1,000 ops of history.

### 6.2 It isn't the sync protocol, and it isn't the Java binding

Bypassing the sync protocol and sending raw changes instead (`encodeChangesSince` / `applyEncodedChanges`) shows the same growth, so the cost is in *applying* a change:

| Ops per node | Java 0.0.9 (core 0.8.0) apply | Java 0.0.7 (core 0.5.7) apply | JS 3.5.0 apply | JS 2.2.9 apply |
|---|---|---|---|---|
| 2,000 | 2,188 | 40 | 1,363 | 139 |
| 4,000 | 3,963 | 97 | 3,186 | 231 |
| 6,000 | 5,628 | 169 | 5,047 | 332 |
| 8,000 | 7,319 | 252 | 6,964 | 448 |
| 10,000 | **9,288** | 340 | **8,809** | 563 |

- **The JavaScript build of Automerge 3.5.0 grows almost exactly like the Java binding.** The behaviour belongs to the current Automerge core, not to JNI or our code.
- **The older core (Java 0.0.7, JS 2.x) applies changes 15–30× faster, but it grows too.** Its sync protocol is also *slower* overall: in 0.0.7, generating a sync message cost 15.5 ms at 10,000 ops per node, against 0.3 ms in 0.0.9. Downgrading is not a clean fix.
- Every version tested grows linearly with history for this overwrite-heavy workload. Automerge keeps every overwritten value in its history, so each overwrite effectively leaves a tombstone. Live asset tracking is overwrite-heavy by nature.

### 6.3 Two of our own choices make it worse, and both can be fixed

**The hot counter key.** The app writes `<node>/seq` on every op so that telemetry can report how many of the peer's ops have arrived (`peer_seq`). Removing that write:

| Ops per node | apply, with `seq` | apply, without `seq` | JS 3.5.0, with `seq` | JS 3.5.0, without `seq` |
|---|---|---|---|---|
| 2,000 | 2,188 | 1,596 | 1,363 | 676 |
| 10,000 | 9,288 | **4,075** | 8,809 | **3,166** |

Removing the counter roughly halves the growth rate. This is exactly the design doc's "telemetry interference" risk, in a different form from the one it anticipated: the bookkeeping that powers one CSV column is making the thing under test more expensive.

**Syncing after every op.** Most of the growing cost is charged per *sync call*, not per op. Running the sync exchange once every 5 ops (once per second at 5 ops/s) instead of after every op:

| Ops per node | receive, per-op sync (today) | receive, 1 s batches | receive, 1 s batches, without `seq` |
|---|---|---|---|
| 2,000 | 3,410 | 1,314 | 1,234 |
| 6,000 | 8,153 | 2,127 | 1,638 |
| 10,000 | — | 2,903 | **2,088** |

At 6,000 ops per node, the total per op (commit + generate + receive) falls from 9.9 ms to 3.0 ms with both fixes. The growth rate in the receive step falls from about 1.25 ms to about 0.11 ms per 1,000 ops, roughly 12× flatter. The trade-off is up to 1 s of extra sync delay, against the 3–5 ms measured in T6.

The flat ~1.3 ms commit cost in 0.0.9 is high compared with the other builds (0.06–0.42 ms). At 5 ops/s it adds about 7 ms of CPU per second per node, so it's a minor issue.

---

## 7. Findings

| # | Severity | Finding | Evidence | Status |
|---|---|---|---|---|
| F1 | **High** | Syncing one op costs more as history grows (linear growth in Automerge's apply step). The continuous profile reaches about 49% of one desktop core per node by hour 4. | §5.1, §6 | **Mitigated** (§12): still grows, but 8× more slowly. Measured 11.1 ms per op at hour 4, against about 97 ms extrapolated before. |
| F2 | **High** (test harness) | The `<node>/seq` counter, overwritten on every op for telemetry, roughly doubles F1's growth rate | §6.3 | **Fixed** (§12): the counter is written once per sync, not once per op |
| F3 | **High** for reconnection, **low** for the planned blocks | Catch-up after a disconnect is one 335 KB – 1.5 MB message, over the data channel's 256 KB limit. Normal-operation messages are fine up to about 1,700 ops per burst. | §5.2, §5.3 | Open: needs chunking (already flagged in a `shortcut:` comment in `MeshSync.kt`) |
| F4 | **Medium** (analysis) | `cpu_pct` is divided by all cores. The sync engine is single-threaded, so on an 8-core phone it can never exceed 12.5%. The 15-point CPU criterion as computed can't fail, even while the engine is saturated and falling behind. | §2.2, §8.1 | **Fixed** (§12): CPU stays a share of the whole phone (decided). `analyze.py` adds a "sync keeps up" check on the engine's backlog. |
| F5 | Low (test harness only) | On Windows, Python's `localhost` tries IPv6 first and waits about 2 s per request against the IPv4-only hub | §4 T7–T9 | Fixed in the harness by using `127.0.0.1`. The phones connect by IP and aren't affected. |
| F6 | Info | The default unit-test run took about 8.5 min because of `SyncBenchTest` | §3 | **Resolved** (§12): about 1.5 min now; `-PbenchHours=4` runs a full block in about 17 min |

---

## 8. What this means for the success criteria

None of the three criteria can be judged without the rugged phones. This section gives the best evidence available and the risk it points to.

### 8.1 CPU (no more than 15 points above idle)

**Risk: high with the current code.**

- At the start of a run, the cost is small: about 3.5% of one core per node in the loopback test (debug build), against 0.44% for idle and 1.5% for the poll baseline (release build).
- That cost doesn't stay put. From the benchmark trend, each node would need about 49% of one desktop core by hour 4. The phones' single-core speed relative to a Ryzen 5 3600 is unknown; if they are 2–4× slower, that is 1–2 full cores. The sync engine is single-threaded, so it would saturate somewhere around hours 2–4 and then fall steadily behind.
- **Because of F4, `analyze.py` would still report a PASS in that case.** On an 8-core phone the reading can't go above 12.5%. The only visible symptom would be `peer` falling behind the other phone's `ops` at the end of the run.
- With both fixes (no per-op counter, 1 s batches), extrapolating the micro-benchmarks to hour 4 gives about 10 ms per op, roughly 5% of one desktop core per node, or 10–20% of one phone core under the same 2–4× assumption. That should pass under either definition of the criterion. It is an extrapolation from 10,000 ops per node to 72,000 and needs to be confirmed.

### 8.2 Battery (no more than 20% above polling)

**Risk: medium to high with the current code. Not measured.**

- Bytes on the radio look similar for both modes: about 448 B per op for the HTTP baseline against about 420 B of sync payload per op for the mesh, before headers.
- The mesh does no request/response round-trips and doesn't poll every second. That should favour the mesh on radio wake-ups.
- The growing CPU from F1 works against it. Over a 4-hour block it would add an increasing share of the mesh's power draw. With the fixes in place, the outcome is open.

### 8.3 Thermal (no more than 5 °C above idle, sustained)

**Risk: follows CPU. Not measured.** One core running flat out for the second half of a block (the outcome from §8.1 without the fixes) would clearly raise temperatures. With the fixes, the load should be low enough that thermal is unlikely to be the deciding criterion. That needs confirming on the phones, whose `tz*` thermal-zone names also need identifying once per device model.

---

## 9. Recommendations, in order

1. **Done (§12).** **Remove the per-op `<node>/seq` write (F2).** Track the peer's progress another way: for example, write the counter at most once per second, or read it from the asset values the peer has already written. This is a small change that roughly halves F1's growth rate.
2. **Done (§12).** **Batch sync to at most once per second (F1)** instead of after every op. It cuts the cost per op about 3× and the growth rate about 12× in the micro-benchmarks, at the price of up to 1 s of sync delay. Both fixes change what the PoC measures, so the team should agree on them before they're made.
3. **Done (§12): whole phone, plus a backlog check.** **Settle the CPU criterion's definition (F4).** Decide whether "15%" means share of the whole phone or share of one core, and add a sync-lag check. For example, the end-of-run `peer` must be within a few seconds' worth of ops of the other phone's `ops`, which catches a saturated engine either way. `analyze.py` should report both CPU views.
4. **Run `MeshLoopbackTest` once on one rugged phone, using a release-equivalent build.** It needs only one device and gives the real ARM cost per op, replacing the 2–4× guess in §8.
5. **Done (§12).** **Re-run `SyncBenchTest` with fixes 1 and 2,** and extend it to the full 4 hours, which should be practical once the growth is flatter. Confirm that the extrapolation in §8.1 holds.
6. **If reconnection is in scope, add message chunking and a reconnect path with fresh sync state (F3).** Bursts above about 1,700 ops per node also need chunking.
7. **If growth is still a concern after the fixes,** consider periodically compacting the history: both peers agree to start a fresh document from a snapshot of the current values. Alternatively, run the same micro harness against other CRDT libraries (e.g. Yjs/Yrs or Loro), since Automerge keeps full history by design.
8. **Then run the hardware protocol** in the README: idle, poll and mesh, for each profile, in 4-hour blocks.

---

## 10. Not covered by this report

- **Real hardware:** ARM CPU speed, real battery discharge, real temperatures, Wi-Fi radio power, Doze behaviour over hours with the screen off.
- **Two-phone mesh over Wi-Fi:** ICE across a real LAN, access-point client isolation, Wi-Fi power-save latency, packet loss.
- **Mesh through the foreground service:** T6 drove `MeshSync` directly. Running mesh through `BenchService` needs two devices.
- **Release-build mesh CPU:** T6 used a debug build.
- **Durations beyond 1 simulated hour,** and beyond 3 minutes for the app runs.
- **Failure paths:** joiner timeout, hub restart, Wi-Fi drop mid-run, and a `send_failed` actually occurring on a device.

---

## 11. Reproducing these results

```sh
export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"

# T1, T3, T4, T5: JVM tests (about 8.5 min; benchmark tables go to app/build/bench-results.md)
./gradlew :app:testDebugUnitTest

# T2
python analysis/analyze.py --selftest

# T6: needs one emulator or phone attached; results are in logcat under the tag "meshbench"
./gradlew :app:connectedDebugAndroidTest
adb logcat -d -s meshbench

# T7-T9: follow "Running a block" in README.md with --es minutes 3, then:
adb pull /sdcard/Android/data/poc.mesh/files runs/emulator
python analysis/analyze.py runs/emulator
```

The micro-benchmarks in §6 are in [test-results/microbench](test-results/microbench):
- `Micro.java` runs against an automerge-java jar. Pass `sync` or `changes` as the first argument; set `NOSEQ=1` to drop the counter key and `BATCH=5` to sync once per 5 ops.
- `micro.mjs` runs against `@automerge/automerge` in Node.

### Raw data in `test-results/`

| File | Contents |
|---|---|
| `sync-bench-before-fix-1h.md` | `SyncBenchTest` output before the fixes (§5) |
| `sync-bench-fixed-1h.md`, `sync-bench-fixed-4h.md` | `SyncBenchTest` output after the fixes (§12) |
| `after-fix/poll_continuous_host_*.csv` | 1-minute check of the new `engine_queue` column (§12.6) |
| `idle_none_host_*.csv` | T7 telemetry |
| `poll_continuous_host_*.csv` | T8 telemetry |
| `poll_burst_host_*.csv` | T9 telemetry |
| `microbench/` | Harness sources: `Micro.java` and `micro.mjs` for §6, `fakepeer.py` for T8 and T9 |

---

## 12. Re-test after the fixes

### 12.1 What changed

| Where | Change |
|---|---|
| [CrdtNode.kt](app/src/main/java/poc/mesh/CrdtNode.kt) | Writes no longer send anything. `flush()` writes the `<node>/seq` counter once (if it changed) and then generates one sync message. `receive()` no longer replies straight away. |
| [MeshSync.kt](app/src/main/java/poc/mesh/MeshSync.kt) | Once the channel is open, `flush()` runs every second on the engine thread (`SYNC_INTERVAL_MS`). |
| [BenchService.kt](app/src/main/java/poc/mesh/BenchService.kt), [Telemetry.kt](app/src/main/java/poc/mesh/Telemetry.kt) | New CSV column `engine_queue`: the number of tasks waiting for the sync engine's thread. It reads 2–4 when healthy (just the timers) and climbs steadily once the engine can't keep up. |
| [analyze.py](analysis/analyze.py) | CPU stays a share of the whole phone, as decided. A new **sync** verdict on each mesh run requires the engine backlog to stay at 30 or fewer over the final quarter, which catches a saturated core that the whole-phone figure hides. Older CSVs without the column still load. |
| Tests | `CrdtNodeTest` now syncs in rounds. `SyncBenchTest` simulates second by second, the way the app runs, and takes `-PbenchHours`. `MeshLoopbackTest` measures latency over 20 ops. |
| Unchanged | The poll baseline: it still POSTs each write immediately and polls every second. See §12.7. |

### 12.2 Results at a glance

| # | Test | Result | Notes |
|---|---|---|---|
| T1 | CRDT convergence | **PASS** (0.4 s) | Same checks as before, with sync now in rounds |
| T2 | Analysis self-test | **PASS** | Now 8 verdicts, including sync PASS (backlog 4) and FAIL (backlog 200) |
| T3 | Continuous profile, 1 simulated hour | **PASS** (60 s, was 489 s) | 0.47 → 2.8 ms per op (was 3.1 → 23.5) |
| T4 | Burst profile, 1 simulated hour | **PASS** (14 s) | About 0.2 ms per op, flat |
| T3-4h | Continuous profile, **4 simulated hours** | **PASS** | 11.1 ms per op in the final 40 minutes |
| T4-4h | Burst profile, **4 simulated hours** | **PASS** | Levels off at about 0.39 ms per op |
| T5 | Reconnect catch-up | **PASS in memory** | Still over the 256 KB limit in 7 of 8 cases (F3 still open) |
| T6 | Mesh loopback on Android, **now on the release build** | **PASS** (85 s) | 193 B per op, 0 errors |
| T11 | 1-minute poll run checking the new `engine_queue` column | **PASS** | Backlog 2–3 throughout, 0 errors |

T7–T9 were not re-run. The idle and poll code paths are unchanged apart from the new column, which T11 checks.

### 12.3 Continuous profile, before and after (1 simulated hour)

| Sim time | Cost per op, before | Cost per op, after | Improvement |
|---|---|---|---|
| 10 min | 3.1 ms | 0.47 ms | 6.6× |
| 20 min | 8.0 ms | 0.92 ms | 8.6× |
| 30 min | 11.6 ms | 1.38 ms | 8.4× |
| 40 min | 15.4 ms | 1.84 ms | 8.4× |
| 50 min | 19.5 ms | 2.32 ms | 8.4× |
| 60 min | 23.5 ms | 2.81 ms | 8.4× |
| **Whole hour** | **13.5 ms** | **1.62 ms** | **8.3×** |

| Over the hour | Before | After |
|---|---|---|
| Sync messages | 72,844 | 7,200 (one per node per second) |
| Sync traffic | 15.3 MB (425 B per op) | 7.1 MB (198 B per op) |
| Largest message | 0.3 KB | 1.0 KB |
| Saved document | 742 KB | 671 KB |
| Growth in cost per op | 0.41 ms per minute | 0.047 ms per minute |

The burst profile changed less, because it was already batched: 500 ops per message. Cost per op over the hour went from 263 to 215 µs and now stays flat. The largest message went from 77 to 58 KB, and the document from 261 to 137 KB. With 58 KB per 500-op message, **a single burst can now hold about 2,200 ops per node** before it hits the 256 KB limit (it was about 1,700).

### 12.4 A full 4-hour block (simulated)

**Continuous profile:**

| Sim time | Ops, both nodes | Sync messages | Sync traffic | Largest message | Saved document | Cost per op, this interval |
|---|---|---|---|---|---|---|
| 40 min | 24,000 | 4,800 | 4.72 MB | 1.0 KB | 448 KB | 1.33 ms |
| 80 min | 48,000 | 9,600 | 9.52 MB | 1.0 KB | 895 KB | 3.33 ms |
| 120 min | 72,000 | 14,400 | 14.32 MB | 1.0 KB | 1,341 KB | 5.18 ms |
| 160 min | 96,000 | 19,200 | 19.12 MB | 1.0 KB | 1,786 KB | 7.04 ms |
| 200 min | 120,000 | 24,000 | 23.93 MB | 1.0 KB | 2,231 KB | 9.08 ms |
| 240 min | 144,000 | 28,800 | 28.73 MB | 1.0 KB | 2,676 KB | **11.12 ms** |

- The average over the block is 6.2 ms per op.
- **By the last 40 minutes, each node spends about 5 × 11.1 ≈ 56 ms of desktop CPU per second, about 5.6% of one core.** Before the fixes, the extrapolation was about 97 ms per op, or 49% of a core. The 1-hour extrapolation in §8.1 predicted about 10 ms; the measured 11.1 ms confirms it.
- The cost still grows in a straight line, by about 0.049 ms per simulated minute. Over 8 hours it would reach about 23 ms per op, or 12% of one desktop core per node. That's fine for this PoC; a deployment that runs for days would need history compaction (§9, item 7).
- The document reaches 2.7 MB after 4 hours, and cold-loading it takes 683 ms. Memory and storage stay modest.

**Burst profile:**

| Sim time | Ops, both nodes | Sync messages | Sync traffic | Largest message | Saved document | Cost per op, this interval |
|---|---|---|---|---|---|---|
| 40 min | 40,000 | 162 | 4.59 MB | 57.6 KB | 92 KB | 202 µs |
| 80 min | 80,000 | 322 | 9.37 MB | 57.6 KB | 181 KB | 275 µs |
| 120 min | 120,000 | 484 | 14.15 MB | 57.6 KB | 269 KB | 388 µs |
| 160 min | 160,000 | 646 | 18.93 MB | 57.6 KB | 355 KB | 383 µs |
| 200 min | 200,000 | 806 | 23.71 MB | 57.6 KB | 444 KB | 374 µs |
| 240 min | 240,000 | 966 | 28.53 MB | 58.1 KB | 536 KB | 385 µs |

- Cost per op levels off at about 0.39 ms from hour 2. Each node spends about 0.19 s of desktop CPU per burst, roughly 0.3% of one core averaged over the minute.
- Sync messages stay at 58 KB.
- Cold-loading the 536 KB document takes 955 ms. A list full of tombstones is slower to load than its size suggests.

### 12.5 Reconnect catch-up (F3 is still open)

| Scenario | Largest message, 1 h before fixes | 1 h after | 4 h after | Fits in 256 KB? |
|---|---|---|---|---|
| Continuous, replica offline 10 min | 1,174 KB | 1,069 KB | 1,069 KB | No |
| Continuous, brand-new replica | 786 KB | 724 KB | **2,887 KB** | No |
| Burst, replica offline 10 min | 1,529 KB | 1,035 KB | 1,044 KB | No |
| Burst, brand-new replica | 335 KB | **211 KB** | 831 KB | Only at 1 h after |

The fixes don't change this. A catch-up is still essentially one large message, and a brand-new replica's grows with the document. Reconnection still needs chunking (§9, item 6).

### 12.6 On Android

`MeshLoopbackTest` ran against the **release** build this time (the test APK was installed alongside `app-release.apk`; both are signed with the same key), so its CPU numbers are now representative.

| Measurement | Before (debug build) | After (release build) |
|---|---|---|
| Connection set-up | 194 ms | 2,295 ms (see note 1) |
| One-way sync latency | p50 3.4 ms | min 950, p50 1,002, max 1,046 ms (see note 2) |
| Continuous, 60 s: messages | 1,208 | 122 |
| Continuous, 60 s: sync payload per op | 420 B | 193 B |
| Continuous, 60 s: CPU, both nodes + harness | 6.9% of one core | 4.8% of one core (0.80% of the whole phone), about 2.4% of one core per node |
| Both nodes burst 500 ops: time to converge | 145 ms | 1,049 ms, 2 messages, 33 KB |
| Errors | 0 | 0 |

Notes:
1. **The slower connect is not a regression.** The test's joiner dialed before the host's socket was listening, so it waited out its 2-second retry. This race only exists because both peers start at the same moment inside one test; on two phones the host is started first.
2. **Latency is now about 1 s, as designed.** An op waits for the next sync tick. This test commits each op right after the previous one arrives, which lines it up with the tick, so it measures the worst case. Ops arriving at random times would wait about 0.5 s on average, plus the few milliseconds of transport measured before.

**T11, a 1-minute poll run through the service:** `engine_queue` read 3 in 33 rows and 2 in 27 rows (the workload, poll and stop timers; it reads 2 while one of them is running), then 0 in the final row after shutdown. There were 301 ops and 0 errors. The column works and its healthy baseline is well under the threshold of 30.

### 12.7 Updated outlook for the success criteria

| Criterion | Before the fixes | After the fixes |
|---|---|---|
| **CPU** (whole phone, ≤ +15 points) | **High risk:** the engine would saturate one core between hours 2 and 4, and the whole-phone figure would hide it | **Low risk, pending ARM numbers.** At hour 4: 5.6% of one desktop core per node. Under the 2–4× assumption, that's 11–22% of one phone core, or about 1.4–2.8% of an 8-core phone. The backlog check would flag saturation if it happened. |
| **Battery** (≤ +20% vs poll) | Medium–high risk | **Medium, lower than before.** The mesh now sends 1 message per second per node instead of about 10, with 193–200 B of payload per op. The HTTP baseline puts about 448 B per op on the wire. Not yet measured. |
| **Thermal** (≤ +5 °C) | Followed CPU | **Low risk,** following the lower CPU load. Not yet measured. |

**A fairness question for the team:** the mesh now batches its writes into one message a second, while the poll baseline still sends one HTTP request per write (5 per second) plus a poll every second. Data freshness is about the same, with the peer seeing a write within about 1 s either way. But the baseline wakes the radio more often, which favours the mesh in the battery comparison. If the baseline should batch too (POST pending writes with each 1 s poll), it's a small change to `PollSync`. That's a call about what "standard hub-and-spoke polling" should mean here, so I left it as it is.

### 12.8 Still open

1. **Reconnect and chunking (F3, §9 item 6).**
2. **Real ARM numbers (§9 item 4):** run `MeshLoopbackTest` once on one rugged phone. As here, install `app-release.apk` plus the test APK, then `adb shell am instrument -w -e class poc.mesh.MeshLoopbackTest poc.mesh.test/androidx.test.runner.AndroidJUnitRunner`.
3. **The poll baseline fairness question** above.
4. **The hardware protocol itself:** the 4-hour idle, poll and mesh blocks on the two phones.

**Reproducing §12:** `./gradlew :app:testDebugUnitTest` (about 1.5 min), `./gradlew :app:testDebugUnitTest --tests poc.mesh.SyncBenchTest -PbenchHours=4` (about 17 min), and `python analysis/analyze.py --selftest`. The "before" numbers in §5–§6 came from the code as it was before these changes.

## 13. Database API (added 2026-12-01)

App code can now use the mesh as a key-value database through `MeshSync`: `put(key, value)`, `get(key)`, `scan(prefix)` and `delete(key)`. Keys and values are strings. The API is described in README.md, "Database API".

- **Reads are local.** `get` and `scan` read this phone's replica and never wait on the network.
- **Writes sync in about 1 s.** `put` and `delete` commit locally and reach the peer on the next sync tick. Each one counts as an op, so the sync-lag numbers cover them.
- **Conflicts.** If both phones put the same key at once, both end up with the same single winner. A delete removes only the value that phone had seen, so a concurrent put on the other phone survives it.
- **Threads.** Each call runs on the engine thread and blocks until done. A call made on the engine thread itself, such as from a scheduled task, runs inline instead of deadlocking.

| Test | What it checks | Result |
|---|---|---|
| `CrdtNodeTest.keyValueApiConverges` (JVM) | Writes from both nodes, the same key written on both at once, delete against a concurrent put, deleting a missing key, and that benchmark keys stay out of `scan()` | Pass |
| `MeshLoopbackTest`, release build, emulator | A put on the host is readable on the joiner, and the joiner's delete reaches the host. A put made from the engine thread completes. | Pass; put → peer → delete round trip **1,981 ms**, about two 1 s sync ticks |
| Full JVM suite (`CrdtNodeTest`, `SyncBenchTest`) | No regressions from the change | 4 of 4 pass |

The same Android run, for comparison with §12.6: connect 165 ms; latency min 868, p50 1,000, max 1,128 ms; 193 B per op; 0.63% of all cores; burst converged in 1,029 ms; 0 errors.

**Cost on a desktop JVM** (one replica, 100 benchmark keys plus N app keys; a one-off measurement, not a kept test):

| App keys | put | get | scan by prefix (matches) | scan, all keys |
|---|---|---|---|---|
| 1,000 | 0.10 ms | 12 µs | 2.5 ms (11) | 2.9 ms |
| 10,000 | 0.12 ms | 15 µs | 20.6 ms (111) | 20.9 ms |
| 50,000 | 0.21 ms | 16 µs | 134 ms (1,111) | 143 ms |

`get` stays flat. `scan` reads every key in the document whatever the prefix, so it grows linearly: about 2 ms per 1,000 keys here, and likely 2–4× that on a phone. That's fine at this PoC's size, but a large data set would need an index.

Not included: the same API on the `poll` baseline (it only sends the benchmark writes), values other than strings (store JSON), and a way to call the API over adb.
