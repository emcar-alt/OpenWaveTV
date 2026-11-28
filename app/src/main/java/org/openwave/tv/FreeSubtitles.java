package org.openwave.tv;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Subtitles without an account: the public OpenSubtitles mirror that Stremio and a4kSubtitles use
 * ("quick" source). One GET per search by IMDb id, plain UTF-8 SubRip files, no key or login.
 */
public final class FreeSubtitles {
    public static final class Result {
        public String url = "", release = "", language = "";
    }

    private static final String HOST = "opensubtitles-v3.strem.io";
    private static final String DOWNLOAD_SUFFIX = ".strem.io";
    // The service mixes ISO 639-2 "bibliographic" and "terminologic" codes.
    private static final Map<String, String> ALT = new HashMap<>();
    static {
        String[] pairs = {"sq", "alb", "hy", "arm", "eu", "baq", "my", "bur", "zh", "chi", "cs", "cze", "nl", "dut",
                "fr", "fre", "ka", "geo", "de", "ger", "el", "gre", "is", "ice", "mk", "mac", "ms", "may", "fa", "per",
                "ro", "rum", "sk", "slo", "bo", "tib", "cy", "wel"};
        for (int i = 0; i < pairs.length; i += 2) ALT.put(pairs[i], pairs[i + 1]);
    }

    public static List<Result> search(TitleInfo t, String imdbId, String language) throws Exception {
        List<Result> out = new ArrayList<>();
        if (imdbId == null || !imdbId.startsWith("tt")) return out;
        String path = t.isEpisode ? "series/" + imdbId + ":" + t.season + ":" + t.episode : "movie/" + imdbId;
        JSONObject r = new JSONObject(get("https://" + HOST + "/subtitles/" + path + ".json", 2_000_000));
        JSONArray subs = r.optJSONArray("subtitles");
        if (subs == null) return out;
        String t2 = new Locale(language).getISO3Language();
        String b2 = ALT.getOrDefault(language, t2);
        for (int i = 0; i < subs.length() && out.size() < 15; i++) {
            JSONObject s = subs.optJSONObject(i);
            if (s == null) continue;
            String lang = s.optString("lang");
            boolean match = lang.equals(t2) || lang.equals(b2) || (language.equals("pt") && lang.equals("pob"));
            String url = s.optString("url");
            if (!match || !url.startsWith("https://") || !new URL(url).getHost().endsWith(DOWNLOAD_SUFFIX)) continue;
            Result x = new Result();
            x.url = url; x.language = language;
            x.release = s.optString("subtitleFileName", s.optString("movieReleaseName", "Subtitle " + s.optString("id")));
            out.add(x);
        }
        return out;
    }

    public static File download(Context context, Result r, String name) throws Exception {
        File dir = new File(context.getFilesDir(), "subs");
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("Cannot create subtitle folder");
        File file = new File(dir, name + ".srt");
        HttpURLConnection c = (HttpURLConnection) new URL(r.url).openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "OpenWaveTV");
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(file)) {
            byte[] b = new byte[8192]; int n; long total = 0;
            while ((n = in.read(b)) != -1) { out.write(b, 0, n); if ((total += n) > 5_000_000) throw new Exception("Subtitle file too large"); }
        } finally { c.disconnect(); }
        return file;
    }

    private static String get(String url, int limit) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "OpenWaveTV");
        c.setRequestProperty("Accept", "application/json");
        try {
            int code = c.getResponseCode();
            if (code >= 400) throw new Exception("Subtitle service error HTTP " + code);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] b = new byte[8192]; int n;
                while ((n = in.read(b)) != -1) { out.write(b, 0, n); if (out.size() > limit) break; }
            }
            return out.toString("UTF-8");
        } finally { c.disconnect(); }
    }
}
