"""SQLite storage. Everything the app remembers lives under DATA_DIR."""
import os
import sqlite3
import threading
from pathlib import Path

SCHEMA = """
CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS sessions(token_hash TEXT PRIMARY KEY, expires INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS playlists(
  id TEXT PRIMARY KEY, name TEXT, type TEXT, source TEXT, username TEXT, password TEXT,
  epg_url TEXT, synced INTEGER DEFAULT 0, status TEXT DEFAULT '');
CREATE TABLE IF NOT EXISTS items(
  key TEXT PRIMARY KEY, pid TEXT, ident TEXT, kind TEXT, name TEXT, grp TEXT, logo TEXT,
  epg_id TEXT, ext TEXT, url TEXT, parent TEXT DEFAULT '', season INTEGER DEFAULT 0,
  episode INTEGER DEFAULT 0, ord INTEGER DEFAULT 0);
CREATE INDEX IF NOT EXISTS items_kind ON items(kind, grp, ord);
CREATE INDEX IF NOT EXISTS items_parent ON items(parent, season, episode);
CREATE TABLE IF NOT EXISTS series_fetch(key TEXT PRIMARY KEY, fetched INTEGER, plot TEXT);
CREATE TABLE IF NOT EXISTS favorites(key TEXT PRIMARY KEY, added INTEGER);
CREATE TABLE IF NOT EXISTS watch(
  key TEXT PRIMARY KEY, position REAL, duration REAL, watched INTEGER, updated INTEGER);
CREATE TABLE IF NOT EXISTS recent(key TEXT PRIMARY KEY, updated INTEGER);
CREATE TABLE IF NOT EXISTS downloads(
  key TEXT PRIMARY KEY, state TEXT, bytes INTEGER DEFAULT 0, total INTEGER DEFAULT 0,
  file TEXT, error TEXT DEFAULT '', created INTEGER);
CREATE TABLE IF NOT EXISTS epg(
  pid TEXT, channel TEXT, start INTEGER, stop INTEGER, title TEXT, descr TEXT);
CREATE INDEX IF NOT EXISTS epg_channel ON epg(pid, channel, start);
CREATE TABLE IF NOT EXISTS cache(key TEXT PRIMARY KEY, value TEXT, expires INTEGER);
"""


class Store:
    def __init__(self, data_dir):
        self.dir = Path(data_dir)
        self.dir.mkdir(parents=True, exist_ok=True)
        self.path = self.dir / "openwave.db"
        self.local = threading.local()
        self.write_lock = threading.RLock()
        with self.write_lock:
            self.db.executescript(SCHEMA)
        os.chmod(self.path, 0o600)  # holds the provider login

    @property
    def db(self):
        conn = getattr(self.local, "conn", None)
        if conn is None:
            conn = sqlite3.connect(self.path, timeout=30, isolation_level=None)
            conn.row_factory = sqlite3.Row
            conn.execute("PRAGMA journal_mode=WAL")
            conn.execute("PRAGMA synchronous=NORMAL")
            self.local.conn = conn
        return conn

    def all(self, sql, *args):
        return [dict(r) for r in self.db.execute(sql, args)]

    def one(self, sql, *args):
        row = self.db.execute(sql, args).fetchone()
        return dict(row) if row else None

    def run(self, sql, *args):
        with self.write_lock:
            return self.db.execute(sql, args).rowcount

    def transaction(self, work):
        with self.write_lock:
            db = self.db
            db.execute("BEGIN IMMEDIATE")
            try:
                result = work(db)
                db.execute("COMMIT")
                return result
            except BaseException:
                db.execute("ROLLBACK")
                raise

    def setting(self, key, default=""):
        row = self.one("SELECT value FROM settings WHERE key=?", key)
        return row["value"] if row else default

    def set_setting(self, key, value):
        self.run("INSERT OR REPLACE INTO settings VALUES(?,?)", key, value)
