"""Hub-and-spoke baseline server for `mode=poll` runs. Python stdlib only, state in memory.

usage: python server/hub.py [port]     (default 8080; run it on a machine on the same Wi-Fi as both phones)

POST /ops                 body: JSON array of ops {"n": node, "k": key, "v": value, "s": seq}
GET  /ops?since=N&node=X  -> {"cursor": end, "ops": ops after N not written by X}; since=-1 returns just the cursor
"""
import json
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

ops, lock = [], threading.Lock()


class Hub(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"  # keep-alive, like a typical REST client/server pair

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

    def reply(self, obj):
        body = json.dumps(obj).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):  # a line per request would flood the console
        pass


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8080
    print(f"hub listening on :{port}")
    ThreadingHTTPServer(("0.0.0.0", port), Hub).serve_forever()
