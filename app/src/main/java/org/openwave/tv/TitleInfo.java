package org.openwave.tv;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Film or episode details recovered from a playlist entry's name. */
public final class TitleInfo {
    public String title = "";
    public int year;
    public int season, episode;
    public boolean isEpisode;

    private static final Pattern EPISODE = Pattern.compile("^S(\\d+)\\s*E(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern YEAR = Pattern.compile("[(\\[ ]((?:19|20)\\d{2})[)\\] ]?");

    public static TitleInfo of(Channel c) {
        TitleInfo t = new TitleInfo();
        String raw;
        Matcher m = EPISODE.matcher(c.name.trim());
        if (c.kind.equals("episode") && m.find()) {
            t.isEpisode = true;
            t.season = Integer.parseInt(m.group(1)); t.episode = Integer.parseInt(m.group(2));
            raw = c.group; // series name
        } else raw = c.name;
        Matcher y = YEAR.matcher(raw);
        if (y.find()) t.year = Integer.parseInt(y.group(1));
        String s = raw.replaceAll("\\[[^\\]]*\\]", " ").replaceAll("\\([^)]*\\)", " ")
                .replaceAll("(?i)^\\s*[A-Z]{2,3}\\s*[|:\\-]\\s*", "")
                .replaceAll("(?i)\\b(4k|uhd|fhd|hd|sd|1080p|720p|multi|dubbed)\\b", " ")
                .replaceAll("\\s+", " ").trim();
        t.title = s;
        return t;
    }

    public String key() { return title.toLowerCase() + "|" + year + "|" + (isEpisode ? "series" : "movie"); }
}
