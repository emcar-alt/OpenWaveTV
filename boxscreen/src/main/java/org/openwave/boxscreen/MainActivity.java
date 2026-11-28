package org.openwave.boxscreen;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** One screen, driven by the remote: pick a size with left and right, apply it, then keep it or let it undo. */
public final class MainActivity extends Activity {
    private static final int KEEP_SECONDS = 15;
    private static final int SIDES = 0, TOP_BOTTOM = 1, RESOLUTION = 2, APPLY = 3, RESET = 4;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Screen screen;
    private Screen.Mode original;

    // the choice being made; only one of the three is ever away from zero
    private int sideBar, topBar, resolution;
    private final List<int[]> resolutions = new ArrayList<>();

    private boolean confirming;
    private boolean needsPermission;
    private int secondsLeft;
    private int focused = SIDES;
    private String message = "";
    private TextView countdown;

    private final Runnable count = new Runnable() {
        @Override public void run() {
            if (--secondsLeft <= 0) { undo(); return; }
            if (countdown != null) countdown.setText(countdownText());
            handler.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        needsPermission = !Screen.permitted(this);
        if (needsPermission) return;
        try {
            screen = new Screen();
            if (!Screen.undoUnconfirmed(this)) message = "An earlier change could not be undone. Choose Reset.";
            original = screen.original();
            resolutions.add(new int[]{original.width, original.height});
            for (int height : new int[]{900, 810, 720})
                if (height < original.height) resolutions.add(new int[]{original.width * height / original.height, height});
            readChoice();
        } catch (Exception e) {
            Log.e("BoxScreen", "Not supported", e);
            screen = null;
        }
    }

    @Override protected void onResume() {
        super.onResume();
        render(); // also picks up a permission granted while the app was in the background
        if (needsPermission && Screen.permitted(this)) recreate();
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        render(); // density may have changed
    }

    /** Leaving the app counts as "don't keep". */
    @Override protected void onStop() {
        super.onStop();
        if (confirming) undo();
    }

    private void readChoice() throws Exception {
        Screen.Mode now = screen.current();
        sideBar = topBar = resolution = 0;
        for (int i = 1; i < resolutions.size(); i++)
            if (resolutions.get(i)[0] == now.width && resolutions.get(i)[1] == now.height) { resolution = i; return; }
        if (now.height == original.height && now.width < original.width) sideBar = (original.width - now.width) / 2;
        else if (now.width == original.width && now.height < original.height) topBar = (original.height - now.height) / 2;
    }

    private Screen.Mode chosen() {
        if (resolution > 0) {
            int[] r = resolutions.get(resolution);
            return new Screen.Mode(r[0], r[1], Math.round(original.density * r[1] / (float) original.height));
        }
        return new Screen.Mode(original.width - 2 * sideBar, original.height - 2 * topBar, original.density);
    }

    // ------------------------------------------------------------------ actions

    private void change(int row, int direction) {
        if (row == SIDES) { sideBar = clamp(sideBar + direction * 4, original.width * 15 / 100); topBar = resolution = 0; }
        else if (row == TOP_BOTTOM) { topBar = clamp(topBar + direction * 3, original.height * 15 / 100); sideBar = resolution = 0; }
        else if (row == RESOLUTION) { resolution = clamp(resolution + direction, resolutions.size() - 1); sideBar = topBar = 0; }
        message = "";
        render();
    }

    private static int clamp(int value, int max) { return Math.max(0, Math.min(max, value)); }

    private void apply(Screen.Mode next) {
        try {
            if (next.sameAs(screen.current())) { message = "The screen is already this size."; render(); return; }
            screen.tryOut(this, next);
            confirming = true;
            secondsLeft = KEEP_SECONDS;
            message = "";
            handler.postDelayed(count, 1000);
        } catch (Exception e) {
            Log.e("BoxScreen", "Could not change the size", e);
            Screen.undoUnconfirmed(this);
            message = "The box refused this change.";
        }
        render();
    }

    private void keep() {
        endCountdown();
        Screen.keep(this);
        message = "Kept.";
        render();
    }

    private void undo() {
        endCountdown();
        message = Screen.undoUnconfirmed(this) ? "Put back the way it was." : "Could not undo. Choose Reset.";
        try { readChoice(); } catch (Exception e) { Log.e("BoxScreen", "Could not read the size", e); }
        render();
    }

    private void endCountdown() {
        confirming = false;
        countdown = null;
        handler.removeCallbacks(count);
        focused = APPLY;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (screen == null) return super.dispatchKeyEvent(event);
        int code = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (confirming && code == KeyEvent.KEYCODE_BACK) { if (!down) undo(); return true; }
        if (!confirming && focused <= RESOLUTION && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            if (down) change(focused, code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    // ------------------------------------------------------------------ drawing

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private TextView text(String value, int sp, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER);
        return view;
    }

    private static GradientDrawable box(int fill, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(radius);
        return shape;
    }

    private View button(LinearLayout parent, int id, String label, Runnable action) {
        TextView view = text(label, 16, Color.WHITE);
        view.setId(100 + id);
        view.setFocusable(true);
        view.setClickable(true);
        view.setBackground(box(0xFF2C2C2E, dp(10)));
        view.setOnFocusChangeListener((v, has) -> {
            view.setBackground(box(has ? Color.WHITE : 0xFF2C2C2E, dp(10)));
            view.setTextColor(has ? Color.BLACK : Color.WHITE);
            if (has && !confirming) focused = id;
        });
        view.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(42));
        params.topMargin = dp(8);
        parent.addView(view, params);
        return view;
    }

    private String countdownText() { return "Going back in " + secondsLeft + " seconds unless you keep it."; }

    private void render() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF101012);
        // a line along the very edge: if all four sides show, nothing is being cut off
        View edge = new View(this);
        GradientDrawable line = new GradientDrawable();
        line.setStroke(dp(2), 0xFF4DA3FF);
        edge.setBackground(line);
        root.addView(edge, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        root.addView(column, new FrameLayout.LayoutParams(dp(520), -2, Gravity.CENTER));
        column.addView(text(confirming ? "Keep this screen size?" : "Screen size", 26, Color.WHITE));

        if (!Screen.permitted(this)) {
            column.addView(text("One-time setup is needed. With the box connected to a computer through adb, run:\n\n"
                    + "adb shell pm grant " + getPackageName() + " android.permission.WRITE_SECURE_SETTINGS\n\n"
                    + "Then open this app again.", 15, 0xFFD0D0D4));
        } else if (screen == null) {
            column.addView(text("This box does not let the app change the screen size.", 15, 0xFFD0D0D4));
        } else if (confirming) {
            countdown = text(countdownText(), 15, 0xFFD0D0D4);
            column.addView(countdown);
            // Undo has focus, so a blind press of OK is safe
            View undoButton = button(column, APPLY, "Undo", this::undo);
            button(column, RESET, "Keep", this::keep);
            undoButton.requestFocus();
        } else {
            column.addView(text("Press left or right to choose, then Apply. One kind of change at a time.", 14, 0xFF98989E));
            int wanted = focused; // adding views moves focus around
            View[] rows = new View[5];
            rows[SIDES] = button(column, SIDES, "Bars left and right:   ‹ " + sideBar + " px ›", () -> { });
            rows[TOP_BOTTOM] = button(column, TOP_BOTTOM, "Bars top and bottom:   ‹ " + topBar + " px ›", () -> { });
            int[] r = resolutions.get(resolution);
            rows[RESOLUTION] = button(column, RESOLUTION, "Resolution:   ‹ " + r[0] + " x " + r[1] + (resolution == 0 ? " (box default)" : "") + " ›", () -> { });
            rows[APPLY] = button(column, APPLY, "Apply", () -> apply(chosen()));
            rows[RESET] = button(column, RESET, "Reset to the box default", () -> {
                sideBar = topBar = resolution = 0;
                apply(original);
            });
            column.addView(text(message, 14, 0xFF4DA3FF));
            setContentView(root);
            rows[wanted].requestFocus();
            focused = wanted;
            return;
        }
        setContentView(root);
        if (confirming) root.findViewById(100 + APPLY).requestFocus();
    }
}
