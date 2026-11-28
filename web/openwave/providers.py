"""Playlist loading: Xtream accounts, M3U lists and XMLTV guides."""
import gzip
import hashlib
import io
import re
import time
import urllib.parse
import xml.etree.ElementTree as ET
from datetime import datetime, timezone

from . import net

ATTR = re.compile(r'([A-Za-z0-9_-]+)="([^"]*)"')
SAFE_EXT = re.compile(r"^[A-Za-z0-9]{1,5}$")
SAFE_ID = re.compile(r"^[A-Za-z0-9_-]{1,40}$")


def xtream_api(playlist, action, **extra):
    query = urllib.parse.urlencode({
        "username": playlist["username"], "password": playlist["password"], "action": action, **extra})
    url = playlist["source"].rstrip("/") + "/player_api.php?" + query
    return net.read_json(url, limit=150_000_000, timeout=90)


def stream_url(playlist, item):
    """The upstream address. Built when needed and never sent to the browser."""
    if item["url"]:
        return item["url"]
    folder = {"movie": "movie", "episode": "series", "live": "live"}.get(item["kind"])
    if not folder:
        raise net.FetchError("This title has no stream of its own")
    def part(value):
        return value.replace("/", "%2F").replace("?", "%3F").replace("#", "%23").replace(" ", "%20")
    return (f'{playlist["source"].rstrip("/")}/{folder}/{part(playlist["username"])}/'
            f'{part(playlist["password"])}/{item["ident"]}.{item["ext"] or "ts"}')


def _categories(playlist, action):
    try:
        return {str(r.get("category_id")): str(r.get("category_name") or "Other")
                for r in xtream_api(playlist, action) if isinstance(r, dict)}
    except (net.FetchError, TypeError):
        return {}


def load_xtream(playlist):
    result = []
    for kind, cat_action, action in (
            ("live", "get_live_categories", "get_live_streams"),
            ("movie", "get_vod_categories", "get_vod_streams"),
            ("series", "get_series_categories", "get_series")):
        names = _categories(playlist, cat_action)
        try:
            rows = xtream_api(playlist, action)
            if not isinstance(rows, list):
                raise net.FetchError("The provider did not accept this login")
        except net.FetchError:
            if kind == "series":
                continue  # some providers have no series catalogue
            raise
        for row in rows:
            if not isinstance(row, dict):
                continue
            ident = str(row.get("series_id" if kind == "series" else "stream_id") or "")
            if not SAFE_ID.match(ident):
                continue
            ext = str(row.get("container_extension") or "mp4") if kind == "movie" else "ts"
            result.append({
                "ident": f"{kind}:{ident}", "raw": ident, "kind": kind,
                "name": str(row.get("name") or "Untitled"),
                "grp": names.get(str(row.get("category_id")), "Other"),
                "logo": str(row.get("cover" if kind == "series" else "stream_icon") or ""),
                "epg_id": str(row.get("epg_channel_id") or ""),
                "ext": ext if SAFE_EXT.match(ext) else "mp4", "url": ""})
    if not result:
        raise net.FetchError("The provider returned no channels or films")
    return result


def parse_m3u(text):
    result, pending, group = [], None, "Other"
    for line in text.splitlines():
        line = line.strip()
        if line.startswith("#EXTINF:"):
            comma = line.rfind(",")
            attrs = dict(ATTR.findall(line[:comma] if comma >= 0 else line))
            pending = {"name": line[comma + 1:].strip() if comma >= 0 else "Channel",
                       "grp": attrs.get("group-title") or group,
                       "logo": attrs.get("tvg-logo", ""), "epg_id": attrs.get("tvg-id", "")}
        elif line.startswith("#EXTGRP:"):
            group = line[8:].strip()
            if pending:
                pending["grp"] = group
        elif line and not line.startswith("#"):
            if urllib.parse.urlsplit(line).scheme not in ("http", "https"):
                pending = None
                continue
            item = pending or {"name": f"Channel {len(result) + 1}", "grp": group, "logo": "", "epg_id": ""}
            digest = hashlib.sha1(line.encode()).hexdigest()[:12]
            path = urllib.parse.urlsplit(line).path.lower()
            ext = path.rsplit(".", 1)[-1] if "." in path.rsplit("/", 1)[-1] else "ts"
            kind = "movie" if ext in ("mp4", "mkv", "avi", "mov", "m4v") else "live"
            item.update(ident=f"m3u:{digest}", raw=digest, kind=kind, url=line,
                        ext=ext if SAFE_EXT.match(ext) else "ts")
            result.append(item)
            pending = None
    if not result:
        raise net.FetchError("No playable entries were found in that M3U list")
    return result


