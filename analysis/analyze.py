"""Summarise run CSVs and check them against the design doc's success criteria (section 6).

usage: python analysis/analyze.py <dir>      searches <dir> recursively for run CSVs
       python analysis/analyze.py --selftest

Each device is compared with its own runs (same node, same workload):
  cpu      mesh mean cpu_pct - idle mean cpu_pct                     <= 15 percentage points
           (cpu_pct is a share of the whole phone: all cores)
  battery  mesh discharge rate / poll discharge rate - 1             <= +20 %
  thermal  sustained temp (mean over the run's final quarter) - idle's,
           worst of every readable thermal zone and the battery      <= +5 C
  sync     mesh engine backlog (engine_queue), max over final quarter <= 30 tasks
           The whole-phone CPU figure can't show one saturated core (a single-threaded engine
           on 8 cores tops out at 12.5%), so this check catches the sync falling behind.
"""
import csv
import statistics
import sys
import tempfile
from pathlib import Path

CPU_MAX_DELTA_PTS = 15.0
BATTERY_MAX_PENALTY = 0.20
THERMAL_MAX_DELTA_C = 5.0
ENGINE_QUEUE_MAX = 30  # normally just the 3-5 timers; once saturated it grows by about one task a second


def temp_c(raw):
    """Thermal zones report millidegrees on most devices, degrees on some."""
    t = float(raw)
    return t / 1000 if abs(t) > 200 else t


