package org.openwave.tv;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URLEncoder;
import org.json.JSONArray;
import org.json.JSONObject;

/** Free, keyless title lookup (Stremio Cinemeta) used to find an IMDb id for a title. Only the title is sent. */
public final class Cinemeta {
    private Cinemeta() { }

    /** Blocking. Returns an IMDb id like "tt0903747", or "" if none found. */
    public static String imdbId(Context context, TitleInfo t) {
        if (t.title.isEmpty()) return "";
        SharedPreferences cache = context.getApplicationContext().getSharedPreferences("imdb-cache", Context.MODE_PRIVATE);
        String cached = cache.getString(t.key(), null);
        if (cached != null) return cached;
        String found = "";
        try {
            String type = t.isEpisode ? "series" : "movie";
            String url = "https://v3-cinemeta.strem.io/catalog/" + type + "/top/search=" + URLEncoder.encode(t.title, "UTF-8").replace("+", "%20") + ".json";
            ContentResolver r = context.getContentResolver();
            try (InputStream in = Network.open(url, r)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] b = new byte[8192]; int n;
                while ((n = in.read(b)) != -1) { out.write(b, 0, n); if (out.size() > 2_000_000) break; }
                JSONArray metas = new JSONObject(out.toString("UTF-8")).optJSONArray("metas");
                if (metas != null) for (int i = 0; i < metas.length(); i++) {
                    JSONObject o = metas.optJSONObject(i);
                    if (o == null || !o.optString("id").startsWith("tt")) continue;
                    if (t.year == 0 || String.valueOf(o.optString("releaseInfo", o.optString("year"))).startsWith(String.valueOf(t.year))) {
                        found = o.optString("id"); break;
                    }
                }
            }
        } catch (Exception ignored) { return ""; }
        cache.edit().putString(t.key(), found).apply();
        return found;
    }
}
