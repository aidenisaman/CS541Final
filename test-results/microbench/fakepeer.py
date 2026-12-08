"""Plays the 'join' phone against the hub: continuous = 5 ops/s, burst = 500 ops every N s."""
import json, sys, time, urllib.request
mode, secs, every = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]) if len(sys.argv) > 3 else 60
def post(ops):
    req = urllib.request.Request("http://127.0.0.1:8080/ops", json.dumps(ops).encode(), {"Content-Type": "application/json"})
    urllib.request.urlopen(req).read()
seq, end = 0, time.time() + secs
while time.time() < end:
    if mode == "continuous":
        seq += 1; post([{"n": "join", "k": f"asset/{seq % 100}", "v": "1.0,2.0", "s": seq}]); time.sleep(0.2)
    else:
        post([{"n": "join", "k": "events", "v": f"evt-{s}", "s": s} for s in range(seq + 1, seq + 501)]); seq += 500; time.sleep(every)
print(f"fakepeer {mode} sent {seq} ops")
