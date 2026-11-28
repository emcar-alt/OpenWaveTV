"""HTTP server: login, API, artwork cache, stream files and the web page."""
import hashlib
import hmac
import json
import mimetypes
import os
import re
import secrets
import shutil
import threading
import time
import urllib.parse
from http import HTTPStatus
from http.cookies import SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from . import extras, net, providers, sports
from .downloads import Downloads
from .media import Hub, MediaError
from .store import Store

STATIC = Path(__file__).resolve().parent.parent / "static"
SESSION_DAYS = 30
PAGE = 120
IMAGE_CACHE_BYTES = 500 * 1024 * 1024
HASH_ROUNDS = 600_000


class ApiError(Exception):
    def __init__(self, message, status=400):
        super().__init__(message)
        self.status = status


def hash_password(password, salt):
    return hashlib.pbkdf2_hmac("sha256", password.encode(), bytes.fromhex(salt), HASH_ROUNDS).hex()


def token_hash(token):
    return hashlib.sha256(token.encode()).hexdigest()


class App:
    def __init__(self, data_dir):
        os.umask(0o077)
        self.store = Store(data_dir)
        self.hub = Hub(self.store.dir)
        self.downloads = Downloads(self.store, self.hub)
        self.images = self.store.dir / "images"
        self.images.mkdir(exist_ok=True)
        self.subs = self.store.dir / "subtitles"
        self.subs.mkdir(exist_ok=True)
        self.failures = []
        self.auth_lock = threading.Lock()
        self.sync_lock = threading.Lock()
        self.image_gate = threading.Semaphore(8)
        self.image_writes = 0
        self.setup_code = ""
        if not self.store.setting("password"):
            self.setup_code = self.store.setting("setup_code")
            if not self.setup_code:
                self.setup_code = secrets.token_hex(8)
                self.store.set_setting("setup_code", self.setup_code)

    # ---------- login ----------
    def throttle(self, ip):
        now = time.time()
        with self.auth_lock:
            self.failures = [f for f in self.failures if now - f[0] < 900]
            if sum(f[1] == ip for f in self.failures) >= 8 or len(self.failures) >= 40:
                raise ApiError("Too many attempts. Wait 15 minutes and try again.", 429)

    def failed(self, ip):
        with self.auth_lock:
            self.failures.append((time.time(), ip))
        time.sleep(0.5)

    def new_session(self):
        token = secrets.token_urlsafe(32)
        self.store.run("DELETE FROM sessions WHERE expires<?", int(time.time()))
        self.store.run("INSERT INTO sessions VALUES(?,?)", token_hash(token),
                       int(time.time()) + SESSION_DAYS * 86400)
        return token

    def authed(self, token):
        return bool(token) and bool(self.store.one(
            "SELECT 1 FROM sessions WHERE token_hash=? AND expires>?", token_hash(token), int(time.time())))

    def set_password(self, password):
        if len(password) < 10:
            raise ApiError("Use a password of at least 10 characters")
        salt = secrets.token_hex(16)
        self.store.set_setting("salt", salt)
        self.store.set_setting("password", hash_password(password, salt))
        self.store.set_setting("setup_code", "")
        self.setup_code = ""

    def check_password(self, password):
        stored = self.store.setting("password")
        return bool(stored) and hmac.compare_digest(
            stored, hash_password(password, self.store.setting("salt")))

    # ---------- items ----------
    def item(self, key):
        row = self.store.one("SELECT * FROM items WHERE key=?", key or "")
        if not row:
            raise ApiError("That title is no longer in the playlist", 404)
        return row

    def view(self, rows):
        """Public form of items: never includes stream addresses."""
        if not rows:
            return []
        keys = [r["key"] for r in rows]
        marks = ",".join("?" * len(keys))
        favs = {r["key"] for r in self.store.all(f"SELECT key FROM favorites WHERE key IN ({marks})", *keys)}
        watch = {r["key"]: r for r in self.store.all(f"SELECT * FROM watch WHERE key IN ({marks})", *keys)}
        downs = {r["key"]: r["state"] for r in self.store.all(
            f"SELECT key,state FROM downloads WHERE key IN ({marks})", *keys)}
        now, result = int(time.time()), []
        for r in rows:
            out = {"key": r["key"], "kind": r["kind"], "name": r["name"], "group": r["grp"],
                   "logo": bool(r["logo"]), "fav": r["key"] in favs, "download": downs.get(r["key"]),
                   "parent": r["parent"], "season": r["season"], "episode": r["episode"]}
            w = watch.get(r["key"])
            if w:
                out.update(position=w["position"], duration=w["duration"], watched=bool(w["watched"]))
            if r["kind"] == "live" and r["epg_id"]:
                guide = self.store.all("SELECT start,stop,title FROM epg WHERE pid=? AND channel=? AND stop>? "
                                       "ORDER BY start LIMIT 2", r["pid"], r["epg_id"], now)
                if guide:
                    out["guide"] = guide
            result.append(out)
        return result

    def items(self, query):
        kind = query.get("kind", "")
        where, args = ["kind IN ('live','movie','series')"], []
        if kind:
            where, args = ["kind=?"], [kind]
        if query.get("group"):
            where.append("grp=?")
            args.append(query["group"])
        words = query.get("q", "").split()[:6]
        for word in words:
            escaped = word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
            where.append("name LIKE ? ESCAPE '\\'")
            args.append(f"%{escaped}%")
        offset = max(0, int(query.get("offset", 0) or 0))
        order = "CASE kind WHEN 'live' THEN 0 WHEN 'movie' THEN 1 ELSE 2 END, pid, ord"
        rows = self.store.all(f"SELECT * FROM items WHERE {' AND '.join(where)} ORDER BY {order} "
                              f"LIMIT {PAGE + 1} OFFSET ?", *args, offset)
        return {"items": self.view(rows[:PAGE]), "more": len(rows) > PAGE}

    def home(self):
        def joined(sql):
            return self.view(self.store.all(sql))
        continuing = joined(
            "SELECT i.* FROM watch w JOIN items i ON i.key=w.key WHERE w.watched=0 AND w.position>0 "
            "ORDER BY w.updated DESC LIMIT 20")
        return {
            "continue": continuing,
            "recent": joined("SELECT i.* FROM recent r JOIN items i ON i.key=r.key ORDER BY r.updated DESC LIMIT 20"),
            "favorites": joined("SELECT i.* FROM favorites f JOIN items i ON i.key=f.key ORDER BY f.added DESC LIMIT 40"),
            "movies": joined("SELECT * FROM items WHERE kind='movie' ORDER BY ord LIMIT 20"),
            "series": joined("SELECT * FROM items WHERE kind='series' ORDER BY ord LIMIT 20")}

    def progress(self, key, position, duration):
        """Near the end counts as watched; a few seconds never erases a saved place."""
        item = self.item(key)
        if item["kind"] == "live" or duration <= 0 or position < 0:
            return
        if position >= duration * 0.93:
            watched, position = 1, 0
        elif position >= 15:
            watched = 0
        else:
            return
        self.store.run("INSERT OR REPLACE INTO watch VALUES(?,?,?,?,?)",
                       key, position, duration, watched, int(time.time()))

    def set_watched(self, keys, watched):
        now = int(time.time())

        def write(db):
            for key in keys[:2000]:
                db.execute("INSERT OR REPLACE INTO watch VALUES(?,0,0,?,?)", (key, int(bool(watched)), now))
        self.store.transaction(write)

    # ---------- playlists ----------
    def playlists(self):
        rows = self.store.all("SELECT id,name,type,synced,status FROM playlists ORDER BY rowid")
        for r in rows:
            r["counts"] = {c["kind"]: c["n"] for c in self.store.all(
                "SELECT kind,COUNT(*) n FROM items WHERE pid=? GROUP BY kind", r["id"])}
        return rows

    def add_playlist(self, body):
        kind = body.get("type")
        source = str(body.get("source", "")).strip()
        if kind not in ("xtream", "m3u") or urllib.parse.urlsplit(source).scheme not in ("http", "https"):
            raise ApiError("Enter an http or https address")
        if kind == "xtream" and not (body.get("username") and body.get("password")):
            raise ApiError("Enter the Xtream username and password")
        pid = secrets.token_hex(4)
        self.store.run("INSERT INTO playlists(id,name,type,source,username,password,epg_url) VALUES(?,?,?,?,?,?,?)",
                       pid, str(body.get("name") or "My playlist")[:80], kind, source.rstrip("/") if kind == "xtream" else source,
                       str(body.get("username", "")).strip(), str(body.get("password", "")).strip(),
                       str(body.get("epg_url", "")).strip())
        try:
            self.sync(pid)
        except ApiError:
            self.remove_playlist(pid)
            raise
        return pid

    def sync(self, pid):
        if not self.store.one("SELECT 1 FROM playlists WHERE id=?", pid):
            raise ApiError("Unknown playlist", 404)
        with self.sync_lock:
            try:
                return providers.sync(self.store, pid)
            except net.FetchError as error:
                self.store.run("UPDATE playlists SET status=? WHERE id=?", str(error), pid)
                raise ApiError(str(error), 502) from None

    def remove_playlist(self, pid):
        for row in self.store.all("SELECT key FROM downloads WHERE key LIKE ?", pid + ":%"):
            self.downloads.remove(row["key"])
        self.hub.stop()
        for table in ("items", "epg"):
            self.store.run(f"DELETE FROM {table} WHERE pid=?", pid)
        for table in ("favorites", "watch", "recent", "series_fetch"):
            self.store.run(f"DELETE FROM {table} WHERE key LIKE ?", pid + ":%")
        self.store.run("DELETE FROM playlists WHERE id=?", pid)

    def keep_fresh(self):
        """Providers rename event channels, so reload twice a day when nothing is playing."""
        while True:
            time.sleep(900)
            for p in self.store.all("SELECT id,synced FROM playlists"):
                if time.time() - p["synced"] > 12 * 3600 and not self.hub.session:
                    try:
                        self.sync(p["id"])
                    except (ApiError, Exception):
                        pass

    # ---------- playback ----------
    def play(self, body):
        item = self.item(body.get("key"))
        if item["kind"] == "series":
            raise ApiError("Choose an episode")
        playlist = self.store.one("SELECT * FROM playlists WHERE id=?", item["pid"])
        local = self.downloads.local_file(item["key"])
        live = item["kind"] == "live"
        source = str(local) if local else providers.stream_url(playlist, item)
        hold = min(60, max(4, int(body.get("hold", 12) or 12)))
        try:
            session = self.hub.start(
                item["key"], live, source, remote=not local, start=float(body.get("start", 0) or 0),
                audio=int(body.get("audio", 0) or 0), hevc_ok=bool(body.get("hevc", True)), hold=hold,
                before_connect=self.downloads.release_provider)
        except MediaError as error:
            raise ApiError(str(error), 502) from None
        self.store.run("INSERT OR REPLACE INTO recent VALUES(?,?)", item["key"], int(time.time()))
        self.store.run("DELETE FROM recent WHERE key NOT IN (SELECT key FROM recent ORDER BY updated DESC LIMIT 40)")
        name = "file" if session.mode == "direct" else "index.m3u8"
        return {"sid": session.sid, "mode": session.mode, "url": f"/stream/{session.sid}/{name}",
                "offset": session.offset, "duration": 0 if live else session.info["duration"],
                "live": live, "local": bool(local), "audio": session.info["audio"], "hold": hold,
                "item": self.view([item])[0]}

    def next_episode(self, key):
        item = self.item(key)
        if item["kind"] != "episode":
            return None
        row = self.store.one(
            "SELECT * FROM items WHERE parent=? AND (season>? OR (season=? AND episode>?)) "
            "ORDER BY season,episode LIMIT 1", item["parent"], item["season"], item["season"], item["episode"])
        return self.view([row])[0] if row else None

    # ---------- subtitles ----------
    def subtitle_cues(self, key, language, index):
        item = self.item(key)
        results = extras.search_subtitles(self.store, item, language)
        if not 0 <= index < len(results):
            raise ApiError("Search for subtitles again", 404)
        url = results[index]["url"]
        path = self.subs / (hashlib.sha256(url.encode()).hexdigest() + ".srt")
        if not path.exists():
            path.write_bytes(net.read(url, 5_000_000))
        data = path.read_bytes()
        try:
            text = data.decode("utf-8-sig")
        except UnicodeDecodeError:
            text = data.decode("cp1252", "replace")
        return extras.parse_cues(text)

    def align(self, body):
        session = self.hub.get(str(body.get("sid", "")))
        if not session or session.live:
            raise ApiError("Auto-sync works while a film or episode is playing", 409)
        cues = self.subtitle_cues(session.key, body.get("lang", "en"), int(body.get("index", 0)))
        source = session.source if session.mode == "direct" else session.folder / "index.m3u8"
        energy = extras.speech_energy(source)
        session.touched = time.monotonic()
        return extras.align(energy, session.offset, cues)

    # ---------- sports ----------
    def match(self, body):
        events = sports.events(body.get("league", ""))
        event = next((e for e in events if e["id"] == str(body.get("id"))), None)
        if not event:
            raise ApiError("That game is no longer listed", 404)
        rows = self.store.all("SELECT key,name,grp,epg_id,pid FROM items WHERE kind='live'")
        guide = {}
        low, high = event["start"] - 6 * 3600, event["start"] + 3600
        for r in self.store.all("SELECT * FROM epg WHERE start BETWEEN ? AND ?", low, high):
            guide.setdefault((r["pid"], r["channel"]), []).append(r)
        found = sports.find_channels(event, rows, lambda c: guide.get((c["pid"], c["epg_id"]), []),
                                     os.environ.get("HOME_COUNTRY", "US"))
        return {"event": event, "matches": found}

    # ---------- artwork ----------
    def image(self, key):
        row = self.store.one("SELECT logo FROM items WHERE key=?", key)
        if not row or not row["logo"]:
            raise ApiError("No artwork", 404)
        path = self.images / hashlib.sha256(row["logo"].encode()).hexdigest()
        if not path.exists():
            if not self.image_gate.acquire(timeout=15):
                raise ApiError("Busy", 503)
            try:
                try:
                    data, kind = net.read_public(row["logo"], 3_000_000)
                except net.FetchError:
                    data, kind = b"", ""
                if kind == "image/svg+xml" or not sniff(data):
                    data = b""  # remembered as missing
                temp = path.with_suffix(f".{threading.get_ident()}.tmp")
                temp.write_bytes(data)
                temp.replace(path)
            finally:
                self.image_gate.release()
            self.image_writes += 1
            if self.image_writes % 200 == 0:
                self.prune_images()
        data = path.read_bytes()
        if not data:
            raise ApiError("No artwork", 404)
        return data, sniff(data)

    def prune_images(self):
        files = sorted(self.images.iterdir(), key=lambda p: p.stat().st_mtime, reverse=True)
        used = 0
        for p in files:
            used += p.stat().st_size
            if used > IMAGE_CACHE_BYTES:
                p.unlink(missing_ok=True)

    def download_list(self):
        rows = self.store.all("SELECT d.state,d.bytes,d.total,d.error,i.* FROM downloads d "
                              "JOIN items i ON i.key=d.key ORDER BY d.created DESC")
        views = self.view(rows)
        for view, row in zip(views, rows):
            view.update(download=row["state"], bytes=row["bytes"], total=row["total"], error=row["error"])
        usage = shutil.disk_usage(self.store.dir)
        return {"items": views, "free": usage.free, "waiting": self.hub.uses_provider()}

    # ---------- routes ----------
    def get(self, path, q):
        if path == "/api/home":
            return self.home()
        if path == "/api/playlists":
            return {"playlists": self.playlists()}
        if path == "/api/groups":
            return {"groups": self.store.all("SELECT grp name, COUNT(*) count FROM items WHERE kind=? "
                                             "GROUP BY grp ORDER BY MIN(pid), MIN(ord)", q.get("kind", "live"))}
        if path == "/api/items":
            return self.items(q)
        if path == "/api/favorites":
            return {"items": self.view(self.store.all(
                "SELECT i.* FROM favorites f JOIN items i ON i.key=f.key ORDER BY f.added DESC"))}
        if path == "/api/series":
            series = self.item(q.get("key"))
            if series["kind"] != "series":
                raise ApiError("Not a series")
            plot = providers.fetch_series(self.store, series, force=q.get("refresh") == "1")
            episodes = self.store.all("SELECT * FROM items WHERE parent=? ORDER BY season,episode,ord", series["key"])
            views = self.view(episodes)
            last = self.store.one(
                "SELECT i.key FROM watch w JOIN items i ON i.key=w.key WHERE i.parent=? AND (w.watched=1 OR w.position>0) "
                "ORDER BY w.updated DESC, i.season DESC, i.episode DESC LIMIT 1", series["key"])
            return {"series": self.view([series])[0], "plot": plot, "episodes": views,
                    "last": last and last["key"]}
        if path == "/api/session":
            session = self.hub.get(q.get("sid", ""))
            if not session:
                raise ApiError("Playback ended on the server, or moved to another device", 410)
            return self.hub.stats(session)
        if path == "/api/next":
            return {"item": self.next_episode(q.get("key"))}
        if path == "/api/downloads":
            return self.download_list()
        if path == "/api/sports":
            return {"leagues": [l[2] for l in sports.LEAGUES],
                    "events": sports.events(q.get("league") or "NFL")}
        if path == "/api/subtitles":
            results = extras.search_subtitles(self.store, self.item(q.get("key")), q.get("lang", "en"))
            return {"results": [{"index": i, "release": r["release"]} for i, r in enumerate(results)]}
        if path == "/api/subtitle":
            return {"cues": self.subtitle_cues(q.get("key"), q.get("lang", "en"), int(q.get("index", 0)))}
        if path == "/api/pref":
            return {"value": self.store.setting("pref:" + q.get("name", "")[:200])}
        if path == "/api/intro":
            return extras.intro_segments(self.store, self.item(q.get("key")))
        raise ApiError("Not found", 404)

    def post(self, path, body):
        if path == "/api/playlists":
            return {"id": self.add_playlist(body), "playlists": self.playlists()}
        if path == "/api/playlists/sync":
            return {"count": self.sync(body.get("id", ""))}
        if path == "/api/playlists/guide":
            return {"count": providers.refresh_epg(self.store, str(body.get("id", "")))
                    if self.store.one("SELECT 1 FROM playlists WHERE id=?", str(body.get("id", ""))) else 0}
        if path == "/api/playlists/remove":
            self.remove_playlist(str(body.get("id", "")))
            return {}
        if path == "/api/pref":
            self.store.set_setting("pref:" + str(body.get("name", ""))[:200], str(body.get("value", ""))[:500])
            return {}
        if path == "/api/favorite":
            key = self.item(body.get("key"))["key"]
            if body.get("on"):
                self.store.run("INSERT OR REPLACE INTO favorites VALUES(?,?)", key, int(time.time()))
            else:
                self.store.run("DELETE FROM favorites WHERE key=?", key)
            return {}
        if path == "/api/progress":
            self.progress(body.get("key"), float(body.get("position", 0)), float(body.get("duration", 0)))
            return {}
        if path == "/api/watched":
            self.set_watched([str(k) for k in body.get("keys", [])], body.get("watched"))
            return {}
        if path == "/api/recent/clear":
            self.store.run("DELETE FROM recent")
            return {}
        if path == "/api/play":
            return self.play(body)
        if path == "/api/stop":
            if body.get("sid"):
                self.hub.stop(str(body["sid"]))
            return {}
        if path == "/api/align":
            return self.align(body)
        if path == "/api/download":
            action, key = body.get("action"), str(body.get("key", ""))
            if action == "add":
                item = self.item(key)
                if item["kind"] not in ("movie", "episode"):
                    raise ApiError("Only films and episodes can be downloaded")
                self.downloads.add(item)
            elif action == "pause":
                self.downloads.pause(key)
            elif action == "remove":
                if self.hub.session and self.hub.session.key == key:
                    self.hub.stop()
                self.downloads.remove(key)
            return {}
        if path == "/api/match":
            return self.match(body)
        raise ApiError("Not found", 404)


