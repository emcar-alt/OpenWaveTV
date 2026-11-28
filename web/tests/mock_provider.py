"""A pretend Xtream provider on localhost: allows one stream at a time and drops live connections.
Media files are generated into .dev/media (see README). Test login: demo / demo-pass."""
import json
import re
import sys
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

MEDIA = Path(__file__).resolve().parent.parent / ".dev" / "media"
active = []          # open stream connections
lock = threading.Lock()
stats = {"max_active": 0, "refused": 0, "live_connects": 0}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def send(self, data, kind="application/json"):
        self.send_response(200)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        url = urllib.parse.urlsplit(self.path)
        q = dict(urllib.parse.parse_qsl(url.query))
        if url.path == "/stats":
            return self.send(json.dumps(stats).encode())
        if url.path == "/player_api.php":
            if (q.get("username"), q.get("password")) != ("demo", "demo-pass"):
                return self.send(b'{"user_info":{"auth":0}}')
            data = {
                "get_live_categories": [{"category_id": "1", "category_name": "Sports"}],
                "get_vod_categories": [{"category_id": "2", "category_name": "Films"}],
                "get_series_categories": [{"category_id": "3", "category_name": "Shows"}],
                "get_live_streams": [{"stream_id": 10, "name": "CA| TSN 1 HD", "category_id": "1"},
                                     {"stream_id": 11, "name": "US: FOX HD", "category_id": "1"},
                                     {"stream_id": 12, "name": "Test HEVC <img src=x>", "category_id": "1"},
                                     {"stream_id": 13, "name": "DAZN F1", "category_id": "1"}],
                "get_vod_streams": [{"stream_id": 20, "name": "Sample Film (2020)", "category_id": "2",
                                     "container_extension": "mkv"}],
                "get_series": [{"series_id": 30, "name": "Sample Show", "category_id": "3"}],
                "get_series_info": {"info": {"plot": "A test series."}, "episodes": {
                    str(s): [{"id": str(s * 100 + e), "episode_num": e, "title": f"Part {e}",
                              "container_extension": "mkv"} for e in (1, 2, 3)] for s in (1, 2)}},
            }.get(q.get("action"), [])
            return self.send(json.dumps(data).encode())
        match = re.fullmatch(r"/(live|movie|series)/demo/demo-pass/(\d+)\.\w+", url.path)
        if not match:
            return self.send_error(404)
        me = object()
        with lock:
            if active:
                stats["refused"] += 1
                return self.send_error(407)
            active.append(me)
            stats["max_active"] = max(stats["max_active"], len(active))
        try:
            if match[1] == "live":
                self.live(MEDIA / ("hevc.ts" if match[2] == "12" else "live.ts"))
            else:
                self.file(MEDIA / "movie.mkv")
        except (BrokenPipeError, ConnectionResetError):
            pass
        finally:
            with lock:
                if me in active:
                    active.remove(me)

    def live(self, path):
        stats["live_connects"] += 1
        data = path.read_bytes()
        self.send_response(200)
        self.send_header("Content-Type", "video/mp2t")
        self.end_headers()
        rate = len(data) / 70          # a little faster than real time
        sent, began = 0, time.time()
        burst = int(rate * 12)
        while sent < len(data):
            self.wfile.write(data[sent:sent + 32768])
            sent += 32768
            if sent > burst:
                time.sleep(max(0, (sent - burst) / rate - (time.time() - began)))
            if time.time() - began > 15:
                return                 # drop the connection, as a flaky provider does
        self.close_connection = True

    def file(self, path):
        data = path.read_bytes()
        start, end, status = 0, len(data) - 1, 200
        match = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
        if match:
            start, status = int(match[1]), 206
            end = int(match[2]) if match[2] else end
        self.send_response(status)
        self.send_header("Content-Length", str(end - start + 1))
        self.send_header("Accept-Ranges", "bytes")
        if status == 206:
            self.send_header("Content-Range", f"bytes {start}-{end}/{len(data)}")
        self.end_headers()
        self.wfile.write(data[start:end + 1])


if __name__ == "__main__":
    server = ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1]) if len(sys.argv) > 1 else 8765), Handler)
    server.daemon_threads = True
    server.serve_forever()
