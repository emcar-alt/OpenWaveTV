package org.openwave.tv;

import android.content.ContentResolver;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Fixtures and scores from ESPN's public scoreboard feed (unofficial, no key).
 * Only match data is fetched; no account or personal data is sent.
 */
public final class SportsData {
    public static final class League {
        public final String sport, id, name;
        League(String sport, String id, String name) { this.sport = sport; this.id = id; this.name = name; }
    }

    public static final class Event {
        public String league = "", home = "", away = "", homeShort = "", awayShort = "";
        public String homeScore = "", awayScore = "", statusText = "";
        public String state = "pre"; // pre | in | post
        public long start;
        public final List<String> broadcasters = new ArrayList<>();
        public boolean live() { return state.equals("in"); }
        public boolean finished() { return state.equals("post"); }
        public String title() { return home + " v " + away; }
    }

    public static final League[] LEAGUES = {
            new League("soccer", "eng.1", "Premier League"),
            new League("soccer", "uefa.champions", "Champions League"),
            new League("soccer", "esp.1", "La Liga"),
            new League("soccer", "ger.1", "Bundesliga"),
            new League("basketball", "nba", "NBA"),
            new League("football", "nfl", "NFL"),
            new League("hockey", "nhl", "NHL"),
            new League("baseball", "mlb", "MLB"),
    };

    private static final Map<String, List<Event>> CACHE = new HashMap<>();
    private static final Map<String, Long> CACHE_TIME = new HashMap<>();
    private SportsData() { }

    /** Blocking; call off the main thread. Results cached for 3 minutes. */
    public static synchronized List<Event> fetch(League league, ContentResolver resolver) {
        String key = league.sport + "/" + league.id;
        Long when = CACHE_TIME.get(key);
        if (when != null && System.currentTimeMillis() - when < 180000) return CACHE.get(key);
        List<Event> events = new ArrayList<>();
        try {
            String url = "https://site.api.espn.com/apis/site/v2/sports/" + league.sport + "/" + league.id + "/scoreboard";
            JSONObject root = new JSONObject(read(url, resolver));
            JSONArray array = root.optJSONArray("events");
            SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm'Z'", Locale.US);
            iso.setTimeZone(TimeZone.getTimeZone("UTC"));
            if (array != null) for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.optJSONObject(i);
                if (o == null) continue;
                JSONArray comps = o.optJSONArray("competitions");
                JSONObject comp = comps == null ? null : comps.optJSONObject(0);
                if (comp == null) continue;
                Event e = new Event();
                e.league = league.name;
                try { Date d = iso.parse(o.optString("date")); e.start = d == null ? 0 : d.getTime(); } catch (Exception ignored) { }
                JSONObject type = o.optJSONObject("status") == null ? null : o.optJSONObject("status").optJSONObject("type");
                if (type != null) { e.state = type.optString("state", "pre"); e.statusText = type.optString("shortDetail", ""); }
                JSONArray teams = comp.optJSONArray("competitors");
                if (teams != null) for (int t = 0; t < teams.length(); t++) {
                    JSONObject c = teams.optJSONObject(t);
                    if (c == null) continue;
                    JSONObject team = c.optJSONObject("team");
                    String name = team == null ? "" : team.optString("displayName");
                    String shortName = team == null ? name : team.optString("shortDisplayName", name);
                    if ("home".equals(c.optString("homeAway"))) { e.home = name; e.homeShort = shortName; e.homeScore = c.optString("score"); }
                    else { e.away = name; e.awayShort = shortName; e.awayScore = c.optString("score"); }
                }
                Set<String> names = new LinkedHashSet<>();
                JSONArray bs = comp.optJSONArray("broadcasts");
                if (bs != null) for (int b = 0; b < bs.length(); b++) {
                    JSONArray n = bs.optJSONObject(b) == null ? null : bs.optJSONObject(b).optJSONArray("names");
                    if (n != null) for (int k = 0; k < n.length(); k++) names.add(n.optString(k));
                }
                JSONArray geo = comp.optJSONArray("geoBroadcasts");
                if (geo != null) for (int b = 0; b < geo.length(); b++) {
                    JSONObject media = geo.optJSONObject(b) == null ? null : geo.optJSONObject(b).optJSONObject("media");
                    if (media != null && !media.optString("shortName").isEmpty()) names.add(media.optString("shortName"));
                }
                names.remove("");
                e.broadcasters.addAll(names);
                if (!e.home.isEmpty() && !e.away.isEmpty()) events.add(e);
            }
        } catch (Exception ignored) { }
        events.sort((a, b) -> {
            int ra = a.live() ? 0 : a.finished() ? 2 : 1, rb = b.live() ? 0 : b.finished() ? 2 : 1;
            return ra != rb ? Integer.compare(ra, rb) : Long.compare(a.start, b.start);
        });
        CACHE.put(key, events); CACHE_TIME.put(key, System.currentTimeMillis());
        return events;
    }

    private static String read(String url, ContentResolver resolver) throws Exception {
        try (InputStream in = Network.open(url, resolver)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384]; int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
                if (out.size() > 8 * 1024 * 1024) throw new Exception("response too large");
            }
            return out.toString("UTF-8");
        }
    }
}