def sniff(data):
    for magic, kind in ((b"\x89PNG", "image/png"), (b"\xff\xd8\xff", "image/jpeg"),
                        (b"GIF8", "image/gif")):
        if data.startswith(magic):
            return kind
    if data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        return "image/webp"
    return ""


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "OpenWave"
    sys_version = ""
    timeout = 120
    app = None
    secure_cookie = True
    trust_proxy = False

    def log_message(self, *_):
        pass

    def client_ip(self):
        if self.trust_proxy:
            forwarded = self.headers.get("X-Forwarded-For", "").split(",")[-1].strip()
            if forwarded:
                return forwarded
        return self.client_address[0]

    def token(self):
        cookie = SimpleCookie()
        try:
            cookie.load(self.headers.get("Cookie", ""))
        except Exception:
            return ""
        return cookie["ow"].value if "ow" in cookie else ""

    def head(self, status, kind, length, headers=()):
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(length))
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Content-Security-Policy",
                         "default-src 'self'; img-src 'self' data:; media-src 'self' blob:; "
                         "worker-src 'self' blob:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'")
        if not any(h[0] == "Cache-Control" for h in headers):
            self.send_header("Cache-Control", "no-store")
        for name, value in headers:
            self.send_header(name, value)
        if self.close_connection:
            self.send_header("Connection", "close")
        self.end_headers()

    def reply(self, data, kind="application/json", status=200, headers=()):
        if not isinstance(data, bytes):
            data = json.dumps(data).encode()
        self.head(status, kind, len(data), headers)
        if self.command != "HEAD":
            self.wfile.write(data)

    def send_file(self, path, kind, headers=()):
        try:
            handle = open(path, "rb")
        except OSError:
            raise ApiError("Not found", 404) from None
        with handle:
            size = os.fstat(handle.fileno()).st_size
            start, end, status = 0, size - 1, 200
            match = re.fullmatch(r"bytes=(\d*)-(\d*)", self.headers.get("Range", ""))
            if match and (match[1] or match[2]):
                if match[1]:
                    start = int(match[1])
                    end = min(int(match[2]), size - 1) if match[2] else size - 1
                else:
                    start = max(0, size - int(match[2]))
                if start > end or start >= size:
                    return self.reply(b"", status=416, headers=[("Content-Range", f"bytes */{size}")])
                status = 206
            extra = [("Accept-Ranges", "bytes"), *headers]
            if status == 206:
                extra.append(("Content-Range", f"bytes {start}-{end}/{size}"))
            length = max(0, end - start + 1)
            self.head(status, kind, length, extra)
            if self.command == "HEAD":
                return
            handle.seek(start)
            while length:
                chunk = handle.read(min(262144, length))
                if not chunk:
                    self.close_connection = True
                    break
                self.wfile.write(chunk)
                length -= len(chunk)

    def guard(self, work):
        try:
            work()
        except ApiError as error:
            self.reply({"error": str(error)}, status=error.status)
        except net.FetchError as error:
            self.reply({"error": str(error)}, status=502)
        except (BrokenPipeError, ConnectionResetError, TimeoutError):
            self.close_connection = True
        except (ValueError, TypeError, KeyError, AttributeError):
            self.reply({"error": "That request wasn't understood"}, status=400)
        except Exception as error:
            print(f"error: {type(error).__name__}", flush=True)  # type only: messages may hold addresses
            self.close_connection = True
            self.reply({"error": "Something went wrong on the server"}, status=500)

    def do_GET(self):
        self.guard(self.handle_get)

    do_HEAD = do_GET

    def handle_get(self):
        url = urllib.parse.urlsplit(self.path)
        path, query = url.path, {k: v[0] for k, v in urllib.parse.parse_qs(url.query).items()}
        app = self.app
        if path == "/healthz":
            return self.reply(b"ok", "text/plain")
        if path == "/api/state":
            return self.reply({"needsSetup": not app.store.setting("password"),
                               "authed": app.authed(self.token())})
        if not path.startswith(("/api/", "/stream/", "/img")):
            name = "index.html" if path == "/" else path.lstrip("/")
            if not re.fullmatch(r"[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)?", name) or ".." in name:
                raise ApiError("Not found", 404)
            kind = mimetypes.guess_type(name)[0] or "application/octet-stream"
            if name.endswith(".webmanifest"):
                kind = "application/manifest+json"
            return self.send_file(STATIC / name, kind, [("Cache-Control", "no-cache")])
        if not app.authed(self.token()):
            raise ApiError("Sign in first", 401)
        if path == "/img":
            data, kind = app.image(query.get("key", ""))
            return self.reply(data, kind, headers=[("Cache-Control", "private, max-age=604800")])
        if path == "/api/download-file":
            file = app.downloads.local_file(query.get("key", ""))
            if not file:
                raise ApiError("That download isn't finished", 404)
            title = app.item(query["key"])["name"]
            safe = re.sub(r'[^\w .()\-]+', "_", title).strip()[:150] or "video"
            disposition = f"attachment; filename*=UTF-8''{urllib.parse.quote(safe + file.suffix)}"
            return self.send_file(file, "application/octet-stream", [("Content-Disposition", disposition)])
        match = re.fullmatch(r"/stream/([A-Za-z0-9_-]+)/(file|index\.m3u8|init\.mp4|s\d+\.(?:ts|m4s))", path)
        if match:
            session = app.hub.get(match[1])
            if not session:
                raise ApiError("Playback ended", 410)
            name = match[2]
            if name == "file":
                if session.mode != "direct":
                    raise ApiError("Not found", 404)
                return self.send_file(session.source, "video/mp4")
            if name == "index.m3u8":
                text = session.playlist_text()
                if session.live:  # start behind the live edge so short drops don't reach the screen
                    hold = min(40, max(6, int(session.ahead()) - 4))
                    text = text.replace("#EXTM3U\n", f"#EXTM3U\n#EXT-X-START:TIME-OFFSET=-{hold}\n", 1)
                else:
                    text = text.replace("#EXTM3U\n", "#EXTM3U\n#EXT-X-START:TIME-OFFSET=0\n", 1)
                return self.reply(text.encode(), "application/vnd.apple.mpegurl")
            kind = "video/mp2t" if name.endswith(".ts") else "video/mp4"
            return self.send_file(session.folder / name, kind)
        return self.reply(app.get(path, query))

    def do_POST(self):
        self.guard(self.handle_post)

    def handle_post(self):
        path = urllib.parse.urlsplit(self.path).path
        length = int(self.headers.get("Content-Length") or 0)
        if not 0 <= length <= 200_000:
            self.close_connection = True
            raise ApiError("Request too large", 413)
        raw = self.rfile.read(length)
        # A custom header can't be sent cross-site without permission, which blocks forged requests.
        if self.headers.get("X-OpenWave") != "1":
            raise ApiError("Missing request header", 403)
        body = json.loads(raw or b"{}")
        if not isinstance(body, dict):
            raise ApiError("Bad request")
        app = self.app
        if path in ("/api/setup", "/api/login"):
            ip = self.client_ip()
            app.throttle(ip)
            password = str(body.get("password", ""))[:200]
            if path == "/api/setup":
                with app.auth_lock:
                    pass
                if app.store.setting("password"):
                    raise ApiError("Setup is already done", 409)
                if not hmac.compare_digest(str(body.get("code", "")).strip().encode(), app.setup_code.encode()):
                    app.failed(ip)
                    raise ApiError("That setup code is not right", 403)
                app.set_password(password)
            elif not app.check_password(password):
                app.failed(ip)
                raise ApiError("Wrong password", 403)
            return self.reply({}, headers=[("Set-Cookie", self.cookie(app.new_session(), SESSION_DAYS * 86400))])
        if not app.authed(self.token()):
            raise ApiError("Sign in first", 401)
        if path == "/api/logout":
            app.store.run("DELETE FROM sessions WHERE token_hash=?", token_hash(self.token()))
            app.hub.stop()
            return self.reply({}, headers=[("Set-Cookie", self.cookie("", 0))])
        return self.reply(app.post(path, body))

    def cookie(self, value, age):
        secure = "; Secure" if self.secure_cookie else ""
        return f"ow={value}; Path=/; Max-Age={age}; HttpOnly; SameSite=Strict{secure}"


def serve():
    data = os.environ.get("DATA_DIR", "/data")
    app = App(data)
    Handler.app = app
    Handler.secure_cookie = os.environ.get("INSECURE_COOKIE") != "1"
    Handler.trust_proxy = os.environ.get("TRUST_PROXY") == "1"
    if app.setup_code:
        print(f"First-time setup code: {app.setup_code}", flush=True)
    threading.Thread(target=app.keep_fresh, daemon=True).start()
    server = ThreadingHTTPServer((os.environ.get("BIND", "0.0.0.0"), int(os.environ.get("PORT", "8080"))), Handler)
    server.daemon_threads = True
    server.serve_forever()


if __name__ == "__main__":
    serve()
