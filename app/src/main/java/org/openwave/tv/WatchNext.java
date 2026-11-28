package org.openwave.tv;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.net.Uri;
import android.os.Build;

/** Reports playback progress to the Google TV home screen's "Continue watching" row (best effort). */
final class WatchNext {
    private WatchNext() { }

    /** position < 0 removes the entry (finished). */
    static void update(Context context, Channel ch, long position, long duration) {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            Uri base = TvContract.WatchNextPrograms.CONTENT_URI;
            String id = ch.key();
            Long existing = null;
            try (Cursor cur = context.getContentResolver().query(base,
                    new String[]{TvContract.WatchNextPrograms._ID, TvContract.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID}, null, null, null)) {
                while (cur != null && cur.moveToNext()) if (id.equals(cur.getString(1))) { existing = cur.getLong(0); break; }
            }
            if (position < 0) {
                if (existing != null) context.getContentResolver().delete(ContentUris.withAppendedId(base, existing), null, null);
                return;
            }
            boolean episode = ch.kind.equals("episode");
            ContentValues v = new ContentValues();
            v.put(TvContract.WatchNextPrograms.COLUMN_TYPE, episode ? TvContract.WatchNextPrograms.TYPE_TV_EPISODE : TvContract.WatchNextPrograms.TYPE_MOVIE);
            v.put(TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE, TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE);
            v.put(TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, System.currentTimeMillis());
            v.put(TvContract.WatchNextPrograms.COLUMN_TITLE, episode ? ch.group : ch.name);
            if (episode) v.put(TvContract.WatchNextPrograms.COLUMN_EPISODE_TITLE, ch.name);
            v.put(TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS, (int) Math.min(Integer.MAX_VALUE, duration));
            v.put(TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, (int) Math.min(Integer.MAX_VALUE, position));
            v.put(TvContract.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, id);
            if (ch.logo != null && ch.logo.startsWith("http")) v.put(TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI, ch.logo);
            // No credentials in the intent: the app looks the title up again by key.
            Intent open = new Intent(context, MainActivity.class).putExtra("resumeKey", id);
            v.put(TvContract.WatchNextPrograms.COLUMN_INTENT_URI, open.toUri(Intent.URI_INTENT_SCHEME));
            if (existing != null) context.getContentResolver().update(ContentUris.withAppendedId(base, existing), v, null, null);
            else context.getContentResolver().insert(base, v);
        } catch (Exception e) {
            android.util.Log.i("OpenWave", "Watch Next not updated: " + e.getClass().getSimpleName());
        }
    }
}
