package org.openwave.tv;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** SQLite catalog with encrypted playlist credentials and favorites. */
public final class Library {
    private final Context context;
    private final Database database;
    public final List<Playlist> playlists = new ArrayList<>();
    public final Map<String, List<Channel>> channels = new HashMap<>();
    public final Set<String> favorites = new HashSet<>();
    private final LinkedHashMap<String, Channel> recent = new LinkedHashMap<>();
    private final Map<String, Long> positions = new HashMap<>();

    public Library(Context context) {
        this(context, true);
    }
    public Library(Context context, boolean loadChannels) {
        this.context = context.getApplicationContext();
        database = new Database(this.context);
        load(loadChannels);
    }
    /** Live channels of every playlist, read straight from the database. Blocking; call off the main thread. */
    public List<Channel> readLive() {
        List<Channel> all = new ArrayList<>();
        for (Playlist p : playlists) all.addAll(database.read(p, "live"));
        return all;
    }
    /** Replaces only the live channels of a playlist, keeping movies and series. */
    public void replaceLive(Playlist p, List<Channel> live) {
        for (Channel c : live) c.playlistId = p.id;
        database.replaceKind(p.id, "live", live, p.type.equals("xtream"));
        List<Channel> merged = new ArrayList<>(live);
        List<Channel> old = channels.get(p.id);
        if (old != null) for (Channel c : old) if (!c.kind.equals("live")) merged.add(c);
        channels.put(p.id, merged);
    }
    public List<Channel> allChannels() {
        List<Channel> all = new ArrayList<>();
        for (Playlist p : playlists) {
            List<Channel> list = channels.get(p.id);
            if (list != null) all.addAll(list);
        }
        return all;
    }
    public void add(Playlist p, List<Channel> list) {
        for (Channel c : list) c.playlistId = p.id;
        database.replace(p.id, list, p.type.equals("xtream"));
        boolean found = false;
        for (int i = 0; i < playlists.size(); i++) if (playlists.get(i).id.equals(p.id)) {
            playlists.set(i, p); found = true; break;
        }
        if (!found) playlists.add(p);
        channels.put(p.id, list);
        p.updatedAt = System.currentTimeMillis();
        save();
    }
    public void remove(Playlist p) {
        database.delete(p.id);
        playlists.removeIf(item -> item.id.equals(p.id));
        channels.remove(p.id);
        favorites.removeIf(key -> key.startsWith(p.id + ":"));
        recent.keySet().removeIf(key -> key.startsWith(p.id + ":"));
        positions.keySet().removeIf(key -> key.startsWith(p.id + ":"));
        save();
    }
    public void toggleFavorite(Channel c) {
        if (!favorites.remove(c.key())) favorites.add(c.key());
        save();
    }
    public List<Channel> recentChannels() { return new ArrayList<>(recent.values()); }
    public long resumePosition(Channel c) { return positions.getOrDefault(c.key(), 0L); }
    public void recordRecent(Channel c) {
        recent.remove(c.key());
        LinkedHashMap<String, Channel> updated = new LinkedHashMap<>();
        updated.put(c.key(), c);
        updated.putAll(recent);
        recent.clear(); recent.putAll(updated);
        while (recent.size() > 20) {
            String oldest = null;
            for (String key : recent.keySet()) oldest = key;
            if (oldest != null) { recent.remove(oldest); positions.remove(oldest); }
        }
        save();
    }
    public void updateProgress(Channel c, long positionMs) {
        if (!c.kind.equals("live")) {
            if (positionMs > 0) positions.put(c.key(), positionMs);
            else positions.remove(c.key());
        }
        recordRecent(c);
    }
    public void save() {
        try {
            JSONObject record = new JSONObject();
            JSONArray ps = new JSONArray(), fs = new JSONArray(), rs = new JSONArray();
            for (Playlist p : playlists) ps.put(p.toJson());
            for (String key : favorites) fs.put(key);
            for (Channel c : recent.values()) rs.put(c.toJson());
            JSONObject progress = new JSONObject();
            for (Map.Entry<String, Long> e : positions.entrySet()) progress.put(e.getKey(), e.getValue());
            record.put("playlists", ps); record.put("favorites", fs);
            record.put("recent", rs); record.put("positions", progress);
            new SecureStore(context).write(record.toString());
        } catch (Exception e) { throw new RuntimeException("Could not save library", e); }
    }
    private void load(boolean loadChannels) {
        try {
            String json = new SecureStore(context).read();
            if (json == null) { migrateLegacy(); return; }
            JSONObject record = new JSONObject(json);
            JSONArray ps = record.optJSONArray("playlists"), fs = record.optJSONArray("favorites");
            if (ps != null) for (int i = 0; i < ps.length(); i++) playlists.add(Playlist.fromJson(ps.getJSONObject(i)));
            if (fs != null) for (int i = 0; i < fs.length(); i++) favorites.add(fs.getString(i));
            JSONArray rs = record.optJSONArray("recent");
            if (rs != null) for (int i = 0; i < rs.length(); i++) {
                Channel c = Channel.fromJson(rs.getJSONObject(i)); recent.put(c.key(), c);
            }
            JSONObject progress = record.optJSONObject("positions");
            if (progress != null) for (java.util.Iterator<String> it = progress.keys(); it.hasNext(); ) {
                String key = it.next(); positions.put(key, progress.optLong(key));
            }
            if (loadChannels) for (Playlist p : playlists) channels.put(p.id, database.read(p));
        } catch (Exception e) { android.util.Log.e("OpenWave", "Catalog load failed", e); }
    }
    private void migrateLegacy() throws Exception {
        File old = new File(context.getFilesDir(), "library.json");
        if (!old.exists()) return;
        JSONObject record;
        try (FileInputStream in = new FileInputStream(old)) {
            byte[] bytes = new byte[(int) old.length()];
            int offset = 0, n;
            while (offset < bytes.length && (n = in.read(bytes, offset, bytes.length - offset)) > 0) offset += n;
            record = new JSONObject(new String(bytes, 0, offset, StandardCharsets.UTF_8));
        }
        JSONArray ps = record.optJSONArray("playlists"), fs = record.optJSONArray("favorites");
        if (ps != null) for (int i = 0; i < ps.length(); i++) playlists.add(Playlist.fromJson(ps.getJSONObject(i)));
        if (fs != null) for (int i = 0; i < fs.length(); i++) favorites.add(fs.getString(i));
        JSONObject cs = record.optJSONObject("channels");
        if (cs != null) for (Playlist p : playlists) {
            JSONArray array = cs.optJSONArray(p.id);
            List<Channel> list = new ArrayList<>();
            if (array != null) for (int i = 0; i < array.length(); i++) {
                Channel c = Channel.fromJson(array.getJSONObject(i));
                if (p.type.equals("xtream") && c.kind.equals("movie") && c.catchupTemplate.isEmpty()) {
                    int dot = c.url.lastIndexOf('.');
                    if (dot >= 0) c.catchupTemplate = c.url.substring(dot + 1);
                }
                list.add(c);
            }
            channels.put(p.id, list);
        }
        record = null;
        System.gc();
        for (Playlist p : playlists) database.replace(p.id, channels.get(p.id), p.type.equals("xtream"));
        save();
        old.delete();
    }
    private static final class Database extends SQLiteOpenHelper {
        Database(Context context) { super(context, "catalog.db", null, 1); }
        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE channels (playlist TEXT NOT NULL, id TEXT NOT NULL, name TEXT, grp TEXT, kind TEXT, logo TEXT, epg TEXT, url TEXT, catchup TEXT, days INTEGER, PRIMARY KEY(playlist,id))");
            db.execSQL("CREATE INDEX channels_kind_name ON channels(kind,name)");
            db.execSQL("CREATE INDEX channels_playlist_group ON channels(playlist,grp)");
        }
        @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) { }
        void replace(String playlist, List<Channel> list, boolean xtream) {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                db.delete("channels", "playlist=?", new String[]{playlist});
                if (list != null) for (Channel c : list) {
                    ContentValues v = new ContentValues(10);
                    v.put("playlist", playlist); v.put("id", c.id); v.put("name", c.name);
                    v.put("grp", c.group); v.put("kind", c.kind); v.put("logo", c.logo);
                    v.put("epg", c.epgId); v.put("url", xtream ? "" : c.url);
                    v.put("catchup", c.catchupTemplate); v.put("days", c.catchupDays);
                    db.insertOrThrow("channels", null, v);
                }
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        }
        void replaceKind(String playlist, String kind, List<Channel> list, boolean xtream) {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                db.delete("channels", "playlist=? AND kind=?", new String[]{playlist, kind});
                for (Channel c : list) {
                    ContentValues v = new ContentValues(10);
                    v.put("playlist", playlist); v.put("id", c.id); v.put("name", c.name);
                    v.put("grp", c.group); v.put("kind", c.kind); v.put("logo", c.logo);
                    v.put("epg", c.epgId); v.put("url", xtream ? "" : c.url);
                    v.put("catchup", c.catchupTemplate); v.put("days", c.catchupDays);
                    db.insertWithOnConflict("channels", null, v, SQLiteDatabase.CONFLICT_REPLACE);
                }
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        }
        void delete(String playlist) { getWritableDatabase().delete("channels", "playlist=?", new String[]{playlist}); }
        List<Channel> read(Playlist p) { return read(p, null); }
        List<Channel> read(Playlist p, String kind) {
            List<Channel> result = new ArrayList<>();
            String where = kind == null ? "playlist=?" : "playlist=? AND kind=?";
            String[] args = kind == null ? new String[]{p.id} : new String[]{p.id, kind};
            try (Cursor cursor = getReadableDatabase().query("channels", null, where, args, null, null, "rowid")) {
                while (cursor.moveToNext()) {
                    Channel c = new Channel();
                    c.playlistId = p.id; c.id = cursor.getString(1); c.name = cursor.getString(2);
                    c.group = cursor.getString(3); c.kind = cursor.getString(4); c.logo = cursor.getString(5);
                    c.epgId = cursor.getString(6); c.url = cursor.getString(7);
                    c.catchupTemplate = cursor.getString(8); c.catchupDays = cursor.getInt(9);
                    if (p.type.equals("xtream")) c.url = XtreamLoader.streamUrl(p, c);
                    result.add(c);
                }
            }
            return result;
        }
    }
}
