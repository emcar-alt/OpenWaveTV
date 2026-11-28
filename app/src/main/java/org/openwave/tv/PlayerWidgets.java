package org.openwave.tv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/** Custom views for the player overlay. */
final class PlayerWidgets {
    private PlayerWidgets() { }

    /** Scrub bar: played (accent), buffered (translucent white), the rest dim, with gaps at chapters. */
    static final class ScrubBar extends View {
        long duration, position, buffered, scrub = -1;
        boolean live;
        final List<Long> chapters = new ArrayList<>();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        ScrubBar(Context context) {
            super(context);
            setFocusable(true);
        }

        void set(long position, long buffered, long duration, boolean live) {
            this.position = position; this.buffered = buffered; this.duration = duration; this.live = live;
            invalidate();
        }
        void setScrub(long scrub) { this.scrub = scrub; invalidate(); }

        float fraction(long ms) { return duration <= 0 ? 0 : Math.max(0f, Math.min(1f, ms / (float) duration)); }
        float headX() { return getPaddingLeft() + fraction(scrub >= 0 ? scrub : position) * (getWidth() - getPaddingLeft() - getPaddingRight()); }

        @Override protected void onFocusChanged(boolean gainFocus, int direction, android.graphics.Rect previouslyFocusedRect) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float left = getPaddingLeft(), right = getWidth() - getPaddingRight();
            float w = right - left, cy = getHeight() / 2f;
            float density = getResources().getDisplayMetrics().density;
            float barH = (isFocused() ? 7 : 4) * density;
            rect.set(left, cy - barH / 2, right, cy + barH / 2);
            paint.setColor(0x33FFFFFF);
            canvas.drawRoundRect(rect, barH / 2, barH / 2, paint);
            if (live) {
                paint.setColor(Ui.LIVE);
                canvas.drawRoundRect(rect, barH / 2, barH / 2, paint);
                return;
            }
            rect.set(left, cy - barH / 2, left + fraction(buffered) * w, cy + barH / 2);
            paint.setColor(0x80FFFFFF);
            canvas.drawRoundRect(rect, barH / 2, barH / 2, paint);
            long shown = scrub >= 0 ? scrub : position;
            rect.set(left, cy - barH / 2, left + fraction(shown) * w, cy + barH / 2);
            paint.setColor(Ui.TEXT);
            canvas.drawRoundRect(rect, barH / 2, barH / 2, paint);
            paint.setColor(0xFF0C0C0E);
            for (long c : chapters) {
                if (c <= 0 || c >= duration) continue;
                float x = left + fraction(c) * w;
                canvas.drawRect(x - 1.5f * density, cy - barH / 2, x + 1.5f * density, cy + barH / 2, paint);
            }
            paint.setColor(Ui.TEXT);
            canvas.drawCircle(left + fraction(shown) * w, cy, (isFocused() ? 10 : 6) * density, paint);
        }
    }

    /** Countdown ring for the next-episode card. */
    static final class CountdownRing extends View {
        float fraction = 1f;
        String label = "";
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        CountdownRing(Context context) { super(context); }

        void set(float fraction, String label) { this.fraction = fraction; this.label = label; invalidate(); }

        @Override protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            float stroke = 4 * d, inset = stroke;
            rect.set(inset, inset, getWidth() - inset, getHeight() - inset);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(stroke);
            paint.setColor(0x33FFFFFF);
            canvas.drawArc(rect, 0, 360, false, paint);
            paint.setColor(Ui.TEXT); paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawArc(rect, -90, 360 * Math.max(0f, Math.min(1f, fraction)), false, paint);
            paint.setStyle(Paint.Style.FILL); paint.setTextAlign(Paint.Align.CENTER); paint.setTextSize(18 * d);
            paint.setFakeBoldText(true);
            canvas.drawText(label, getWidth() / 2f, getHeight() / 2f + 6 * d, paint);
            paint.setFakeBoldText(false);
        }
    }
}
