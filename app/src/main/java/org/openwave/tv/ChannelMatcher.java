package org.openwave.tv;

import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * "Which channel has it": finds the channels of the user's own playlists that show an event, by
 * looking the broadcaster up among channel names and by checking the guide around the start time.
 */
public final class ChannelMatcher {
    public static final class Match {
        public Channel channel;
        public String quality = "SD";
        public int rank;
        public String playlist = "";
        public String reason = "";
        public boolean inGuide;
        public int score;
        public boolean foreign;
    }

    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");
    private static final Pattern TAGS = Pattern.compile("(^| )(hd|fhd|uhd|sd|4k|raw|vip|backup|h265|hevc)( |$)");
    private static final long GUIDE_WINDOW_MS = 60L * 60L * 1000L;
    private static final int CONFIRMED_LIMIT = 12, POSSIBLE_LIMIT = 24, PER_NETWORK = 6;
    /** Score of a channel that is only on the league's network list: nothing ties it to this game. */
    private static final int POSSIBLE = 10;
    /** A network's channel dedicated to a sport none of these leagues play, such as "DAZN F1". */
    private static final Pattern OTHER_SPORT = Pattern.compile("(^| )(f1|formula|golf|cricket|tennis|darts|snooker|boxing|ufc|wwe|rugby|motogp|racing|cycling)( |$)");
    private ChannelMatcher() { }

