package org.openwave.tv;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Sports: For you / Scores / Channels. Every match opens "Which channel has it". */
public final class SportsPage {
    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);
    private static final String[] TABS = {"For you", "Scores", "Channels"};
    private static int scoreLeague = 0;
    private SportsPage() { }

    public static View build(Context context, Library library, EpgStore epg, ShowcasePages.Actions actions, String tab) {
        List<Channel> matching = ShowcasePages.sportsChannels(library.allChannels(), 60);
        int screenH = context.getResources().getDisplayMetrics().heightPixels;
        FrameLayout page = new FrameLayout(context);
        page.addView(ArtView.variant(context, 1), new FrameLayout.LayoutParams(-1, Math.round(screenH * .62f)));
        View side = new View(context);
        side.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xf20c0c0e, 0xb00c0c0e, 0x300c0c0e}));
        page.addView(side, new FrameLayout.LayoutParams(-1, Math.round(screenH * .62f)));
        View down = new View(context);
        down.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x000c0c0e, 0xff0c0c0e}));
        page.addView(down, new FrameLayout.LayoutParams(-1, Math.round(screenH * .62f)));
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true); scroll.setVerticalScrollBarEnabled(false);
        page.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout body = Ui.column(context);
        body.setPadding(Ui.dp(context, 48), Ui.dp(context, 78), Ui.dp(context, 48), Ui.dp(context, 40));
        body.setClipChildren(false); body.setClipToPadding(false);
        scroll.addView(body);

        LinearLayout header = Ui.row(context);
        TextView title = Ui.text(context, "Sports", 28, Ui.TEXT); Ui.bold(title);
        header.addView(title, new LinearLayout.LayoutParams(-2, -2));
        header.addView(Ui.text(context, "   Match finder · your channels", 13, Ui.MUTED), new LinearLayout.LayoutParams(0, -2, 1));
        body.addView(header, Ui.lp(context, -1, 38, 0));

        LinearLayout tabs = Ui.row(context);
        for (String name : TABS) {
            Button b = Ui.button(context, name);
            if (name.equals(tab)) { b.setBackground(Ui.background(Ui.TEXT, Ui.dp(context, 40))); b.setTextColor(Ui.BG); }
            b.setOnClickListener(v -> actions.sportsTab(name));
            LinearLayout.LayoutParams lp = Ui.lp(context, -2, 40, 0);
            lp.rightMargin = Ui.dp(context, 10);
            tabs.addView(b, lp);
        }
        body.addView(tabs, Ui.lp(context, -1, 48, 10));

        if (tab.equals("Scores")) scores(context, body, actions);
        else if (tab.equals("Channels")) channels(context, body, matching, epg, actions);
        else forYou(context, body, matching, epg, actions);
        return page;
    }

    private static void forYou(Context context, LinearLayout body, List<Channel> matching, EpgStore epg, ShowcasePages.Actions actions) {
        TextView heading = Ui.text(context, "Live and upcoming", 20, Ui.TEXT); Ui.bold(heading);
        body.addView(heading, Ui.lp(context, -1, 30, 26));
        body.addView(Ui.text(context, "Pick a match and we find the channel on your playlists that shows it.", 13, Ui.MUTED), Ui.lp(context, -1, 20, 2));
        HorizontalScrollView scroller = new HorizontalScrollView(context);
        scroller.setHorizontalScrollBarEnabled(false); scroller.setClipToPadding(false);
        scroller.setPadding(Ui.dp(context, 4), Ui.dp(context, 12), Ui.dp(context, 4), Ui.dp(context, 12));
        LinearLayout cards = Ui.row(context);
        cards.setClipChildren(false);
        scroller.addView(cards);
        cards.addView(Ui.text(context, "Loading matches…", 14, Ui.MUTED), new LinearLayout.LayoutParams(Ui.dp(context, 300), Ui.dp(context, 132)));
        body.addView(scroller, Ui.lp(context, -1, 168, 6));
        AtomicInteger pending = new AtomicInteger(SportsData.LEAGUES.length);
        List<SportsData.Event> all = Collections.synchronizedList(new ArrayList<>());
        for (SportsData.League league : SportsData.LEAGUES) POOL.execute(() -> {
            all.addAll(SportsData.fetch(league, context.getContentResolver()));
            if (pending.decrementAndGet() > 0) return;
            List<SportsData.Event> sorted = new ArrayList<>(all);
            sorted.removeIf(SportsData.Event::finished);
            sorted.sort((x, y) -> {
                int rx = x.live() ? 0 : 1, ry = y.live() ? 0 : 1;
                return rx != ry ? Integer.compare(rx, ry) : Long.compare(x.start, y.start);
            });
            List<SportsData.Event> top = sorted.size() > 16 ? new ArrayList<>(sorted.subList(0, 16)) : sorted;
            scroller.post(() -> {
                cards.removeAllViews();
                if (top.isEmpty()) {
                    cards.addView(Ui.text(context, "No matches found right now. Check the Scores tab or your connection.", 14, Ui.MUTED),
                            new LinearLayout.LayoutParams(Ui.dp(context, 520), Ui.dp(context, 60)));
                    return;
                }
                for (SportsData.Event e : top) {
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(context, 300), Ui.dp(context, 132));
                    lp.rightMargin = Ui.dp(context, 14);
                    cards.addView(eventCard(context, e, actions), lp);
                }
            });
        });
        ShowcasePages.addRail(context, body, "Sports channels", "From your playlists",
                matching.size() > 14 ? new ArrayList<>(matching.subList(0, 14)) : matching, epg, actions, false);
        if (matching.isEmpty()) body.addView(Ui.text(context,
                "No sports channels matched yet. Add a playlist, or search for a channel by name.", 15, Ui.MUTED), Ui.lp(context, -1, 40, 16));
    }

    private static void scores(Context context, LinearLayout body, ShowcasePages.Actions actions) {
        HorizontalScrollView chipScroll = new HorizontalScrollView(context);
        chipScroll.setHorizontalScrollBarEnabled(false); chipScroll.setClipToPadding(false);
        chipScroll.setPadding(Ui.dp(context, 4), Ui.dp(context, 4), Ui.dp(context, 4), Ui.dp(context, 4));
        LinearLayout chips = Ui.row(context);
        chipScroll.addView(chips);
        LinearLayout list = Ui.column(context);
        for (int i = 0; i < SportsData.LEAGUES.length; i++) {
            final int index = i;
            Button chip = Ui.chip(context, SportsData.LEAGUES[i].name, i == scoreLeague);
            chip.setOnClickListener(v -> {
                scoreLeague = index;
                for (int k = 0; k < chips.getChildCount(); k++) Ui.setChipSelected(context, (Button) chips.getChildAt(k), k == index);
                loadScores(context, list, actions);
            });
            LinearLayout.LayoutParams lp = Ui.lp(context, -2, 36, 0);
            lp.rightMargin = Ui.dp(context, 8);
            chips.addView(chip, lp);
        }
        body.addView(chipScroll, Ui.lp(context, -1, 48, 8));
        body.addView(list, Ui.lp(context, -1, -2, 8));
        loadScores(context, list, actions);
    }

    private static void loadScores(Context context, LinearLayout list, ShowcasePages.Actions actions) {
        list.removeAllViews();
        list.addView(Ui.text(context, "Loading matches…", 14, Ui.MUTED), Ui.lp(context, -1, 40, 0));
        SportsData.League league = SportsData.LEAGUES[scoreLeague];
        POOL.execute(() -> {
            List<SportsData.Event> events = SportsData.fetch(league, context.getContentResolver());
            list.post(() -> {
                if (SportsData.LEAGUES[scoreLeague] != league) return;
                list.removeAllViews();
                if (events.isEmpty()) {
                    list.addView(Ui.text(context, "No " + league.name + " matches today.", 15, Ui.MUTED), Ui.lp(context, -1, 40, 0));
                    return;
                }
                for (SportsData.Event e : events) list.addView(scoreRow(context, e, actions), Ui.lp(context, -1, 58, 8));
            });
        });
    }

    private static void channels(Context context, LinearLayout body, List<Channel> matching, EpgStore epg, ShowcasePages.Actions actions) {
        body.addView(Ui.text(context, matching.size() + " sports channels on your playlists", 14, Ui.MUTED), Ui.lp(context, -1, 24, 10));
        if (matching.isEmpty()) {
            body.addView(Ui.text(context, "No sports channels matched yet. Add a playlist or search for a channel by name.", 15, Ui.MUTED), Ui.lp(context, -1, 40, 12));
            return;
        }
        int perRow = 4;
        LinearLayout row = null;
        for (int i = 0; i < matching.size(); i++) {
            if (i % perRow == 0) {
                row = Ui.row(context); row.setClipChildren(false);
                body.addView(row, Ui.lp(context, -1, -2, 12));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.rightMargin = Ui.dp(context, 14);
            row.addView(ShowcasePages.channelCard(context, matching.get(i), epg, actions), lp);
        }
        for (int i = matching.size() % perRow; i != 0 && i < perRow; i++) row.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1));
    }

    private static String whenLabel(SportsData.Event e) {
        boolean today = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date(e.start))
                .equals(new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date()));
        return new SimpleDateFormat(today ? "h:mm a" : "EEE h:mm a", Locale.getDefault()).format(new Date(e.start));
    }

    private static String shorten(String s, int max) { return s == null ? "" : s.length() > max ? s.substring(0, max) : s; }

    private static View eventCard(Context context, SportsData.Event e, ShowcasePages.Actions actions) {
        LinearLayout card = Ui.column(context);
        card.setPadding(Ui.dp(context, 14), Ui.dp(context, 12), Ui.dp(context, 14), Ui.dp(context, 10));
        Ui.focusCard(context, card, Ui.CARD);
        LinearLayout top = Ui.row(context);
        int color = e.live() ? Ui.LIVE : e.finished() ? Ui.MUTED : Ui.ACCENT;
        String label = e.live() ? "● " + shorten(e.statusText, 12) : e.finished() ? "FT" : whenLabel(e);
        top.addView(Ui.badge(context, label.toUpperCase(Locale.ROOT), color));
        TextView league = Ui.text(context, "  " + e.league, 12, Ui.MUTED);
        league.setSingleLine(true);
        top.addView(league, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(top, Ui.lp(context, -1, 24, 0));
        boolean scored = !e.state.equals("pre");
        card.addView(teamLine(context, e.homeShort.isEmpty() ? e.home : e.homeShort, scored ? e.homeScore : "", e.live()), Ui.lp(context, -1, 26, 8));
        card.addView(teamLine(context, e.awayShort.isEmpty() ? e.away : e.awayShort, scored ? e.awayScore : "", e.live()), Ui.lp(context, -1, 26, 0));
        LinearLayout bottom = Ui.row(context);
        String where = e.broadcasters.isEmpty() ? "Find channel" : android.text.TextUtils.join(" · ", e.broadcasters);
        TextView tv = Ui.text(context, where, 12, Ui.MUTED);
        tv.setSingleLine(true); tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bottom.addView(tv, new LinearLayout.LayoutParams(0, -2, 1));
        bottom.addView(Ui.icon(context, R.drawable.ic_play, 16, Ui.ACCENT));
        card.addView(bottom, Ui.lp(context, -1, 22, 8));
        card.setOnClickListener(v -> actions.whichChannel(e));
        return card;
    }

    private static View teamLine(Context context, String name, String score, boolean live) {
        LinearLayout row = Ui.row(context);
        TextView n = Ui.text(context, name, 15, Ui.TEXT); Ui.bold(n);
        n.setSingleLine(true); n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(n, new LinearLayout.LayoutParams(0, -2, 1));
        TextView sc = Ui.text(context, score, 16, live ? Ui.ACCENT : Ui.TEXT); Ui.bold(sc);
        row.addView(sc, new LinearLayout.LayoutParams(-2, -2));
        return row;
    }

    private static View scoreRow(Context context, SportsData.Event e, ShowcasePages.Actions actions) {
        LinearLayout row = Ui.row(context);
        row.setPadding(Ui.dp(context, 16), 0, Ui.dp(context, 16), 0);
        Ui.focusCard(context, row, Ui.CARD);
        int color = e.live() ? Ui.LIVE : e.finished() ? Ui.MUTED : Ui.ACCENT;
        TextView status = Ui.text(context, e.live() ? shorten(e.statusText, 10) : e.finished() ? "FT" : whenLabel(e), 14, color);
        Ui.bold(status);
        row.addView(status, new LinearLayout.LayoutParams(Ui.dp(context, 96), -2));
        TextView home = Ui.text(context, e.home, 15, Ui.TEXT); Ui.bold(home);
        home.setGravity(Gravity.END | Gravity.CENTER_VERTICAL); home.setSingleLine(true); home.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(home, new LinearLayout.LayoutParams(0, -2, 1));
        TextView score = Ui.text(context, e.state.equals("pre") ? "v" : e.homeScore + " : " + e.awayScore, 16, Ui.TEXT);
        Ui.bold(score); score.setGravity(Gravity.CENTER);
        score.setBackground(Ui.background(Ui.SOFT, Ui.dp(context, 8)));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(Ui.dp(context, 76), Ui.dp(context, 34));
        sp.leftMargin = Ui.dp(context, 12); sp.rightMargin = Ui.dp(context, 12);
        row.addView(score, sp);
        TextView away = Ui.text(context, e.away, 15, Ui.TEXT); Ui.bold(away);
        away.setSingleLine(true); away.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(away, new LinearLayout.LayoutParams(0, -2, 1));
        TextView tv = Ui.text(context, e.broadcasters.isEmpty() ? "Find channel" : e.broadcasters.get(0), 12, Ui.MUTED);
        tv.setGravity(Gravity.END | Gravity.CENTER_VERTICAL); tv.setSingleLine(true); tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(tv, new LinearLayout.LayoutParams(Ui.dp(context, 120), -2));
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(Ui.dp(context, 18), Ui.dp(context, 18));
        pp.leftMargin = Ui.dp(context, 10);
        row.addView(Ui.icon(context, R.drawable.ic_play, 18, Ui.ACCENT), pp);
        row.setOnClickListener(v -> actions.whichChannel(e));
        return row;
    }
}
