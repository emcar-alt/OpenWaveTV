"""The only door to the provider during playback.

Accounts allow one connection, so the old one is fully closed before the next opens, and a
"busy" answer is retried briefly. FFmpeg is pointed at a loopback address served from here,
because on its own it opens a second connection before closing the first when it seeks. This
also keeps the provider login out of FFmpeg's command line.
"""
import re
import secrets
import socket
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from . import net

BUSY = {403, 407, 429, 458, 509}


def cut(response):
    """Closes the socket now, even if another thread is blocked reading it."""
    if response is None:
        return
    try:
        response.fp.raw._sock.shutdown(socket.SHUT_RDWR)
    except (AttributeError, OSError):
        pass


class Gate:
    def __init__(self):
        self.lock = threading.Lock()
        self.current = None
        self.closed_at = 0.0
        self.sources = {}
        gate = self

        class Handler(BaseHTTPRequestHandler):
            timeout = 120

            def log_message(self, *_):
                pass

            def do_GET(self):
                gate._serve(self)

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.server.daemon_threads = True
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def open(self, url, headers=None, stopped=None, attempts=5):
        for attempt in range(attempts):
            with self.lock:
                if stopped is not None and stopped.is_set():
                    raise net.FetchError("Playback was replaced by another request")
                if self.current is not None:
                    cut(self.current)
                    self.current = None
                    self.closed_at = time.monotonic()
                time.sleep(max(0.0, self.closed_at + 0.4 - time.monotonic()))
                try:
                    self.current = net.open_url(url, headers, timeout=25)
                    return self.current
                except net.FetchError as error:
                    if error.status not in BUSY or attempt == attempts - 1:
                        raise
            time.sleep(1.0 + attempt * 0.5)
        raise net.FetchError("Could not reach the server")

    def release(self, response=None):
        """Closes the open connection, or does nothing if `response` was already replaced."""
        with self.lock:
            if self.current is not None and (response is None or response is self.current):
                cut(self.current)
                self.current = None
                self.closed_at = time.monotonic()

    def register(self, url, stopped):
        token = secrets.token_urlsafe(18)
        self.sources = {token: (url, stopped)}  # only the newest session may connect
        return f"http://127.0.0.1:{self.server.server_address[1]}/{token}"

    def clear(self):
        self.sources = {}
        self.release()

    def _serve(self, handler):
        entry = self.sources.get(handler.path.lstrip("/"))
        if not entry:
            return handler.send_error(404)
        url, stopped = entry
        wanted = handler.headers.get("Range", "")
        headers = {"Range": wanted} if re.fullmatch(r"bytes=\d+-\d*", wanted) else None
        try:
            upstream = self.open(url, headers, stopped)
        except net.FetchError as error:
            return handler.send_error(error.status or 502)
        try:
            handler.send_response(upstream.status)
            for name in ("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges"):
                value = upstream.headers.get(name)
                if value:
                    handler.send_header(name, value)
            if upstream.status == 206 and not upstream.headers.get("Accept-Ranges"):
                handler.send_header("Accept-Ranges", "bytes")
            handler.end_headers()
            while not stopped.is_set():
                chunk = upstream.read1(131072)
                if not chunk:
                    break
                handler.wfile.write(chunk)
        except (OSError, ValueError, AttributeError):
            pass  # FFmpeg moved on, or this connection was replaced
        finally:
            self.release(upstream)
            try:
                upstream.close()
            except (OSError, ValueError):
                pass
