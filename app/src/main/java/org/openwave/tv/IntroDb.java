package org.openwave.tv;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import org.json.JSONObject;

/** Community intro/credits timestamps from IntroDB (api.introdb.app). Reads are anonymous. */
public final class IntroDb {
    public static final class Segments {
        public long introStartMs = -1, introEndMs = -1, creditsStartMs = -1, recapStartMs = -1, recapEndMs = -1;
        public boolean hasIntro() { return introStartMs >= 0 && introEndMs > introStartMs; }
        public boolean hasRecap() { return recapStartMs >= 0 && recapEndMs > recapStartMs; }
        public boolean hasCredits() { return creditsStartMs > 0; }
    }
    private IntroDb() { }

    /** Blocking; call off the main thread. Returns null when nothing is known. */
    public static Segments lookup(Context context, Channel c) {
        try {
            TitleInfo t = TitleInfo.of(c);
            String imdb = Cinemeta.imdbId(context, t);
            if (imdb.isEmpty()) return null;
            String url = "https://api.introdb.app/segments?imdb_id=" + imdb + (t.isEpisode
                    ? "&season=" + t.season + "&episode=" + t.episode : "&is_movie=true");
            try (InputStream in = Network.open(url, context.getContentResolver())) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] b = new byte[4096]; int n;
                while ((n = in.read(b)) != -1) { out.write(b, 0, n); if (out.size() > 500_000) break; }
                JSONObject o = new JSONObject(out.toString("UTF-8"));
                Segments s = new Segments();
                JSONObject intro = o.optJSONObject("intro");
                if (intro != null) { s.introStartMs = intro.optLong("start_ms", -1); s.introEndMs = intro.optLong("end_ms", -1); }
                JSONObject recap = o.optJSONObject("recap");
                if (recap != null) { s.recapStartMs = recap.optLong("start_ms", -1); s.recapEndMs = recap.optLong("end_ms", -1); }
                JSONObject outro = o.optJSONObject("outro");
                if (outro == null) outro = o.optJSONObject("post_credits");
                if (outro != null) s.creditsStartMs = outro.optLong("start_ms", -1);
                return s.hasIntro() || s.hasRecap() || s.hasCredits() ? s : null;
            }
        } catch (Exception e) { return null; }
    }
}
