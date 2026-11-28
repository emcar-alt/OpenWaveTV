package org.openwave.tv;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Design tokens and small view factories shared by every screen. */
public final class Ui {
    public static final int BG = Color.rgb(12, 12, 14);
    public static final int PANEL = Color.rgb(18, 18, 20);
    public static final int CARD = Color.rgb(28, 28, 30);
    public static final int SOFT = Color.rgb(44, 44, 46);
    public static final int LINE = Color.rgb(58, 58, 60);
    public static final int ACCENT = Color.rgb(245, 245, 247);
    public static final int TEXT = Color.rgb(245, 245, 247);
    public static final int MUTED = Color.rgb(161, 161, 166);
    public static final int GLASS = 0x29FFFFFF;
    public static final int GOLD = Color.rgb(224, 193, 130);
    public static final int LIVE = Color.rgb(255, 87, 87);
    private Ui() { }

    public static int dp(Context c, int value) { return (int) (value * c.getResources().getDisplayMetrics().density + 0.5f); }

    public static GradientDrawable background(int color, int radius) {
        GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(radius); return d;
    }

    public static GradientDrawable focusBackground(Context c, boolean focused, int color) {
        GradientDrawable d = background(color, dp(c, 14));
        if (focused) d.setStroke(dp(c, 3), TEXT);
        return d;
    }

    /** Card that lifts and gets a white ring when focused with the D-pad. */
    public static void focusCard(Context c, View view, int color) {
        view.setBackground(focusBackground(c, false, color));
        view.setFocusable(true);
        view.setClickable(true);
        view.setOnFocusChangeListener((v, focused) -> {
            v.setBackground(focusBackground(c, focused, color));
            v.animate().scaleX(focused ? 1.04f : 1f).scaleY(focused ? 1.04f : 1f).setDuration(140).start();
            v.setElevation(focused ? dp(c, 8) : 0);
        });
    }

