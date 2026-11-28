package org.openwave.tv;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Saves films and episodes to the device. One download at a time; it stops while the app streams,
 * because many providers allow only one connection. Stored entries keep placeholders instead of the
 * playlist login; the real address is rebuilt only while downloading.
 */
final class Downloads {
    static final int QUEUED = 0, ACTIVE = 1, PAUSED = 2, DONE = 3, FAILED = 4;
    private static final long RESERVE = 1024L * 1024 * 1024; // always leave 1 GB free

    static final class Item {
        Channel channel = new Channel();
        int state = QUEUED;
        long done, total;
        String error = "";
        String key() { return channel.key(); }
    }

    private static List<Item> items;
    private static volatile boolean streaming;
    private static volatile Call call;
    private static volatile String activeKey;
    private Downloads() { }

    private static SharedPreferences prefs(Context c) { return c.getApplicationContext().getSharedPreferences("downloads", Context.MODE_PRIVATE); }

    private static synchronized List<Item> load(Context c) {
        if (items != null) return items;
        items = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("items", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Item x = new Item();
                x.channel = Channel.fromJson(o.getJSONObject("channel"));
                x.state = o.optInt("state"); x.done = o.optLong("done"); x.total = o.optLong("total"); x.error = o.optString("error");
                if (x.state == ACTIVE) x.state = QUEUED; // the app was closed mid-download
                items.add(x);
            }
        } catch (Exception ignored) { }
        return items;
    }

    private static synchronized void save(Context c) {
        JSONArray a = new JSONArray();
        try {
            for (Item x : load(c)) a.put(new JSONObject().put("channel", x.channel.toJson()).put("state", x.state)
                    .put("done", x.done).put("total", x.total).put("error", x.error));
        } catch (Exception ignored) { }
        prefs(c).edit().putString("items", a.toString()).apply();
    }

    static synchronized List<Item> list(Context c) { return new ArrayList<>(load(c)); }

    static synchronized Item find(Context c, String key) {
        for (Item x : load(c)) if (x.key().equals(key)) return x;
        return null;
    }

    private static File dir(Context c) {
        File d = c.getExternalFilesDir("downloads");
        if (d == null) d = new File(c.getFilesDir(), "downloads");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    static long freeBytes(Context c) { return dir(c).getUsableSpace(); }

    private static File file(Context c, Channel ch) {
        String ext = "mp4";
        int dot = ch.url.lastIndexOf('.');
        if (dot > 0 && ch.url.length() - dot <= 5 && ch.url.substring(dot + 1).matches("[A-Za-z0-9]+")) ext = ch.url.substring(dot + 1);
        return new File(dir(c), ch.key().replaceAll("[^A-Za-z0-9]", "_") + "." + ext);
    }

    private static File part(Context c, Channel ch) { return new File(file(c, ch).getPath() + ".part"); }

    /** The finished copy of a title, or null. */
    static synchronized File saved(Context c, String key) {
        Item x = find(c, key);
        if (x == null || x.state != DONE) return null;
        File f = file(c, x.channel);
        return f.isFile() && f.length() > 0 ? f : null;
    }

    /** Adds a film or episode and returns a short message for the viewer. */
    static String add(Context context, Channel source, List<Playlist> playlists) {
        if (!source.kind.equals("movie") && !source.kind.equals("episode")) return "Only films and episodes can be downloaded";
        Playlist playlist = null;
        for (Playlist p : playlists) if (p.id.equals(source.playlistId)) playlist = p;
        Channel copy = Channel.fromJson(source.toJson());
        if (playlist != null && !playlist.username.isEmpty()) {
            copy.url = copy.url.replace("/" + segment(playlist.username) + "/" + segment(playlist.password) + "/", "/{u}/{p}/");
            if (copy.url.contains(segment(playlist.password))) return "This title's address can't be saved safely";
        }
        synchronized (Downloads.class) {
            Item old = find(context, copy.key());
            if (old != null) {
                if (old.state == DONE) return "Already downloaded";
                if (old.state == PAUSED || old.state == FAILED) { old.state = QUEUED; old.error = ""; save(context); }
                else return "Already in Downloads";
            } else {
                Item x = new Item(); x.channel = copy;
                load(context).add(x); save(context);
            }
        }
        start(context);
        return streaming ? "Added to Downloads. It starts when you stop watching." : "Download started. See the Downloads page.";
    }

    /** The entry with its real address filled back in, so history never stores the placeholder form. */
    static Channel playable(Item item, List<Playlist> playlists) {
        Channel c = Channel.fromJson(item.channel.toJson());
        for (Playlist p : playlists) if (p.id.equals(c.playlistId)) c.url = c.url.replace("/{u}/{p}/", "/" + segment(p.username) + "/" + segment(p.password) + "/");
        return c;
    }

    private static String segment(String s) { return s.replace("/", "%2F").replace("?", "%3F").replace("#", "%23"); }

    static void pause(Context c, String key) {
        synchronized (Downloads.class) {
            Item x = find(c, key);
            if (x == null || x.state == DONE) return;
            x.state = PAUSED; save(c);
        }
        cancelIf(key);
    }

    static void resume(Context c, String key) {
        synchronized (Downloads.class) {
            Item x = find(c, key);
            if (x == null || x.state == DONE) return;
            x.state = QUEUED; x.error = ""; save(c);
        }
        start(c);
    }

    static void delete(Context c, String key) {
        Item x;
        synchronized (Downloads.class) {
            x = find(c, key);
            if (x == null) return;
            load(c).remove(x); save(c);
        }
        cancelIf(key);
        file(c, x.channel).delete(); part(c, x.channel).delete();
    }

    private static void cancelIf(String key) {
        Call running = call;
        if (running != null && key.equals(activeKey)) running.cancel();
    }

    /** True while the player is pulling a stream from the provider: the download gives up its connection. */
    static void setStreaming(Context c, boolean value) {
        if (streaming == value) return;
        streaming = value;
        if (value) { Call running = call; if (running != null) running.cancel(); }
        else if (hasWork(c)) start(c);
    }

    static boolean isStreaming() { return streaming; }

    static synchronized boolean hasWork(Context c) {
        for (Item x : load(c)) if (x.state == QUEUED || x.state == ACTIVE) return true;
        return false;
    }

    static void start(Context c) {
        if (!hasWork(c)) return;
        try {
            Intent intent = new Intent(c.getApplicationContext(), DownloadService.class);
            if (Build.VERSION.SDK_INT >= 26) c.getApplicationContext().startForegroundService(intent);
            else c.getApplicationContext().startService(intent);
        } catch (Exception e) { android.util.Log.e("OpenWave", "Could not start downloads: " + e.getClass().getSimpleName()); }
    }

    // ---------------------------------------------------------------- worker (called by the service thread)

    private static synchronized Item next(Context c) {
        for (Item x : load(c)) if (x.state == QUEUED) return x;
        return null;
    }

    static void work(Context context) {
        OkHttpClient client = new OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true).followSslRedirects(true).build();
        int failures = 0;
        String failingKey = "";
        while (true) {
            Item x = next(context);
            if (x == null) return;
            if (streaming) { sleep(2000); continue; }
            if (!x.key().equals(failingKey)) { failures = 0; failingKey = x.key(); }
            long before = part(context, x.channel).length();
            try {
                fetch(context, client, x);
            } catch (Fatal e) {
                finishWith(context, x, FAILED, e.getMessage());
            } catch (Exception e) {
                // paused, deleted or interrupted for playback: keep what we have
                if (streaming) { finishWith(context, x, QUEUED, ""); continue; }
                if (x.state == PAUSED || find(context, x.key()) == null) continue;
                if (part(context, x.channel).length() > before + 1_000_000) failures = 0;
                android.util.Log.i("OpenWave", "Download interrupted: " + (e instanceof Refused ? e.getMessage() : e.getClass().getSimpleName()));
                String why = e instanceof Refused ? "Provider refused (HTTP " + ((Refused) e).code + "). Is something else using your connection?" : "Connection kept failing.";
                if (++failures >= 6) finishWith(context, x, FAILED, why + " Select to try again.");
                else { finishWith(context, x, QUEUED, "Connection lost, retrying…"); sleep(4000L * failures); }
            }
        }
    }

    private static final class Refused extends java.io.IOException { final int code; Refused(int code) { super("HTTP " + code); this.code = code; } }
    private static final class Fatal extends Exception { Fatal(String message) { super(message); } }

    private static synchronized void finishWith(Context c, Item x, int state, String error) {
        if (x.state == PAUSED) return;
        x.state = state; x.error = error; save(c);
    }

    private static void fetch(Context context, OkHttpClient client, Item x) throws Exception {
        String url = x.channel.url;
        if (url.contains("/{u}/{p}/")) {
            Playlist playlist = null;
            for (Playlist p : new Library(context, false).playlists) if (p.id.equals(x.channel.playlistId)) playlist = p;
            if (playlist == null) throw new Fatal("Its playlist was removed");
            url = url.replace("/{u}/{p}/", "/" + segment(playlist.username) + "/" + segment(playlist.password) + "/");
        }
        File partial = part(context, x.channel);
        long have = partial.length();
        Request.Builder request = new Request.Builder().url(url).header("User-Agent", "OpenWaveTV/0.1").header("Accept-Encoding", "identity");
        if (have > 0) request.header("Range", "bytes=" + have + "-");
        Call running = client.newCall(request.build());
        activeKey = x.key(); call = running;
        synchronized (Downloads.class) {
            if (x.state != QUEUED || streaming) return;
            x.state = ACTIVE; x.error = ""; save(context);
        }
        try (Response response = running.execute()) {
            int code = response.code();
            if (code == 416 && x.total > 0 && have == x.total) { complete(context, x, partial); return; }
            if (code == 416) { partial.delete(); throw new java.io.IOException("Range refused"); }
            if (code == 401 || code == 404 || code == 410) throw new Fatal("The provider refused the download (HTTP " + code + ")");
            if (!response.isSuccessful() || response.body() == null) throw new Refused(code);
            String type = String.valueOf(response.header("Content-Type", ""));
            if (type.startsWith("text/") || type.contains("json")) throw new Fatal("The provider didn't send a video file");
            boolean append = code == 206 && have > 0;
            if (!append) have = 0;
            long length = response.body().contentLength();
            x.total = length > 0 ? have + length : 0;
            x.done = have;
            long free = freeBytes(context);
            if (length > 0 && length + RESERVE > free) throw new Fatal("Not enough space: needs " + size(length) + ", " + size(free) + " free");
            save(context);
            try (InputStream in = response.body().byteStream(); OutputStream out = new FileOutputStream(partial, append)) {
                byte[] buffer = new byte[128 * 1024];
                int n; long lastSave = 0, lastSpace = 0;
                while ((n = in.read(buffer)) != -1) {
                    if (x.state != ACTIVE || streaming) throw new java.io.IOException("Stopped");
                    out.write(buffer, 0, n);
                    x.done += n;
                    long now = System.currentTimeMillis();
                    if (now - lastSpace > 5000) { lastSpace = now; if (freeBytes(context) < RESERVE / 2) throw new Fatal("Storage is almost full"); }
                    if (now - lastSave > 3000) { lastSave = now; save(context); }
                }
            }
            if (x.total > 0 && x.done < x.total) throw new java.io.IOException("Ended early");
            complete(context, x, partial);
        } finally {
            call = null; activeKey = null;
            synchronized (Downloads.class) { if (x.state == ACTIVE) x.state = QUEUED; save(context); }
        }
    }

    private static synchronized void complete(Context c, Item x, File partial) throws Fatal {
        if (find(c, x.key()) == null) { partial.delete(); return; }
        if (!partial.renameTo(file(c, x.channel))) throw new Fatal("Couldn't save the finished file");
        x.state = DONE; x.error = ""; if (x.total <= 0) x.total = x.done;
        save(c);
    }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) { } }

    static String size(long bytes) {
        if (bytes >= 1L << 30) return String.format(java.util.Locale.US, "%.1f GB", bytes / (double) (1L << 30));
        return Math.max(0, bytes >> 20) + " MB";
    }
}