def sync(store, pid):
    playlist = store.one("SELECT * FROM playlists WHERE id=?", pid)
    if playlist["type"] == "xtream":
        items = load_xtream(playlist)
    else:
        items = parse_m3u(net.read(playlist["source"], 150_000_000, 90).decode("utf-8", "replace"))

    def write(db):
        db.execute("DELETE FROM items WHERE pid=? AND kind!='episode'", (pid,))
        db.executemany(
            "INSERT OR REPLACE INTO items(key,pid,ident,kind,name,grp,logo,epg_id,ext,url,ord)"
            " VALUES(?,?,?,?,?,?,?,?,?,?,?)",
            ((f'{pid}:{i["ident"]}', pid, i["raw"], i["kind"], i["name"], i["grp"], i["logo"],
              i["epg_id"], i["ext"], i["url"], n) for n, i in enumerate(items)))
        db.execute("UPDATE playlists SET synced=?, status='' WHERE id=?", (int(time.time()), pid))
    store.transaction(write)
    return len(items)


def _int(value, default=0):
    try:
        return int(str(value).strip())
    except ValueError:
        return default


def fetch_series(store, series, force=False):
    """Loads a series' episodes on demand and keeps them for six hours."""
    seen = store.one("SELECT * FROM series_fetch WHERE key=?", series["key"])
    if seen and not force and time.time() - seen["fetched"] < 6 * 3600:
        return seen["plot"]
    playlist = store.one("SELECT * FROM playlists WHERE id=?", series["pid"])
    try:
        data = xtream_api(playlist, "get_series_info", series_id=series["ident"])
    except net.FetchError:
        if seen:
            return seen["plot"]  # keep showing the cached list
        raise
    if not isinstance(data, dict):
        raise net.FetchError("The provider sent no episode list")
    seasons = data.get("episodes") or {}
    if isinstance(seasons, list):
        seasons = {str(i): s for i, s in enumerate(seasons)}
    info = data.get("info") if isinstance(data.get("info"), dict) else {}
    rows = []
    for season, episodes in seasons.items():
        for n, ep in enumerate(episodes or []):
            ident = str(ep.get("id") or "")
            if not SAFE_ID.match(ident):
                continue
            number = _int(ep.get("episode_num"), n + 1)
            ext = str(ep.get("container_extension") or "mp4")
            name = f'S{_int(season)} E{number} · {ep.get("title") or series["name"]}'
            rows.append((f'{series["pid"]}:episode:{ident}', series["pid"], ident, "episode", name,
                         series["name"], series["logo"], "", ext if SAFE_EXT.match(ext) else "mp4", "",
                         series["key"], _int(season), number, len(rows)))
    plot = str(info.get("plot") or "")

    def write(db):
        db.execute("DELETE FROM items WHERE parent=?", (series["key"],))
        db.executemany("INSERT OR REPLACE INTO items(key,pid,ident,kind,name,grp,logo,epg_id,ext,url,"
                       "parent,season,episode,ord) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)", rows)
        db.execute("INSERT OR REPLACE INTO series_fetch VALUES(?,?,?)",
                   (series["key"], int(time.time()), plot))
    store.transaction(write)
    return plot


def parse_time(value):
    value = (value or "").strip()
    for fmt in ("%Y%m%d%H%M%S %z", "%Y%m%d%H%M %z", "%Y%m%d%H%M%S", "%Y%m%d%H%M"):
        try:
            when = datetime.strptime(value, fmt)
            if when.tzinfo is None:
                when = when.replace(tzinfo=timezone.utc)
            return int(when.timestamp())
        except ValueError:
            continue
    return 0


def refresh_epg(store, pid):
    playlist = store.one("SELECT * FROM playlists WHERE id=?", pid)
    url = playlist["epg_url"]
    if not url and playlist["type"] == "xtream":
        url = playlist["source"].rstrip("/") + "/xmltv.php?" + urllib.parse.urlencode(
            {"username": playlist["username"], "password": playlist["password"]})
    if not url:
        raise net.FetchError("Add a guide address for this playlist first")
    data = net.read(url, 250_000_000, 120)
    stream = io.BytesIO(data)
    if data[:2] == b"\x1f\x8b":
        stream = gzip.GzipFile(fileobj=stream)
    wanted = {r["epg_id"] for r in store.all(
        "SELECT DISTINCT epg_id FROM items WHERE pid=? AND kind='live' AND epg_id!=''", pid)}
    low, high = time.time() - 86400, time.time() + 3 * 86400
    rows = []
    try:
        context = ET.iterparse(stream, events=("start", "end"))
        _, root = next(context)
        for event, node in context:
            if event != "end" or node.tag != "programme":
                continue
            channel = node.get("channel")
            if channel in wanted:
                start, stop = parse_time(node.get("start")), parse_time(node.get("stop"))
                if stop >= low and start <= high:
                    rows.append((pid, channel, start, stop, (node.findtext("title") or "")[:300],
                                 (node.findtext("desc") or "")[:600]))
            root.clear()
    except (ET.ParseError, OSError, StopIteration):
        raise net.FetchError("The guide file could not be read") from None

    def write(db):
        db.execute("DELETE FROM epg WHERE pid=?", (pid,))
        db.executemany("INSERT INTO epg VALUES(?,?,?,?,?,?)", rows)
    store.transaction(write)
    return len(rows)