    /** Transparent rounded ring drawn over the selected list row. */
    public static GradientDrawable selectorRing(Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(c, 14)); d.setColor(Color.TRANSPARENT); d.setStroke(dp(c, 3), TEXT);
        return d;
    }

    /** Artwork frame: rounded, clips its children, ring shown while the tile has focus. */
    public static FrameLayout art(Context c, int fill) {
        FrameLayout f = new FrameLayout(c);
        f.setBackground(background(fill, dp(c, 12)));
        f.setClipToOutline(true);
        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(dp(c, 12)); ring.setColor(Color.TRANSPARENT);
        f.setForeground(ring);
        f.setTag(R.id.rail_icon, ring);
        return f;
    }

    /** Apple TV style tile: the whole tile lifts and the artwork gets a white ring on focus. */
    public static void tileFocus(Context c, View card, FrameLayout art) {
        GradientDrawable ring = (GradientDrawable) art.getTag(R.id.rail_icon);
        card.setFocusable(true); card.setClickable(true);
        card.setOnFocusChangeListener((v, focused) -> {
            ring.setStroke(focused ? dp(c, 3) : 0, TEXT);
            art.invalidate();
            v.animate().scaleX(focused ? 1.06f : 1f).scaleY(focused ? 1.06f : 1f).setDuration(90).start();
        });
    }

    private static String initials(String name) {
        StringBuilder sb = new StringBuilder();
        for (String w : name.split("[^A-Za-z0-9]+")) {
            if (w.isEmpty()) continue;
            sb.append(Character.toUpperCase(w.charAt(0)));
            if (sb.length() == 2) break;
        }
        return sb.length() == 0 ? "?" : sb.toString();
    }

    /** Round logo on a plain tinted disc; initials show when the channel has no artwork. */
    public static FrameLayout circleLogo(Context c, String name, String logoUrl, int sizeDp) {
        FrameLayout f = new FrameLayout(c);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL); d.setColor(0x2EFFFFFF);
        f.setBackground(d); f.setClipToOutline(true);
        boolean hasLogo = logoUrl != null && logoUrl.startsWith("http");
        if (!hasLogo) {
            TextView t = text(c, initials(name), Math.max(12, sizeDp / 3), TEXT);
            bold(t); t.setGravity(Gravity.CENTER);
            f.addView(t, new FrameLayout.LayoutParams(-1, -1));
        } else {
            ImageView img = new ImageView(c);
            img.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int pad = dp(c, Math.max(4, sizeDp / 7));
            img.setPadding(pad, pad, pad, pad);
            ImageLoader.into(img, logoUrl);
            f.addView(img, new FrameLayout.LayoutParams(-1, -1));
        }
        return f;
    }

    public static TextView text(Context c, String value, int size, int color) {
        TextView t = new TextView(c); t.setText(value); t.setTextSize(size); t.setTextColor(color);
        t.setGravity(Gravity.CENTER_VERTICAL); t.setIncludeFontPadding(false); return t;
    }

    public static ImageView icon(Context c, int res, int sizeDp, int tint) {
        ImageView v = new ImageView(c);
        v.setImageResource(res);
        v.setColorFilter(tint, PorterDuff.Mode.SRC_IN);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int p = dp(c, sizeDp);
        v.setLayoutParams(new LinearLayout.LayoutParams(p, p));
        return v;
    }

    /** Rail destination: icon in a rounded tile. Selected = accent icon + tint, focused = white tile. */
    public static FrameLayout railItem(Context c, int iconRes, String label) {
        FrameLayout f = new FrameLayout(c);
        ImageView icon = new ImageView(c);
        icon.setImageResource(iconRes);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = dp(c, 10);
        icon.setPadding(pad, pad, pad, pad);
        f.addView(icon, new FrameLayout.LayoutParams(-1, -1));
        f.setFocusable(true); f.setClickable(true);
        f.setContentDescription(label);
        f.setTag(R.id.rail_icon, icon);
        railState(c, f, false, false);
        f.setOnFocusChangeListener((v, focused) -> railState(c, f, Boolean.TRUE.equals(f.getTag(R.id.rail_selected)), focused));
        return f;
    }

    public static void railState(Context c, FrameLayout f, boolean selected, boolean focused) {
        f.setTag(R.id.rail_selected, selected);
        ImageView icon = (ImageView) f.getTag(R.id.rail_icon);
        int bg = focused ? TEXT : selected ? GLASS : Color.TRANSPARENT;
        f.setBackground(background(bg, dp(c, 12)));
        icon.setColorFilter(focused ? BG : selected ? ACCENT : MUTED, PorterDuff.Mode.SRC_IN);
    }

    /** Pill-shaped button. primary = filled accent. */
    public static Button button(Context c, String label) { return pill(c, label, false); }

    public static Button pill(Context c, String label, boolean primary) {
        Button b = new Button(c);
        b.setText(label); b.setTextSize(15); b.setAllCaps(false);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setStateListAnimator(null); b.setMinHeight(0); b.setMinimumHeight(0); b.setMinWidth(0); b.setMinimumWidth(0);
        b.setPadding(dp(c, 20), dp(c, 8), dp(c, 20), dp(c, 8));
        applyPill(c, b, primary, false);
        b.setOnFocusChangeListener((v, focused) -> {
            applyPill(c, b, primary, focused);
            v.animate().scaleX(focused ? 1.05f : 1f).scaleY(focused ? 1.05f : 1f).setDuration(120).start();
        });
        return b;
    }

    private static void applyPill(Context c, Button b, boolean primary, boolean focused) {
        int bg = focused || primary ? TEXT : GLASS;
        b.setBackground(background(bg, dp(c, 40)));
        b.setTextColor(focused || primary ? BG : TEXT);
    }

    /** Filter chip for category rows. */
    public static Button chip(Context c, String label, boolean selected) {
        Button b = pill(c, label, false);
        b.setTextSize(13);
        b.setPadding(dp(c, 16), dp(c, 6), dp(c, 16), dp(c, 6));
        setChipSelected(c, b, selected);
        b.setOnFocusChangeListener((v, focused) -> {
            boolean sel = Boolean.TRUE.equals(b.getTag(R.id.rail_selected));
            setChipSelected(c, b, sel);
            if (focused) { GradientDrawable d = background(sel ? TEXT : GLASS, dp(c, 40)); d.setStroke(dp(c, 3), TEXT); b.setBackground(d); }
            v.animate().scaleX(focused ? 1.05f : 1f).scaleY(focused ? 1.05f : 1f).setDuration(120).start();
        });
        return b;
    }

    public static void setChipSelected(Context c, Button b, boolean selected) {
        b.setTag(R.id.rail_selected, selected);
        b.setBackground(background(selected ? TEXT : GLASS, dp(c, 40)));
        b.setTextColor(selected ? BG : TEXT);
    }

    public static TextView badge(Context c, String label, int color) {
        TextView t = text(c, label, 10, color);
        t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        t.setLetterSpacing(0.08f);
        t.setPadding(dp(c, 8), dp(c, 3), dp(c, 8), dp(c, 3));
        t.setBackground(background(Color.argb(40, Color.red(color), Color.green(color), Color.blue(color)), dp(c, 6)));
        return t;
    }

    /** Thin horizontal progress bar (0..1). */
    public static View progress(Context c, float fraction) {
        FrameLayout track = new FrameLayout(c);
        track.setBackground(background(0x33FFFFFF, dp(c, 3)));
        View fill = new View(c);
        fill.setBackground(background(ACCENT, dp(c, 3)));
        track.addView(fill, new FrameLayout.LayoutParams(0, -1));
        track.post(() -> {
            FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) fill.getLayoutParams();
            p.width = Math.round(track.getWidth() * Math.max(0f, Math.min(1f, fraction)));
            fill.setLayoutParams(p);
        });
        return track;
    }

    public static EditText input(Context c, String hint) {
        EditText e = new EditText(c);
        e.setSingleLine(true); e.setHint(hint); e.setTextColor(TEXT); e.setHintTextColor(MUTED);
        e.setTextSize(16); e.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
        e.setBackground(background(0x24FFFFFF, dp(c, 12)));
        e.setOnFocusChangeListener((v, focused) -> {
            GradientDrawable d = background(0x24FFFFFF, dp(c, 12));
            d.setStroke(dp(c, 3), focused ? TEXT : Color.TRANSPARENT);
            v.setBackground(d);
        });
        return e;
    }

    public static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.VERTICAL); return l;
    }
    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); return l;
    }
    public static void bold(TextView t) { t.setTypeface(Typeface.DEFAULT, Typeface.BOLD); }
    public static LinearLayout.LayoutParams lp(Context c, int w, int h, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w < 0 ? w : dp(c, w), h < 0 ? h : dp(c, h));
        p.topMargin = dp(c, top); return p;
    }
}
