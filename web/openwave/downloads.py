"""Movie and episode downloads into the data volume, one at a time, resumable."""
import shutil
import threading
import time

from . import net, providers
from .gate import cut

KEEP_FREE = 5 * 1024 ** 3


class Downloads:
    def __init__(self, store, hub):
        self.store, self.hub = store, hub
        self.dir = store.dir / "downloads"
        self.dir.mkdir(parents=True, exist_ok=True)
        self.wake = threading.Event()
        self.busy = threading.Lock()  # held while a provider connection is open
        self.current = None
        self.interrupt = threading.Event()
        self.response = None
        store.run("UPDATE downloads SET state='queued' WHERE state='active'")
        hub.on_idle = self.wake.set
        threading.Thread(target=self._loop, daemon=True).start()

    def path(self, row):
        return self.dir / row["file"]

    def add(self, item):
        row = self.store.one("SELECT * FROM downloads WHERE key=?", item["key"])
        if row:
            if row["state"] in ("paused", "failed"):
                self.store.run("UPDATE downloads SET state='queued', error='' WHERE key=?", item["key"])
        else:
            name = f'{item["pid"]}-{item["kind"]}-{item["ident"]}.{item["ext"] or "mp4"}'
            self.store.run("INSERT INTO downloads(key,state,file,created) VALUES(?,'queued',?,?)",
                           item["key"], name, int(time.time()))
        self.wake.set()

    def pause(self, key):
        self.store.run("UPDATE downloads SET state='paused' WHERE key=? AND state IN ('queued','active')", key)
        if self.current == key:
            self._cut()

    def remove(self, key):
        row = self.store.one("SELECT * FROM downloads WHERE key=?", key)
        if not row:
            return
        self.store.run("DELETE FROM downloads WHERE key=?", key)
        if self.current == key:
            self._cut()
            with self.busy:
                pass
        for path in (self.path(row), self.dir / (row["file"] + ".part")):
            path.unlink(missing_ok=True)

    def _cut(self):
        self.interrupt.set()
        cut(self.response)  # unblocks a read in the worker thread

    def release_provider(self):
        """Playback is about to connect: stop downloading and wait until the socket is closed."""
        had = self.current is not None
        if had:
            self._cut()
        with self.busy:
            pass
        if had:
            time.sleep(1.0)  # give the provider a moment to count the connection as closed

    def local_file(self, key):
        row = self.store.one("SELECT * FROM downloads WHERE key=? AND state='done'", key)
        if row and self.path(row).is_file():
            return self.path(row)
        return None

    def _loop(self):
        while True:
            self.wake.wait(5)
            self.wake.clear()
            if self.hub.uses_provider():
                continue
            row = self.store.one("SELECT * FROM downloads WHERE state='queued' ORDER BY created LIMIT 1")
            if not row:
                continue
            try:
                self._run(row)
            except Exception:  # keep the worker alive; details could contain addresses
                self._fail(row["key"], "The download stopped unexpectedly")
            self.wake.set()

    def _fail(self, key, message):
        self.store.run("UPDATE downloads SET state='failed', error=? WHERE key=? AND state IN ('queued','active')",
                       message, key)

    def _run(self, row):
        key = row["key"]
        item = self.store.one("SELECT * FROM items WHERE key=?", key)
        playlist = item and self.store.one("SELECT * FROM playlists WHERE id=?", item["pid"])
        if not playlist:
            return self._fail(key, "This title is no longer in the playlist")
        part = self.dir / (row["file"] + ".part")
        failures = 0
        with self.busy:
            self.current = key
            self.interrupt.clear()
            self.store.run("UPDATE downloads SET state='active', error='' WHERE key=? AND state='queued'", key)
            try:
                while failures < 6 and not self.interrupt.is_set() and not self.hub.uses_provider():
                    have = part.stat().st_size if part.exists() else 0
                    try:
                        response = net.open_url(providers.stream_url(playlist, item),
                                                {"Range": f"bytes={have}-"} if have else None)
                        self.response = response
                        with response:
                            if have and response.status != 206:
                                have = 0
                            length = int(response.headers.get("Content-Length") or 0)
                            total = have + length if length else 0
                            if shutil.disk_usage(self.dir).free - length < KEEP_FREE:
                                return self._fail(key, "Not enough space on the server")
                            got, noted = have, 0.0
                            with open(part, "ab" if have else "wb") as out:
                                while not self.interrupt.is_set():
                                    chunk = response.read(262144)
                                    if not chunk:
                                        break
                                    out.write(chunk)
                                    got += len(chunk)
                                    if time.monotonic() - noted > 1:
                                        noted = time.monotonic()
                                        failures = 0
                                        self.store.run("UPDATE downloads SET bytes=?, total=? WHERE key=?",
                                                       got, total, key)
                                        if shutil.disk_usage(self.dir).free < KEEP_FREE:
                                            return self._fail(key, "Not enough space on the server")
                        if self.interrupt.is_set():
                            break
                        if got and (not total or got >= total):
                            part.replace(self.dir / row["file"])
                            self.store.run("UPDATE downloads SET state='done', bytes=?, total=? WHERE key=?",
                                           got, got, key)
                            return
                        failures += 1
                    except net.FetchError as error:
                        if error.status in (401, 404, 410):
                            return self._fail(key, str(error))
                        if error.status == 416:
                            part.unlink(missing_ok=True)
                        failures += 1
                    except (OSError, ValueError, AttributeError):
                        failures += 1
                    if failures:
                        self.interrupt.wait(min(2 * failures, 20))
                if failures >= 6:
                    self._fail(key, "The provider kept dropping the download")
            finally:
                self.response = None
                self.current = None
                # Anything interrupted for playback goes back in the queue.
                self.store.run("UPDATE downloads SET state='queued' WHERE key=? AND state='active'", key)
