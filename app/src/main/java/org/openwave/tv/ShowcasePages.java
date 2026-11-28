package org.openwave.tv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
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
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class ShowcasePages {
    public interface Actions {
        void play(Channel channel);
        /** Hold OK on a title: download, favourite. */
        void options(Channel channel);
        void navigate(String page);
        void whichChannel(SportsData.Event event);
        void sportsTab(String tab);
    }
    private ShowcasePages() { }

    public static View home(Context context, Library library, EpgStore epg, Actions actions) {
        List<Channel> all = library.allChannels();
        List<Channel> live = pick(all, "live", 12);
        List<Channel> movies = pick(all, "movie", 12);
        List<Channel> sports = sportsChannels(all, 12);
        Channel feature = !sports.isEmpty() ? sports.get(0) : !live.isEmpty() ? live.get(0) : null;
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true); scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = Ui.column(context);
        body.setPadding(Ui.dp(context, 48), 0, Ui.dp(context, 48), Ui.dp(context, 40));
        body.setClipToPadding(false); body.setClipChildren(false);
        scroll.addView(body);
        String eyebrow = feature == null ? "OPEN SOURCE · YOUR CONTENT" : "LIVE NOW · ON YOUR PLAYLIST";
        String title = feature == null ? "Everything you watch,\nin one place." : feature.name;
        String summary = feature == null ? "Add an M3U or Xtream playlist to fill your guide, search, and watchlist." :
                (epg.current(feature) == null ? feature.group : epg.current(feature).title + " · " + feature.group);
        body.addView(hero(context, eyebrow, title, summary,
                feature == null ? "Add a playlist" : "▶  Watch",
                feature == null ? () -> actions.navigate("Playlists") : () -> actions.play(feature),
                "Browse TV", () -> actions.navigate("TV"), Ui.ACCENT, 0),
                bleed(context, .62f));
        List<Channel> recentMovies = new ArrayList<>(), recentLive = new ArrayList<>();
        for (Channel c : library.recentChannels()) {
            if (c.kind.equals("live") && recentLive.size() < 12) recentLive.add(c);
            else if ((c.kind.equals("movie") || c.kind.equals("episode")) && recentMovies.size() < 12) recentMovies.add(c);
        }
        addRail(context, body, "Continue watching", "Movies and series", recentMovies, epg, actions, true);
        addRail(context, body, "Recently watched channels", "Pick up live TV", recentLive, epg, actions, false);
        addRail(context, body, "Live channels", "Your playlists", live, epg, actions, false);
        addRail(context, body, "Sports on your channels", "Live and upcoming", sports, epg, actions, false);
        addRail(context, body, "Movies", "Ready to watch", movies, epg, actions, true);
        if (all.isEmpty()) {
            TextView empty = Ui.text(context, "No channels are bundled. Add your own playlist to start watching.", 17, Ui.MUTED);
            body.addView(empty, Ui.lp(context, -1, 58, 20));
        }
        return scroll;
    }

    /** Hero that spans the full width of the screen, past the body's side padding. */
    private static LinearLayout.LayoutParams bleed(Context context, float fraction) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, Math.round(context.getResources().getDisplayMetrics().heightPixels * fraction));
        p.leftMargin = -Ui.dp(context, 48); p.rightMargin = -Ui.dp(context, 48);
        return p;
    }

    private static FrameLayout hero(Context context, String eyebrow, String heading, String subtitle,
                                    String primary, Runnable primaryAction, String secondary, Runnable secondaryAction, int accent, int image) {
        FrameLayout hero = new FrameLayout(context);
        hero.setBackgroundColor(0xff101820);
        hero.addView(ArtView.variant(context, image), new FrameLayout.LayoutParams(-1, -1));
        View fade = new View(context);
        fade.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x8c0c0c0e, 0x400c0c0e, 0x000c0c0e, 0x000c0c0e}));
        hero.addView(fade, new FrameLayout.LayoutParams(-1, -1));
        View bottom = new View(context);
        bottom.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x000c0c0e, 0xff0c0c0e}));
        hero.addView(bottom, new FrameLayout.LayoutParams(-1, Ui.dp(context, 90), Gravity.BOTTOM));
        LinearLayout content = Ui.column(context);
        content.setPadding(Ui.dp(context, 48), Ui.dp(context, 76), Ui.dp(context, 48), Ui.dp(context, 40));
        content.setGravity(Gravity.BOTTOM);
        hero.addView(content, new FrameLayout.LayoutParams(-1, -1));
        TextView chip = Ui.badge(context, eyebrow, accent);
        content.addView(chip, new LinearLayout.LayoutParams(-2, -2));
        TextView title = Ui.text(context, heading, 34, Ui.TEXT);
        Ui.bold(title); title.setMaxLines(2); title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setGravity(Gravity.BOTTOM);
        content.addView(title, Ui.lp(context, 520, -2, 12));
        TextView summary = Ui.text(context, subtitle, 15, 0xffc3cad4);
        summary.setMaxLines(2); summary.setGravity(Gravity.TOP);
        content.addView(summary, Ui.lp(context, 520, -2, 8));
        LinearLayout buttons = Ui.row(context);
        Button watch = Ui.pill(context, primary, true);
        watch.setOnClickListener(v -> primaryAction.run());
        buttons.addView(watch, Ui.lp(context, -2, 46, 0));
        Button other = Ui.button(context, secondary);
        other.setOnClickListener(v -> secondaryAction.run());
        LinearLayout.LayoutParams op = Ui.lp(context, -2, 46, 0); op.leftMargin = Ui.dp(context, 12);
        buttons.addView(other, op);
        content.addView(buttons, Ui.lp(context, -1, 46, 18));
        return hero;
    }

    static void addRail(Context context, LinearLayout body, String title, String hint,
                        List<Channel> channels, EpgStore epg, Actions actions, boolean poster) {
        if (channels.isEmpty()) return;
        LinearLayout heading = Ui.row(context);
        TextView label = Ui.text(context, title, 20, Ui.TEXT); Ui.bold(label);
        heading.addView(label, new LinearLayout.LayoutParams(-2, -2));
        TextView sub = Ui.text(context, "   " + hint, 12, Ui.MUTED);
        heading.addView(sub, new LinearLayout.LayoutParams(-2, -2));
        body.addView(heading, Ui.lp(context, -1, 28, 24));
        HorizontalScrollView scroller = new HorizontalScrollView(context);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setClipToPadding(false); scroller.setClipChildren(false);
        scroller.setPadding(Ui.dp(context, 6), Ui.dp(context, 16), Ui.dp(context, 6), Ui.dp(context, 16));
        LinearLayout cards = Ui.row(context);
        cards.setGravity(Gravity.TOP); cards.setClipChildren(false);
        scroller.addView(cards);
        for (Channel channel : channels) {
            View card = poster ? posterCard(context, channel, actions) : channelCard(context, channel, epg, actions);
            LinearLayout.LayoutParams cp = Ui.lp(context, poster ? 150 : 224, -2, 0);
            cp.rightMargin = Ui.dp(context, 18);
            cards.addView(card, cp);
        }
        body.addView(scroller, Ui.lp(context, -1, -2, 0));
    }

    private static int tint(String key) {
        int[] tones = {0xff3A4F5C, 0xff4B3F58, 0xff3F5A4A, 0xff5C4838, 0xff374662, 0xff5A3F47};
        return tones[Math.abs(key.hashCode()) % tones.length];
    }

    static View channelCard(Context context, Channel channel, EpgStore epg, Actions actions) {
        LinearLayout card = Ui.column(context);
        FrameLayout art = Ui.art(context, tint(channel.name));
        art.addView(Ui.circleLogo(context, channel.name, channel.logo, 76), new FrameLayout.LayoutParams(Ui.dp(context, 76), Ui.dp(context, 76), Gravity.CENTER));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        bp.setMargins(Ui.dp(context, 10), Ui.dp(context, 10), 0, 0);
        art.addView(Ui.badge(context, "LIVE", Ui.LIVE), bp);
        card.addView(art, Ui.lp(context, -1, 126, 0));
        TextView name = Ui.text(context, channel.name, 14, Ui.TEXT); Ui.bold(name);
        name.setSingleLine(true); name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(name, Ui.lp(context, -1, 22, 8));
        Programme current = epg.current(channel);
        TextView now = Ui.text(context, current == null ? channel.group : current.title, 12, Ui.MUTED);
        now.setSingleLine(true); now.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(now, Ui.lp(context, -1, 18, 1));
        if (current != null) {
            float f = (System.currentTimeMillis() - current.start) / (float) Math.max(1, current.stop - current.start);
            card.addView(Ui.progress(context, f), Ui.lp(context, -1, 3, 6));
        }
        Ui.tileFocus(context, card, art);
        card.setOnClickListener(v -> actions.play(channel));
        card.setOnLongClickListener(v -> { actions.options(channel); return true; });
        return card;
    }

    private static View posterCard(Context context, Channel channel, Actions actions) {
        LinearLayout card = Ui.column(context);
        FrameLayout art = Ui.art(context, tint(channel.name));
        TextView fallback = Ui.text(context, channel.name, 13, Ui.MUTED);
        fallback.setGravity(Gravity.CENTER); fallback.setMaxLines(4);
        fallback.setPadding(Ui.dp(context, 10), 0, Ui.dp(context, 10), 0);
        art.addView(fallback, new FrameLayout.LayoutParams(-1, -1));
        ImageView poster = new ImageView(context);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        ImageLoader.into(poster, channel.logo);
        art.addView(poster, new FrameLayout.LayoutParams(-1, -1));
        card.addView(art, Ui.lp(context, -1, 225, 0));
        TextView label = Ui.text(context, channel.name, 13, Ui.TEXT);
        Ui.bold(label); label.setMaxLines(2); label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        label.setGravity(Gravity.TOP);
        card.addView(label, Ui.lp(context, -1, 38, 8));
        Ui.tileFocus(context, card, art);
        card.setOnClickListener(v -> actions.play(channel));
        card.setOnLongClickListener(v -> { actions.options(channel); return true; });
        return card;
    }

    private static List<Channel> pick(List<Channel> all, String kind, int limit) {
        List<Channel> result = new ArrayList<>();
        for (Channel c : all) if (c.kind.equals(kind)) { result.add(c); if (result.size() == limit) break; }
        return result;
    }
    static List<Channel> sportsChannels(List<Channel> all, int limit) {
        List<Channel> result = new ArrayList<>();
        for (Channel c : all) {
            if (!c.kind.equals("live")) continue;
            String text = (c.name + " " + c.group).toLowerCase(Locale.ROOT);
            if (text.contains("sport") || text.contains("espn") || text.contains("football") || text.contains("soccer") ||
                    text.contains("nba") || text.contains("nfl") || text.contains("f1") || text.contains("racing") ||
                    text.contains("arena") || text.contains("cricket") || text.contains("tennis")) {
                result.add(c); if (result.size() == limit) break;
            }
        }
        return result;
    }

    private static final class HeroPattern extends View {
        private final Paint paint = new Paint(3);
        private final int accent;
        HeroPattern(Context context, int accent) { super(context); this.accent = accent; }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            paint.setShader(new RadialGradient(w * .82f, h * .43f, w * .42f,
                    new int[]{(accent & 0x00ffffff) | 0x66000000, 0x00000000}, null, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(Ui.dp(getContext(), 2));
            paint.setColor((accent & 0x00ffffff) | 0x22000000);
            for (int i = 0; i < 4; i++) {
                Path path = new Path();
                path.moveTo(w * .52f, h * (.15f + i * .15f));
                path.cubicTo(w * .7f, h * (.05f + i * .15f), w * .82f, h * (.94f - i * .1f), w, h * (.4f + i * .12f));
                canvas.drawPath(path, paint);
            }
            paint.setStyle(Paint.Style.FILL);
        }
    }
}
