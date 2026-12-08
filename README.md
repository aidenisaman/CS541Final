# Serverless mesh database PoC

Two Android phones keep one Automerge (CRDT) document in sync over a direct WebRTC data channel, with no server and no leader. A foreground service runs a synthetic workload and logs CPU, battery and thermal readings once a second to a CSV on the phone. A small hub server provides the hub-and-spoke polling baseline that the battery criterion compares against.

| Path | What it is |
|---|---|
| `app/` | Android app (Kotlin, minSdk 29). `CrdtNode` = Automerge replica, `MeshSync` = WebRTC transport + signaling, sends one sync message per second, `PollSync` = HTTP polling baseline, `Telemetry` = 1 Hz CSV sampler, `BenchService` = one run |
| `server/hub.py` | Baseline REST hub for `mode=poll` (Python stdlib) |
| `analysis/analyze.py` | Summarises the CSVs and checks them against the success criteria in §6 of the design doc |

## Database API

App code reads and writes through `MeshSync`. Each call is thread-safe and blocks until done.

```kotlin
mesh.put("site/12", "status=clear")   // write locally; reaches the peer on the next 1 s sync
mesh.get("site/12")                   // "status=clear", or null
mesh.scan("site/")                    // every key starting with "site/" and its value, in key order
mesh.delete("site/12")
```

- Keys and values are strings. Encode structured values as JSON.
- Reads are local and never wait on the network. A write is visible on the other phone about 1 s later.
- Concurrent puts to the same key: both phones end up with the same single winner. A delete removes only the value that phone had seen, so a concurrent put on the other phone survives it.
- App keys are stored under `kv/` in the shared document, apart from the benchmark's `<node>/...` keys.
- Only the mesh has this API. The `poll` baseline only sends the benchmark writes.

## Build

Gradle 8.9 does not run on Java 23, so point `JAVA_HOME` at Android Studio's bundled JDK:

```sh
export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"   # PowerShell: $env:JAVA_HOME = "..."
./gradlew :app:testDebugUnitTest :app:assembleRelease
python analysis/analyze.py --selftest
```

Always measure with the release APK (`app/build/outputs/apk/release/app-release.apk`). Debuggable builds run slower and inflate the CPU numbers.

`testDebugUnitTest` includes `SyncBenchTest`, a simulated hour of each workload that takes about 1.5 minutes. Add `-PbenchHours=4` for a full 4-hour block (about 17 minutes). For a quick check, run `--tests poc.mesh.CrdtNodeTest` instead. `./gradlew :app:connectedDebugAndroidTest` runs `MeshLoopbackTest`, which puts both WebRTC peers on one attached phone or emulator; results go to logcat under the tag `meshbench`. The latest results are in [TEST_REPORT.md](TEST_REPORT.md).

## One-time phone setup

Do this on each phone. With both phones attached, add `-s <serial>` (from `adb devices`):

```sh
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell pm grant poc.mesh android.permission.POST_NOTIFICATIONS   # makes the silent run notification visible
adb shell dumpsys deviceidle whitelist +poc.mesh                    # keeps Doze off the app
```

Both phones must be on the same Wi-Fi access point, and the AP must not use client isolation (guest networks often do), because isolation blocks the direct peer-to-peer link. Don't use one phone as a hotspot for the other: the hotspot phone's battery numbers would no longer be comparable.

## Running a block

Unlock the phone's screen, then start the run. A run stops itself after `minutes`.

```sh
# mesh: start the host first, then the joiner (the joiner keeps retrying for ~5 min)
adb -s HOST shell am start -S -n poc.mesh/.MainActivity --es mode mesh --es role host --es workload continuous
adb -s JOIN shell am start -S -n poc.mesh/.MainActivity --es mode mesh --es role join --es peer <host phone IP> --es workload continuous

# poll baseline: start the hub on a laptop on the same Wi-Fi (allow port 8080 through its firewall)
python server/hub.py
adb -s HOST shell am start -S -n poc.mesh/.MainActivity --es mode poll --es role host --es hub http://<laptop IP>:8080 --es workload continuous
adb -s JOIN shell am start -S -n poc.mesh/.MainActivity --es mode poll --es role join --es hub http://<laptop IP>:8080 --es workload continuous

# idle baseline: telemetry only
adb -s HOST shell am start -S -n poc.mesh/.MainActivity --es mode idle --es role host
```

