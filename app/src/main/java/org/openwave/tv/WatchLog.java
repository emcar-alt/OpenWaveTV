package org.openwave.tv;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * How far each film and episode has been watched. Kept for every title (the "recently watched"
 * list only holds 20). Entries are keyed by playlist and title id and hold no addresses.
 */
final class WatchLog {
    static final class Entry {
        long position, duration, updated;
        boolean watched;
        float fraction() { return watched ? 1f : duration > 0 ? Math.min(1f, position / (float) duration) : 0f; }
    }
    private static final long STARTED = 15000;
    private WatchLog() { }

    private static SharedPreferences prefs(Context c) { return c.getApplicationContext().getSharedPreferences("watch_log", Context.MODE_PRIVATE); }

    static Entry get(Context c, String key) {
        String raw = prefs(c).getString(key, null);
        if (raw == null) return null;
        String[] p = raw.split("\\|");
        try {
            Entry e = new Entry();
            e.position = Long.parseLong(p[0]); e.duration = Long.parseLong(p[1]);
            e.watched = p[2].equals("1"); e.updated = Long.parseLong(p[3]);
            return e;
        } catch (RuntimeException bad) { return null; }
    }

    private static void put(Context c, String key, Entry e) {
        prefs(c).edit().putString(key, e.position + "|" + e.duration + "|" + (e.watched ? "1" : "0") + "|" + e.updated).apply();
    }

    /** Called by the player. Near the end counts as watched; a few seconds never erases a saved place. */
    static void record(Context c, Channel channel, long position, long duration) {
        if (channel == null || channel.kind.equals("live") || duration <= 0 || position < 0) return;
        Entry old = get(c, channel.key());
        Entry e = old == null ? new Entry() : old;
        if (position >= duration * 93 / 100) { e.watched = true; e.position = 0; }
        else if (position >= STARTED) { e.watched = false; e.position = position; }
        else return;
        e.duration = duration; e.updated = System.currentTimeMillis();
        put(c, channel.key(), e);
    }

    static void setWatched(Context c, String key, boolean watched) {
        // "Not watched" is stored too, so an older saved place can't come back.
        if (!watched) { put(c, key, new Entry()); return; }
        Entry e = get(c, key);
        if (e == null) e = new Entry();
        e.watched = true; e.position = 0; e.updated = System.currentTimeMillis();
        put(c, key, e);
    }
}
