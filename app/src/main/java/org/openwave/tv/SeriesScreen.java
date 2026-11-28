package org.openwave.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A series: seasons on the left, that season's episodes on the right, with watch history. */
final class SeriesScreen extends Dialog {
    interface Actions {
        void play(Channel episode, List<Channel> all);
        void download(Channel episode);
    }

    private static final class Episode {
        Channel channel;
        int season, number;
        String title;
    }

    private static final Pattern NAME = Pattern.compile("^S(\\d+) E(\\d+) · (.*)$");
    private static final Pattern REPEATED = Pattern.compile("^.*?\\bS\\d{1,3}\\s*E\\d{1,4}\\b\\s*[-–:|.]*\\s*", Pattern.CASE_INSENSITIVE);

    private final Activity activity;
    private final Channel series;
    private final Actions actions;
    private final Library library;
    private final List<Episode> all = new ArrayList<>();
    private final List<Channel> ordered = new ArrayList<>();
    private final TreeMap<Integer, List<Episode>> seasons = new TreeMap<>();
    private final List<Integer> seasonNumbers = new ArrayList<>();
    private final List<Button> seasonButtons = new ArrayList<>();
    private List<Episode> shown = new ArrayList<>();
    private int season = -1;
    private TextView summary;
    private Button resume;
    private ListView list;
    private Episode upNext;

    SeriesScreen(Activity activity, Channel series, List<Channel> episodes, Library library, Actions actions) {
        super(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        this.activity = activity; this.series = series; this.actions = actions; this.library = library;
        int position = 0;
        for (Channel c : episodes) {
            Episode e = new Episode();
            e.channel = c; position++;
            Matcher m = NAME.matcher(c.name);
            if (m.matches()) {
                e.season = number(m.group(1), 1); e.number = number(m.group(2), position);
                String title = m.group(3);
                String cleaned = REPEATED.matcher(title).replaceFirst("").trim();
                e.title = cleaned.isEmpty() ? "Episode " + e.number : cleaned;
            } else { e.season = 1; e.number = position; e.title = c.name; }
            all.add(e);
        }
        Collections.sort(all, (a, b) -> a.season != b.season ? Integer.compare(a.season, b.season) : Integer.compare(a.number, b.number));
        for (Episode e : all) {
            ordered.add(e.channel);
            List<Episode> group = seasons.get(e.season);
            if (group == null) { group = new ArrayList<>(); seasons.put(e.season, group); }
            group.add(e);
        }
        seasonNumbers.addAll(seasons.keySet());
    }

    private static int number(String s, int fallback) {
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return fallback; }
    }