To get the host phone's IP: `adb -s HOST shell ip -4 addr show wlan0`.

Once both phones are running, **unplug USB and turn the screens off.** A phone that charges during a run makes its battery numbers worthless, and `analyze.py` flags any run where that happened. To stop a run early: `adb shell am force-stop poc.mesh`. Rows are flushed every second, so nothing is lost.

| Extra (`--es`) | Values | Default |
|---|---|---|
| `mode` | `idle`, `mesh`, `poll` | `idle` |
| `role` | `host`, `join` (also the node id in the CSV name) | `host` |
| `peer` | host phone's IP (mesh joiner only) | none |
| `hub` | `http://<ip>:8080` (poll only) | none |
| `workload` | `continuous` (profile 1), `burst` (profile 2) | `continuous` |
| `rate` | ops per second per node, continuous | `5` |
| `size`, `every` | ops per burst, seconds between bursts | `500`, `60` |
| `minutes` | run length | `240` |

### Protocol

Run each block for 4 h per device pair at 22 °C, screens off. Start every block at the same charge level (±5 %), because the discharge curve isn't linear:

1. `idle` (Wi-Fi on, no workload): the baseline for the CPU and thermal criteria
2. `poll` + `continuous`, then `mesh` + `continuous`
3. `poll` + `burst`, then `mesh` + `burst`

## Results

```sh
adb -s HOST pull /sdcard/Android/data/poc.mesh/files runs/host
adb -s JOIN pull /sdcard/Android/data/poc.mesh/files runs/join
python analysis/analyze.py runs
```

Each phone is judged against its own runs:

- **CPU:** mesh mean − idle mean must be at most 15 percentage points of the whole phone (all cores).
- **Battery:** mesh discharge must be at most 20 % above poll discharge for the same workload.
- **Thermal:** sustained temperature (mean over the run's final quarter) must be at most 5 °C above idle, checked on every readable thermal zone and on the battery.

- **Sync keeps up:** on mesh runs, the sync engine's backlog (`engine_queue`) must stay at 30 tasks or fewer over the run's final quarter. The engine is single-threaded, so on an 8-core phone it can max out one core while the whole-phone CPU figure still reads only 12.5%. This check catches that case.

At the end of a mesh run, `peer` (the peer's ops seen here) should be close to the other phone's `ops`, give or take the last second's writes.

CSV columns: `cpu_pct` (this process, share of all cores), `current_now` (raw: µA or mA, depending on the vendor), `charge_uah`, `batt_temp_c`, `plugged`, `thermal_status`/`thermal_headroom` (Android throttling signals), `heap_kb`/`native_heap_kb` (Automerge lives in native memory, so watch this for state bloat), `uid_tx/rx_bytes` (everything on the wire), `payload_*` (sync payload only), `engine_queue` (sync engine backlog: 2–4 timers when healthy, climbing once it falls behind), `tzN_<type>` (raw thermal zones), `events` (channel state changes, bursts, errors).

## Known limits

- **CPU is this app's process only.** Android 8+ blocks apps from reading system-wide `/proc/stat`. Kernel and Wi-Fi driver work shows up only in the battery numbers.
- **No tombstone pruning.** Automerge keeps the full history, and pruning it would mean both peers agreeing to restart the document. Bloat is bounded by run length (design doc §7). Watch `native_heap_kb` and `payload_*` over a run.
- **No reconnect.** If `dc_CLOSED` or `pc_FAILED` appears in `events` mid-run, the run is invalid.
- **No message chunking.** A sync message over 256 KiB counts as an error (`send_failed`). Normal runs stay well under it (58 KB per 500-op burst), but a reconnect catch-up would not fit.
- **Writes reach the peer within about 1 second,** because sync is batched once per second (TEST_REPORT.md §12).
- **The poll baseline uses plain HTTP, while the mesh pays for DTLS.** This favours the baseline, so a mesh pass is conservative. (WebRTC data channels always use DTLS. SRTP is media-only and doesn't apply here.)
- **Thermal zone names are vendor-specific.** Look at a device's `tz*` columns once to find which ones are core and which are skin.
