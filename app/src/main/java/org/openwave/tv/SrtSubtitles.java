package org.openwave.tv;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** SubRip captions we render ourselves, so the delay can change instantly in either direction. */
final class SrtSubtitles {
    static final class Cue {
        final long start, end; final String text;
        Cue(long start, long end, String text) { this.start = start; this.end = end; this.text = text; }
    }

    private static final Pattern TIME = Pattern.compile("(\\d+):(\\d\\d):(\\d\\d)[,.](\\d{1,3})\\s*-->\\s*(\\d+):(\\d\\d):(\\d\\d)[,.](\\d{1,3})");
    final List<Cue> cues = new ArrayList<>();

    static SrtSubtitles parse(File file) throws Exception {
        String raw = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).replace("﻿", "").replace("\r", "");
        SrtSubtitles result = new SrtSubtitles();
        for (String block : raw.split("\n\n+")) {
            String[] lines = block.trim().split("\n");
            for (int i = 0; i < lines.length; i++) {
                Matcher m = TIME.matcher(lines[i]);
                if (!m.find()) continue;
                long start = ms(m.group(1), m.group(2), m.group(3), m.group(4)), end = ms(m.group(5), m.group(6), m.group(7), m.group(8));
                StringBuilder text = new StringBuilder();
                for (int k = i + 1; k < lines.length; k++) text.append(text.length() > 0 ? "\n" : "").append(lines[k]);
                String clean = text.toString().replaceAll("<[^>]+>", "").replaceAll("\\{\\\\[^}]*\\}", "").trim();
                if (!clean.isEmpty() && end > start) result.cues.add(new Cue(start, end, clean));
                break;
            }
        }
        result.cues.sort((a, b) -> Long.compare(a.start, b.start));
        return result;
    }

    private static long ms(String h, String m, String s, String f) {
        String frac = (f + "00").substring(0, 3);
        return ((Long.parseLong(h) * 60 + Long.parseLong(m)) * 60 + Long.parseLong(s)) * 1000 + Long.parseLong(frac);
    }

    /** Cue showing at media time t once shifted by delayMs, or null. */
    Cue at(long t, long delayMs) {
        long x = t - delayMs;
        int lo = 0, hi = cues.size() - 1, found = -1;
        while (lo <= hi) { int mid = (lo + hi) >>> 1; if (cues.get(mid).start <= x) { found = mid; lo = mid + 1; } else hi = mid - 1; }
        for (int i = found; i >= 0 && i > found - 4; i--) if (cues.get(i).end > x) return cues.get(i);
        return null;
    }
}