    public static List<Match> find(SportsData.Event event, Library library, EpgStore epg) {
        Map<String, String> playlistNames = new HashMap<>();
        for (Playlist p : library.playlists) playlistNames.put(p.id, p.name);

        // Cheap pre-filters (raw lowercase substrings) keep 100k-channel libraries fast;
        // only candidates go through the stricter normalised comparison.
        List<Pattern> broadcasters = new ArrayList<>();
        List<String> needles = new ArrayList<>();
        for (String b : event.broadcasters) {
            String n = flat(b);
            if (n.length() < 3) continue;
            broadcasters.add(Pattern.compile("(^| )" + Pattern.quote(n) + "( |$)"));
            needles.add(n.split(" ")[0]);
        }
        List<String> homeWords = new ArrayList<>(), awayWords = new ArrayList<>();
        for (String t : new String[]{event.home, event.homeShort}) { String w = longestWord(t); if (w.length() >= 4 && !homeWords.contains(w)) homeWords.add(w); }
        for (String t : new String[]{event.away, event.awayShort}) { String w = longestWord(t); if (w.length() >= 4 && !awayWords.contains(w)) awayWords.add(w); }
        List<String> teamWords = new ArrayList<>();
        for (String t : new String[]{event.home, event.away, event.homeShort, event.awayShort}) {
            String best = "";
            for (String w : flat(t).split(" ")) if (w.length() > best.length()) best = w;
            if (best.length() >= 4 && !teamWords.contains(best)) teamWords.add(best);
        }
        String home = Locale.getDefault().getCountry().toUpperCase(Locale.ROOT);
        List<String> leagueKeys = leagueKeys(event.league);

        // The fixtures feed mostly names US broadcasters, so also look for networks that carry the
        // league elsewhere (for example TSN shows NFL games in Canada).
        String[] networks = leagueNetworks(event.league);
        Pattern[] networkPatterns = new Pattern[networks.length];
        String[] networkNeedles = new String[networks.length];
        for (int i = 0; i < networks.length; i++) {
            networkPatterns[i] = Pattern.compile("(^| )" + Pattern.quote(networks[i]) + " ?\\d{0,2}( |$)");
            networkNeedles[i] = networks[i].split(" ")[0];
        }
        Map<Match, String> networkOf = new HashMap<>();

        List<Match> found = new ArrayList<>();
        for (Channel c : library.allChannels()) {
            if (!c.kind.equals("live")) continue;
            String lower = c.name.toLowerCase(Locale.ROOT);
            String how = null;
            boolean guide = false;
            boolean candidate = false;
            for (String needle : needles) if (lower.contains(needle)) { candidate = true; break; }
            if (candidate) {
                String name = flat(c.name);
                for (Pattern p : broadcasters) if (p.matcher(name).find()) { how = "Broadcaster"; break; }
            }
            if (!c.epgId.isEmpty() && event.start > 0 && !teamWords.isEmpty()) {
                for (Programme pr : epg.entries(c)) {
                    boolean near = Math.abs(pr.start - event.start) <= GUIDE_WINDOW_MS || (pr.start <= event.start && pr.stop > event.start);
                    if (!near) continue;
                    String text = (pr.title + " " + pr.description).toLowerCase(Locale.ROOT);
                    for (String word : teamWords) if (text.contains(word)) { guide = true; break; }
                    if (guide) {
                        how = (how == null ? "" : how + " · ") + "In guide " +
                                new SimpleDateFormat("h:mm a", Locale.getDefault()).format(new Date(pr.start));
                        break;
                    }
                }
            }
            boolean broadcaster = how != null && how.startsWith("Broadcaster");
            // A name that mentions only one team (for example another game of the same club) is not a match.
            boolean homeHit = homeWords.isEmpty(), awayHit = awayWords.isEmpty();
            for (String w : homeWords) if (lower.contains(w)) { homeHit = true; break; }
            for (String w : awayWords) if (lower.contains(w)) { awayHit = true; break; }
            boolean named = homeHit && awayHit && !(homeWords.isEmpty() && awayWords.isEmpty());
            if (named) how = "Names the match" + (how == null ? "" : " · " + how);
            boolean competition = false;
            if (how == null && !leagueKeys.isEmpty()) {
                String g = c.group.toLowerCase(Locale.ROOT);
                for (String key : leagueKeys) if (g.contains(key)) { competition = true; how = event.league + " event channel"; break; }
            }
            String network = null;
            if (how == null) {
                String name = null;
                for (int i = 0; i < networks.length && network == null; i++) {
                    if (!lower.contains(networkNeedles[i])) continue;
                    if (name == null) name = flat(c.name);
                    if (networkPatterns[i].matcher(name).find() && !OTHER_SPORT.matcher(name).find()) network = networks[i];
                }
                if (network != null) how = "May carry it · network often shows " + event.league;
            }
            if (how == null) continue;
            Match m = new Match();
            m.score = network != null ? POSSIBLE : (named ? 100 : 0) + (guide ? 80 : 0) + (competition ? 40 : 0) + (broadcaster ? 20 : 0);
            m.channel = c; m.inGuide = guide; m.reason = how;
            m.playlist = playlistNames.getOrDefault(c.playlistId, "Playlist");
            m.quality = quality(c.name);
            m.rank = m.quality.equals("4K") ? 4 : m.quality.equals("FHD") ? 3 : m.quality.equals("HD") ? 2 : 1;
            m.foreign = isForeign(c.name, c.group, home);
            if (network != null) networkOf.put(m, network);
            found.add(m);
        }
        found.sort((a, b) -> {
            if (a.score != b.score) return Integer.compare(b.score, a.score);
            if (a.inGuide != b.inGuide) return a.inGuide ? -1 : 1;
            if (a.foreign != b.foreign) return a.foreign ? 1 : -1;
            if (a.rank != b.rank) return Integer.compare(b.rank, a.rank);
            return a.channel.name.compareToIgnoreCase(b.channel.name);
        });
        List<Match> out = new ArrayList<>();
        int competitionOnly = 0;
        for (Match m : found) {
            if (m.score == POSSIBLE) continue;
            if (m.score == 40 && ++competitionOnly > 6) continue;
            out.add(m);
            if (out.size() == CONFIRMED_LIMIT) break;
        }
        // Then the possibles: one entry per channel in its best quality, a few per network, so TSN 1 to 5
        // all appear without one network filling the list. A country tag is normal for these, so it
        // doesn't count against them here.
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Match m : out) seen.add(channelKey(m.channel.name));
        Map<String, Match> best = new HashMap<>();
        for (Match m : found) {
            if (m.score != POSSIBLE) continue;
            String key = channelKey(m.channel.name);
            if (seen.contains(key)) continue;
            Match old = best.get(key);
            if (old == null || m.rank > old.rank) best.put(key, m);
        }
        List<String> order = java.util.Arrays.asList(networks);
        List<Map.Entry<String, Match>> possible = new ArrayList<>(best.entrySet());
        possible.sort((a, b) -> {
            int n = Integer.compare(order.indexOf(networkOf.get(a.getValue())), order.indexOf(networkOf.get(b.getValue())));
            return n != 0 ? n : a.getKey().compareTo(b.getKey());
        });
        Map<String, Integer> perNetwork = new HashMap<>();
        int added = 0;
        for (Map.Entry<String, Match> e : possible) {
            String network = networkOf.get(e.getValue());
            int count = perNetwork.getOrDefault(network, 0);
            if (count >= PER_NETWORK) continue;
            perNetwork.put(network, count + 1);
            out.add(e.getValue());
            if (++added == POSSIBLE_LIMIT) break;
        }
        return out;
    }

    /** "CA| TSN 1 FHD", "CA TSN1" and "TSN 1 HD" are the same channel. */
    private static String channelKey(String name) {
        String s = flat(COUNTRY_PREFIX.matcher(name.trim()).replaceFirst(""));
        return s.replaceFirst("^(ca|us|usa|uk) ", "").replace(" ", "");
    }

    /** Networks that regularly show each league outside the US feed's listing. Lower-case, as flat() writes names. */
    static String[] leagueNetworks(String league) {
        switch (league == null ? "" : league) {
            case "NFL": return new String[]{"tsn", "dazn", "sky sports nfl", "nfl network", "nfl redzone", "nfl red zone"};
            case "NBA": return new String[]{"tsn", "sportsnet", "nba tv"};
            case "NHL": return new String[]{"tsn", "sportsnet", "nhl network", "rds", "tva sports"};
            case "MLB": return new String[]{"sportsnet", "tsn", "mlb network"};
            case "Premier League": return new String[]{"sky sports premier league", "sky sports main event", "tnt sports", "usa network", "fubo sports", "supersport premier league"};
            case "Champions League": return new String[]{"tnt sports", "bein sports", "dazn", "paramount", "supersport football"};
            case "La Liga": return new String[]{"bein sports", "premier sports", "laliga tv", "dazn"};
            case "Bundesliga": return new String[]{"sky sport bundesliga", "sky sports football", "dazn"};
            default: return new String[0];
        }
    }

    // "(MX) Name", "[MX] Name", "MX | Name", "MX: Name"
    private static final Pattern COUNTRY_PREFIX = Pattern.compile("^(?:[\\[(]([A-Za-z]{2})[\\])]|([A-Za-z]{2})\\s*[|:\\-])");

    private static String countryCode(String s) {
        java.util.regex.Matcher m = COUNTRY_PREFIX.matcher(s.trim());
        if (!m.find()) return null;
        return (m.group(1) != null ? m.group(1) : m.group(2)).toUpperCase(Locale.ROOT);
    }

    /** A channel tagged with another country's code, e.g. "(MX) Paramount" for a US viewer. */
    private static boolean isForeign(String name, String group, String home) {
        if (home.isEmpty()) return false;
        String code = countryCode(name);
        if (code == null) code = countryCode(group);
        if (code == null) return false;
        return !code.equals(home) && !(code.equals("UK") && home.equals("GB"));
    }

    private static String longestWord(String name) {
        String best = "";
        for (String w : flat(name).split(" ")) if (w.length() > best.length()) best = w;
        return best;
    }

    /** Words in a provider's channel group that identify a competition. */
    private static List<String> leagueKeys(String league) {
        String l = league == null ? "" : league.toLowerCase(Locale.ROOT);
        List<String> keys = new ArrayList<>();
        if (l.contains("champions")) { keys.add("uefa"); keys.add("champions"); }
        else if (l.contains("premier")) { keys.add("epl"); keys.add("premier league"); keys.add("pl+"); }
        else if (l.contains("liga")) { keys.add("la liga"); keys.add("laliga"); }
        else if (l.contains("bundesliga")) keys.add("bundesliga");
        else if (l.equals("nba")) keys.add("nba");
        else if (l.equals("nfl")) keys.add("nfl");
        else if (l.equals("nhl")) keys.add("nhl");
        else if (l.equals("mlb")) keys.add("mlb");
        return keys;
    }

    static String quality(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.contains("4k") || n.contains("uhd")) return "4K";
        if (n.contains("fhd") || n.contains("1080")) return "FHD";
        if (n.matches(".*(^|[^a-z])hd([^a-z]|$).*") || n.contains("720")) return "HD";
        return "SD";
    }

    /** Lower-case, accent-free, letters and digits only, quality tags dropped. */
    static String flat(String value) {
        if (value == null) return "";
        String s = Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
        s = NON_ALNUM.matcher(s).replaceAll(" ");
        s = TAGS.matcher(s).replaceAll(" ");
        return s.replaceAll(" +", " ").trim();
    }
}
