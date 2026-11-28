package org.openwave.tv;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** OpenSubtitles.com REST client using the user's own API key and account. */
public final class OpenSubtitles {
    public static final class Result {
        public int fileId;
        public String release = "", language = "";
        public int downloads;
        public boolean hearingImpaired;
    }

    private static final String BASE = "https://api.opensubtitles.com/api/v1";
    private final Integrations settings;
    private String token = "";
    private String host = "api.opensubtitles.com";
    public int remaining = -1;

    public OpenSubtitles(Integrations settings) { this.settings = settings; }

    public void login() throws Exception {
        JSONObject body = new JSONObject().put("username", settings.username()).put("password", settings.password());
        JSONObject r = request("POST", BASE + "/login", body.toString(), false);
        token = r.optString("token");
        String h = r.optString("base_url");
        if (!h.isEmpty()) host = h;
        if (token.isEmpty()) throw new Exception("Sign-in failed. Check your username (not email) and password.");
    }

    public List<Result> search(TitleInfo t, String imdbId) throws Exception {
        StringBuilder q = new StringBuilder("/subtitles?order_by=download_count&languages=" + URLEncoder.encode(settings.subtitleLanguage(), "UTF-8"));
        if (!imdbId.isEmpty()) q.append("&imdb_id=").append(imdbId.replaceAll("\\D", ""));
        else q.append("&query=").append(URLEncoder.encode(t.title, "UTF-8")).append(t.year > 0 ? "&year=" + t.year : "");
        if (t.isEpisode) q.append("&type=episode&season_number=").append(t.season).append("&episode_number=").append(t.episode);
        else q.append("&type=movie");
        JSONObject r = request("GET", BASE + q, null, false);
        List<Result> out = new ArrayList<>();
        JSONArray data = r.optJSONArray("data");
        if (data != null) for (int i = 0; i < data.length() && out.size() < 15; i++) {
            JSONObject a = data.optJSONObject(i) == null ? null : data.optJSONObject(i).optJSONObject("attributes");
            if (a == null) continue;
            JSONArray files = a.optJSONArray("files");
            if (files == null || files.length() == 0) continue;
            Result x = new Result();
            x.fileId = files.optJSONObject(0).optInt("file_id");
            x.release = a.optString("release", files.optJSONObject(0).optString("file_name"));
            x.language = a.optString("language");
            x.downloads = a.optInt("download_count");
            x.hearingImpaired = a.optBoolean("hearing_impaired");
            if (x.fileId != 0) out.add(x);
        }
        return out;
    }

    /** Downloads the chosen subtitle as SubRip into app storage and returns the file. */
    public File download(Context context, Result r, String name) throws Exception {
        if (token.isEmpty()) login();
        JSONObject body = new JSONObject().put("file_id", r.fileId).put("sub_format", "srt");
        JSONObject res = request("POST", BASE + "/download", body.toString(), true);
        remaining = res.optInt("remaining", -1);
        String link = res.optString("link");
        if (link.isEmpty()) throw new Exception(res.optString("message", "No download link (daily limit reached?)"));
        File dir = new File(context.getFilesDir(), "subs");
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("Cannot create subtitle folder");
        File file = new File(dir, name + ".srt");
        HttpURLConnection c = (HttpURLConnection) new URL(link).openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "OpenWaveTV v0.1");
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(file)) {
            byte[] b = new byte[8192]; int n; long total = 0;
            while ((n = in.read(b)) != -1) { out.write(b, 0, n); if ((total += n) > 5_000_000) throw new Exception("Subtitle file too large"); }
        } finally { c.disconnect(); }
        return file;
    }

    private JSONObject request(String method, String url, String body, boolean auth) throws Exception {
        if (auth && token.isEmpty()) login();
        if (!url.contains(host) && auth) url = url.replace("api.opensubtitles.com", host);
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(15000); c.setReadTimeout(30000);
        c.setRequestProperty("Api-Key", settings.apiKey());
        c.setRequestProperty("User-Agent", "OpenWaveTV v0.1");
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("Content-Type", "application/json");
        if (!token.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + token);
        if (body != null) { c.setDoOutput(true); try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes("UTF-8")); } }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (in != null) { byte[] b = new byte[8192]; int n; while ((n = in.read(b)) != -1) { out.write(b, 0, n); if (out.size() > 4_000_000) break; } }
        c.disconnect();
        String text = out.toString("UTF-8");
        JSONObject json = text.isEmpty() ? new JSONObject() : new JSONObject(text);
        if (code == 401 || code == 403) throw new Exception("OpenSubtitles rejected the API key or login (HTTP " + code + ")");
        if (code == 406) throw new Exception("Daily download limit reached");
        if (code >= 400) throw new Exception(json.optString("message", "OpenSubtitles error HTTP " + code));
        return json;
    }
}