def summarise(path):
    with open(path, newline="") as f:
        rows = list(csv.DictReader(f))
    hours = (int(rows[-1]["elapsed_s"]) - int(rows[0]["elapsed_s"])) / 3600 if rows else 0
    if hours < 0.01:
        return None
    tail = rows[-max(1, len(rows) // 4):]
    temps = {}
    for col in rows[0]:
        if col == "batt_temp_c" or col.startswith("tz"):
            vals = [temp_c(r[col]) for r in tail if r[col] not in ("", "NaN")]
            if vals:
                temps[col] = statistics.fmean(vals)
    c0, c1 = int(rows[0]["charge_uah"]), int(rows[-1]["charge_uah"])
    return {
        "hours": hours,
        "cpu": statistics.fmean(float(r["cpu_pct"]) for r in rows),
        # The charge counter (uAh) is precise where the device supports it; battery percent is the fallback.
        "mah_h": (c0 - c1) / 1000 / hours if c0 > 0 and c1 > 0 and c0 != c1 else None,
        "pct_h": (int(rows[0]["batt_pct"]) - int(rows[-1]["batt_pct"])) / hours,
        "temps": temps,
        "plugged": any(r["plugged"] != "0" for r in rows),
        "errors": int(rows[-1]["errors"]),
        "ops": int(rows[-1]["ops_local"]),
        "peer_seq": int(rows[-1]["peer_seq"]),
        "queue": max(int(r["engine_queue"]) for r in tail) if "engine_queue" in rows[0] else None,  # absent in older CSVs
    }


def load(root):
    runs = {}
    # Files are mode_workload_node_timestamp.csv; sorted, so for repeated runs the latest wins.
    # shortcut: repeats are not averaged; average them once you run each block more than once.
    for p in sorted(Path(root).rglob("*.csv"), key=lambda p: p.name):
        parts = p.stem.split("_")
        if len(parts) < 4:
            continue
        s = summarise(p)
        if s:
            mode, workload, node = parts[:3]
            runs[(node, mode, workload)] = {**s, "file": p.name}
    return runs


def check(runs):
    """Returns (node, workload, criterion, value, ok); ok is None when it can't be judged."""
    results = []
    for (node, mode, workload), mesh in sorted(runs.items()):
        if mode != "mesh":
            continue
        idle, poll = runs.get((node, "idle", "none")), runs.get((node, "poll", workload))
        if mesh["queue"] is not None:
            results.append((node, workload, "sync", f"engine backlog {mesh['queue']} tasks", mesh["queue"] <= ENGINE_QUEUE_MAX))
        if idle:
            d = mesh["cpu"] - idle["cpu"]
            results.append((node, workload, "cpu", f"{d:+.1f} pts", d <= CPU_MAX_DELTA_PTS))
            deltas = {k: mesh["temps"][k] - idle["temps"][k] for k in mesh["temps"].keys() & idle["temps"].keys()}
            if deltas:
                k = max(deltas, key=deltas.get)
                results.append((node, workload, "thermal", f"{deltas[k]:+.1f} C ({k})", deltas[k] <= THERMAL_MAX_DELTA_C))
        if poll:
            unit = "mah_h" if mesh["mah_h"] and poll["mah_h"] else "pct_h"
            if poll[unit] > 0:
                p = mesh[unit] / poll[unit] - 1
                results.append((node, workload, "battery", f"{p:+.0%} ({unit})", p <= BATTERY_MAX_PENALTY))
            else:
                results.append((node, workload, "battery", "no discharge measured on poll run", None))
    return results


def report(root):
    runs = load(root)
    if not runs:
        sys.exit(f"no run CSVs under {root}")
    print(f"{'run':<44}{'hours':>6}{'cpu%':>7}{'mAh/h':>8}{'%/h':>6}{'maxT':>6}{'ops':>8}{'peer':>8}{'err':>5}")
    for key, s in sorted(runs.items()):
        mah = f"{s['mah_h']:.0f}" if s["mah_h"] else "-"
        max_t = f"{max(s['temps'].values()):.1f}" if s["temps"] else "-"
        print(f"{s['file'][:43]:<44}{s['hours']:>6.2f}{s['cpu']:>7.2f}{mah:>8}{s['pct_h']:>6.1f}{max_t:>6}"
              f"{s['ops']:>8}{s['peer_seq']:>8}{s['errors']:>5}")
        if s["plugged"]:
            print(f"  ! {s['file']}: device was charging during the run; its battery numbers are invalid")
        if s["errors"]:
            print(f"  ! {s['file']}: {s['errors']} errors; check the events column")
    print()
    results = check(runs)
    for node, workload, criterion, value, ok in results:
        verdict = {True: "PASS", False: "FAIL", None: "?"}[ok]
        print(f"{verdict:<5} {node:<5} {workload:<11} {criterion:<8} {value}")
    if not results:
        print("nothing to compare yet: needs idle_none and/or poll_<workload> runs next to the mesh runs")


def selftest():
    def fake(d, name, cpu, mah_h, temp, queue=4):
        with open(Path(d) / f"{name}_20260101-000000.csv", "w", newline="") as f:
            w = csv.writer(f)
            w.writerow(["elapsed_s", "cpu_pct", "batt_pct", "charge_uah", "batt_temp_c", "plugged",
                        "errors", "ops_local", "peer_seq", "engine_queue", "tz0_cpu", "events"])
            for t in range(0, 3601, 60):
                w.writerow([t, cpu, 100 - t // 720, int(3_000_000 - mah_h * 1000 * t / 3600), 30.0, 0,
                            0, t, t, queue, int(temp * 1000), ""])

    with tempfile.TemporaryDirectory() as d:
        fake(d, "idle_none_host", 1, 100, 35)
        fake(d, "poll_continuous_host", 2, 120, 36)
        fake(d, "mesh_continuous_host", 4, 130, 37)    # +3 pts, +8 %, +2 C: passes
        fake(d, "poll_burst_host", 3, 120, 36)
        fake(d, "mesh_burst_host", 20, 150, 41, 200)   # +19 pts, +25 %, +6 C, backlog 200: fails
        got = {(w, c): ok for _, w, c, _, ok in check(load(d))}
    assert got == {
        ("continuous", "cpu"): True, ("continuous", "thermal"): True, ("continuous", "battery"): True,
        ("continuous", "sync"): True,
        ("burst", "cpu"): False, ("burst", "thermal"): False, ("burst", "battery"): False, ("burst", "sync"): False,
    }, got
    assert temp_c("35000") == 35 and temp_c("30.0") == 30
    print("selftest ok")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    selftest() if sys.argv[1] == "--selftest" else report(sys.argv[1])
