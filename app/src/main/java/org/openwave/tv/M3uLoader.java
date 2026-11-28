package org.openwave.tv;

import android.content.ContentResolver;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class M3uLoader {
    private static final Pattern ATTR = Pattern.compile("([A-Za-z0-9_-]+)=\"([^\"]*)\"");
    private M3uLoader() { }

    public static List<Channel> load(Playlist p, ContentResolver resolver) throws Exception {
        List<Channel> result = new ArrayList<>();
        String group = "Other";
        Channel pending = null;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(Network.open(p.source, resolver), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("#EXTINF:")) {
                    pending = new Channel();
                    pending.playlistId = p.id;
                    pending.group = group;
                    int comma = line.lastIndexOf(',');
                    pending.name = comma >= 0 ? line.substring(comma + 1).trim() : "Channel";
                    Matcher matcher = ATTR.matcher(comma >= 0 ? line.substring(0, comma) : line);
                    while (matcher.find()) {
                        String key = matcher.group(1);
                        String value = matcher.group(2);
                        switch (key) {
                            case "tvg-id": pending.epgId = value; break;
                            case "tvg-logo": pending.logo = value; break;
                            case "group-title": pending.group = value.isEmpty() ? "Other" : value; break;
                            case "catchup-source": pending.catchupTemplate = value; break;
                            case "catchup-days": try { pending.catchupDays = Integer.parseInt(value); } catch (Exception ignored) { } break;
                        }
                    }
                } else if (line.startsWith("#EXTGRP:")) {
                    group = line.substring(8).trim();
                    if (pending != null) pending.group = group;
                } else if (!line.isEmpty() && !line.startsWith("#")) {
                    if (pending == null) {
                        pending = new Channel();
                        pending.name = "Channel " + (result.size() + 1);
                        pending.group = group;
                    }
                    pending.url = line;
                    pending.id = pending.epgId.isEmpty() ? Integer.toHexString(line.hashCode()) : pending.epgId + ":" + Integer.toHexString(line.hashCode());
                    pending.playlistId = p.id;
                    result.add(pending);
                    pending = null;
                }
            }
        }
        if (result.isEmpty()) throw new Exception("No playable entries found in M3U playlist");
        return result;
    }
}
