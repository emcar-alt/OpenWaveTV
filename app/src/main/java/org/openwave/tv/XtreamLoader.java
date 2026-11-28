package org.openwave.tv;

import android.content.ContentResolver;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class XtreamLoader {
    private XtreamLoader() { }

    public static List<Channel> load(Playlist p, ContentResolver resolver) throws Exception {
        if (p.username.isEmpty() || p.password.isEmpty()) throw new Exception("Xtream username and password are required");
        String base = trim(p.source);
        Map<String, String> liveCats = categories(base, p, resolver, "get_live_categories");
        Map<String, String> vodCats = categories(base, p, resolver, "get_vod_categories");
        Map<String, String> seriesCats = categories(base, p, resolver, "get_series_categories");
        List<Channel> result = new ArrayList<>();
        addStreams(result, request(base, p, resolver, "get_live_streams"), p, base, liveCats, "live");
        addStreams(result, request(base, p, resolver, "get_vod_streams"), p, base, vodCats, "movie");
        try { addStreams(result, request(base, p, resolver, "get_series"), p, base, seriesCats, "series"); }
        catch (Exception ignored) { /* Some providers do not expose a series catalog. */ }
        if (result.isEmpty()) throw new Exception("Xtream returned no live or movie streams");
        return result;
    }

    /** Live channels only. Event channels are renamed by providers as matches start, so this is cheap to refresh. */
    public static List<Channel> loadLive(Playlist p, ContentResolver resolver) throws Exception {
        if (p.username.isEmpty() || p.password.isEmpty()) throw new Exception("Xtream username and password are required");
        String base = trim(p.source);
        Map<String, String> liveCats = categories(base, p, resolver, "get_live_categories");
        List<Channel> result = new ArrayList<>();
        addStreams(result, request(base, p, resolver, "get_live_streams"), p, base, liveCats, "live");
        return result;
    }

    private static Map<String, String> categories(String base, Playlist p, ContentResolver resolver, String action) {
        Map<String, String> map = new HashMap<>();
        try {
            JSONArray array = new JSONArray(request(base, p, resolver, action));
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.optJSONObject(i);
                if (o != null) map.put(o.optString("category_id"), o.optString("category_name", "Other"));
            }
        } catch (Exception ignored) { }
        return map;
    }

    private static void addStreams(List<Channel> out, String json, Playlist p, String base, Map<String, String> categories, String kind) throws Exception {
        JSONArray array = new JSONArray(json);
        for (int i = 0; i < array.length(); i++) {
            JSONObject o = array.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString(kind.equals("series") ? "series_id" : "stream_id");
            if (id.isEmpty()) continue;
            Channel c = new Channel();
            c.id = kind + ":" + id;
            c.name = o.optString("name", "Untitled");
            c.kind = kind;
            c.group = (kind.equals("movie") ? "Movies · " : kind.equals("series") ? "Series · " : "") + categories.getOrDefault(o.optString("category_id"), "Other");
            c.logo = o.optString(kind.equals("series") ? "cover" : "stream_icon");
            c.epgId = o.optString("epg_channel_id");
            c.playlistId = p.id;
            String extension = kind.equals("movie") ? o.optString("container_extension", "mp4") : "ts";
            if (kind.equals("movie")) c.catchupTemplate = extension;
            c.url = kind.equals("series") ? "" : base + "/" + (kind.equals("movie") ? "movie" : "live") + "/" + path(p.username) + "/" + path(p.password) + "/" + id + "." + extension;
            if (o.optInt("tv_archive") == 1) c.catchupDays = o.optInt("tv_archive_duration", 0);
            out.add(c);
        }
    }

    public static String request(String base, Playlist p, ContentResolver resolver, String action) throws Exception {
        return request(base, p, resolver, action, "");
    }

    public static String request(String base, Playlist p, ContentResolver resolver, String action, String extra) throws Exception {
        String url = trim(base) + "/player_api.php?username=" + query(p.username) + "&password=" + query(p.password) + "&action=" + query(action) + extra;
        try (InputStream in = Network.open(url, resolver)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            int n;
            while ((n = in.read(buffer)) != -1) {
                bytes.write(buffer, 0, n);
                if (bytes.size() > 100 * 1024 * 1024) throw new Exception("Xtream response too large");
            }
            return bytes.toString("UTF-8");
        }
    }

    public static List<Channel> episodes(Playlist p, Channel series, ContentResolver resolver) throws Exception {
        String id = series.id.substring(series.id.indexOf(':') + 1);
        JSONObject data = new JSONObject(request(p.source, p, resolver, "get_series_info", "&series_id=" + query(id)));
        JSONObject seasons = data.optJSONObject("episodes");
        List<Channel> result = new ArrayList<>();
        if (seasons == null) return result;
        java.util.Iterator<String> keys = seasons.keys();
        while (keys.hasNext()) {
            String season = keys.next();
            JSONArray episodes = seasons.optJSONArray(season);
            if (episodes == null) continue;
            for (int i = 0; i < episodes.length(); i++) {
                JSONObject o = episodes.optJSONObject(i);
                if (o == null) continue;
                String episodeId = o.optString("id");
                if (episodeId.isEmpty()) continue;
                Channel c = new Channel();
                c.id = "episode:" + episodeId;
                c.name = "S" + season + " E" + o.optString("episode_num", String.valueOf(i + 1)) + " · " + o.optString("title", series.name);
                c.group = series.name; c.kind = "episode"; c.playlistId = p.id; c.logo = series.logo;
                String ext = o.optString("container_extension", "mp4");
                c.url = trim(p.source) + "/series/" + path(p.username) + "/" + path(p.password) + "/" + episodeId + "." + ext;
                result.add(c);
            }
        }
        return result;
    }

    static String streamUrl(Playlist p, Channel c) {
        if (c.kind.equals("series")) return "";
        String id = c.id.substring(c.id.indexOf(':') + 1);
        String extension = c.kind.equals("movie") ? (c.catchupTemplate.isEmpty() ? "mp4" : c.catchupTemplate) : "ts";
        return trim(p.source) + "/" + (c.kind.equals("movie") ? "movie" : "live") + "/" +
                path(p.username) + "/" + path(p.password) + "/" + id + "." + extension;
    }

    private static String trim(String value) {
        String s = value.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }
    private static String query(String s) throws Exception { return URLEncoder.encode(s, "UTF-8"); }
    private static String path(String s) { return s.replace("/", "%2F").replace("?", "%3F").replace("#", "%23"); }
}