    private int d(int v) { return Ui.dp(activity, v); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Window w = getWindow();
        if (w != null) { w.setBackgroundDrawable(new ColorDrawable(Ui.BG)); w.setLayout(-1, -1); }
        LinearLayout root = Ui.column(activity);
        root.setBackgroundColor(Ui.BG);
        root.setPadding(d(48), d(30), d(48), d(24));

        LinearLayout header = Ui.row(activity);
        FrameLayout art = Ui.art(activity, Ui.SOFT);
        ImageView poster = new ImageView(activity);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        ImageLoader.into(poster, series.logo);
        art.addView(poster, new FrameLayout.LayoutParams(-1, -1));
        header.addView(art, new LinearLayout.LayoutParams(d(64), d(94)));
        LinearLayout titles = Ui.column(activity);
        TextView title = Ui.text(activity, series.name, 26, Ui.TEXT); Ui.bold(title);
        title.setSingleLine(true); title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titles.addView(title, Ui.lp(activity, -1, 34, 0));
        summary = Ui.text(activity, "", 13, Ui.MUTED);
        titles.addView(summary, Ui.lp(activity, -1, 22, 2));
        resume = Ui.pill(activity, "▶  Play", true);
        resume.setSingleLine(true);
        resume.setOnClickListener(v -> { if (upNext != null) actions.play(upNext.channel, ordered); });
        // Down goes to the season already showing, not whichever button happens to be nearest.
        resume.setOnKeyListener((v, code, event) -> {
            if (code == KeyEvent.KEYCODE_DPAD_DOWN && event.getAction() == KeyEvent.ACTION_DOWN && season >= 0) { seasonButtons.get(season).requestFocus(); return true; }
            return false;
        });
        titles.addView(resume, Ui.lp(activity, -2, 38, 8));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1); tp.leftMargin = d(20);
        header.addView(titles, tp);
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout body = Ui.row(activity);
        body.setGravity(Gravity.TOP);
        ScrollView seasonScroll = new ScrollView(activity);
        seasonScroll.setVerticalScrollBarEnabled(false);
        LinearLayout column = Ui.column(activity);
        column.setPadding(d(4), d(4), d(4), d(4));
        seasonScroll.addView(column);
        for (int i = 0; i < seasonNumbers.size(); i++) {
            int index = i;
            Button b = new Button(activity);
            b.setAllCaps(false); b.setTextSize(15); b.setSingleLine(true);
            b.setStateListAnimator(null); b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            b.setPadding(d(16), 0, d(12), 0);
            b.setOnFocusChangeListener((v, focused) -> { if (focused) showSeason(index, -1); styleSeasons(); });
            b.setOnClickListener(v -> { showSeason(index, -1); list.requestFocus(); });
            b.setOnKeyListener((v, code, event) -> {
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT && event.getAction() == KeyEvent.ACTION_DOWN) { list.requestFocus(); return true; }
                return false;
            });
            seasonButtons.add(b);
            column.addView(b, Ui.lp(activity, -1, 42, 6));
        }
        body.addView(seasonScroll, new LinearLayout.LayoutParams(d(210), -1));

        list = new ListView(activity);
        list.setDivider(null); list.setDividerHeight(d(8));
        list.setSelector(Ui.selectorRing(activity));
        list.setDrawSelectorOnTop(true);
        list.setVerticalScrollBarEnabled(false);
        list.setCacheColorHint(0);
        list.setPadding(d(4), d(4), d(4), d(4));
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, at, id) -> actions.play(shown.get(at).channel, ordered));
        list.setOnItemLongClickListener((parent, view, at, id) -> { options(at); return true; });
        list.setOnKeyListener((v, code, event) -> {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT && event.getAction() == KeyEvent.ACTION_DOWN && season >= 0) { seasonButtons.get(season).requestFocus(); return true; }
            return false;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1); lp.leftMargin = d(18);
        body.addView(list, lp);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, 0, 1); bp.topMargin = d(16);
        root.addView(body, bp);
        root.addView(Ui.text(activity, "Hold OK on an episode to download it or mark it watched", 12, Ui.MUTED), Ui.lp(activity, -1, 18, 8));
        setContentView(root);

        refresh();
        int start = upNext == null ? 0 : Math.max(0, seasonNumbers.indexOf(upNext.season));
        showSeason(start, upNext == null ? 0 : Math.max(0, seasons.get(seasonNumbers.get(start)).indexOf(upNext)));
        resume.requestFocus();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && list != null) refresh(); // back from the player or a menu
    }

    private WatchLog.Entry entry(Episode e) {
        WatchLog.Entry saved = WatchLog.get(activity, e.channel.key());
        if (saved != null) return saved;
        long older = library.resumePosition(e.channel); // places saved before watch history existed
        if (older <= 0) return null;
        WatchLog.Entry x = new WatchLog.Entry(); x.position = older;
        return x;
    }

    /** Continue the episode last watched, or the first unwatched one after it. */
    private void refresh() {
        int watched = 0, latest = -1;
        long newest = 0;
        for (int i = 0; i < all.size(); i++) {
            WatchLog.Entry e = entry(all.get(i));
            if (e == null || !e.watched && e.position == 0 && e.updated == 0) continue;
            if (e.watched) watched++;
            if (latest < 0 || e.updated > newest) { newest = e.updated; latest = i; }
        }
        String label;
        if (latest < 0) { upNext = all.get(0); label = "▶  Play " + code(upNext); }
        else {
            WatchLog.Entry last = entry(all.get(latest));
            if (!last.watched) {
                upNext = all.get(latest);
                label = "▶  Continue " + code(upNext) + (last.duration > 0 ? "  ·  " + minutes(last.duration - last.position) + " left" : "");
            } else {
                upNext = null;
                for (int i = latest + 1; i < all.size() && upNext == null; i++) {
                    WatchLog.Entry e = entry(all.get(i));
                    if (e == null || !e.watched) upNext = all.get(i);
                }
                if (upNext != null) label = "▶  Next up " + code(upNext);
                else { upNext = all.get(0); label = "▶  Watch again from " + code(upNext); }
            }
        }
        resume.setText(label);
        summary.setText(seasonNumbers.size() + (seasonNumbers.size() == 1 ? " season" : " seasons") + "  ·  " + all.size() + " episodes  ·  " + watched + " watched");
        for (int i = 0; i < seasonButtons.size(); i++) {
            int n = seasonNumbers.get(i), done = 0;
            for (Episode e : seasons.get(n)) { WatchLog.Entry x = entry(e); if (x != null && x.watched) done++; }
            String name = n == 0 ? "Specials" : "Season " + n;
            int total = seasons.get(n).size();
            seasonButtons.get(i).setText(name + "   " + (done == total ? "✓" : done + "/" + total));
        }
        styleSeasons();
        adapter.notifyDataSetChanged();
    }

    private void styleSeasons() {
        for (int i = 0; i < seasonButtons.size(); i++) {
            Button b = seasonButtons.get(i);
            boolean focused = b.isFocused(), selected = i == season;
            b.setBackground(Ui.background(focused ? Ui.TEXT : selected ? Ui.GLASS : Ui.CARD, d(12)));
            b.setTextColor(focused ? Ui.BG : Ui.TEXT);
        }
    }

    private void showSeason(int index, int select) {
        if (index == season && select < 0) return;
        season = index;
        shown = seasons.get(seasonNumbers.get(index));
        adapter.notifyDataSetChanged();
        int at = Math.max(0, select);
        if (select < 0) {
            // land on the first episode that isn't finished
            for (int i = 0; i < shown.size(); i++) { WatchLog.Entry e = entry(shown.get(i)); if (e == null || !e.watched) { at = i; break; } }
        }
        list.setSelectionFromTop(at, d(60));
        styleSeasons();
    }

    private void options(int at) {
        Episode e = shown.get(at);
        WatchLog.Entry x = entry(e);
        boolean watched = x != null && x.watched;
        String[] labels = {
                Downloads.saved(activity, e.channel.key()) != null ? "Downloaded ✓" : "Download",
                watched ? "Mark as not watched" : "Mark as watched",
                "Mark this and all earlier episodes watched",
                "Mark the whole season as not watched"};
        new AlertDialog.Builder(activity).setTitle(code(e) + "  ·  " + e.title).setItems(labels, (dialog, which) -> {
            if (which == 0) actions.download(e.channel);
            else if (which == 1) WatchLog.setWatched(activity, e.channel.key(), !watched);
            else if (which == 2) {
                int stop = all.indexOf(e);
                for (int i = 0; i <= stop; i++) WatchLog.setWatched(activity, all.get(i).channel.key(), true);
            } else for (Episode other : shown) WatchLog.setWatched(activity, other.channel.key(), false);
            refresh();
        }).setNegativeButton("Cancel", null).show();
    }

    private static String code(Episode e) { return "S" + e.season + " E" + e.number; }

    private static String minutes(long ms) { return Math.max(1, Math.round(ms / 60000f)) + " min"; }

    private static String clock(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View reuse, ViewGroup parent) {
            Row row = reuse == null ? new Row() : (Row) reuse.getTag();
            Episode e = shown.get(i);
            WatchLog.Entry x = entry(e);
            boolean watched = x != null && x.watched;
            row.number.setText(watched ? "✓" : String.valueOf(e.number));
            row.title.setText(e.number + ".  " + e.title);
            row.title.setTextColor(watched ? Ui.MUTED : Ui.TEXT);
            String status = watched ? "Watched" : x == null || x.position <= 0 ? "Not watched"
                    : x.duration > 0 ? minutes(x.duration - x.position) + " left" : "Stopped at " + clock(x.position);
            if (Downloads.saved(activity, e.channel.key()) != null) status += "  ·  Downloaded";
            row.status.setText(status);
            float done = x == null ? 0 : x.fraction();
            row.track.setVisibility(!watched && done > 0 ? View.VISIBLE : View.INVISIBLE);
            LinearLayout.LayoutParams fill = new LinearLayout.LayoutParams(0, -1, done);
            LinearLayout.LayoutParams rest = new LinearLayout.LayoutParams(0, -1, 1f - done);
            row.fill.setLayoutParams(fill); row.rest.setLayoutParams(rest);
            return row.view;
        }
    };

    private final class Row {
        final LinearLayout view = Ui.row(activity), track = Ui.row(activity);
        final TextView number = Ui.text(activity, "", 16, Ui.TEXT), title = Ui.text(activity, "", 15, Ui.TEXT), status = Ui.text(activity, "", 12, Ui.MUTED);
        final View fill = new View(activity), rest = new View(activity);

        Row() {
            view.setBackground(Ui.background(Ui.CARD, d(12)));
            view.setPadding(d(14), d(10), d(16), d(10));
            view.setLayoutParams(new AbsListView.LayoutParams(-1, d(66)));
            number.setGravity(Gravity.CENTER);
            number.setBackground(Ui.background(Ui.GLASS, d(10)));
            view.addView(number, new LinearLayout.LayoutParams(d(46), d(46)));
            LinearLayout words = Ui.column(activity);
            Ui.bold(title); title.setSingleLine(true); title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            words.addView(title, Ui.lp(activity, -1, 21, 0));
            words.addView(status, Ui.lp(activity, -1, 17, 2));
            track.setBackgroundColor(0x40FFFFFF);
            fill.setBackgroundColor(Ui.TEXT);
            track.addView(fill); track.addView(rest);
            words.addView(track, Ui.lp(activity, 220, 3, 3));
            LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, -2, 1); wp.leftMargin = d(14);
            view.addView(words, wp);
            view.setTag(this);
        }
    }
}
