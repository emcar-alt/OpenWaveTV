package org.openwave.tv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Flat illustrated backdrop: a muted sun over dark hills on a plain slate ground. */
public final class ArtView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path hill = new Path();
    private final int ground, sun, far, near;

    public ArtView(Context context, int ground, int sun, int far, int near) {
        super(context);
        this.ground = ground; this.sun = sun; this.far = far; this.near = near;
    }

    /** 0 = home (slate and tan), 1 = sports (deep green-grey), 2 = loading screen. */
    public static ArtView variant(Context context, int kind) {
        if (kind == 1) return new ArtView(context, 0xFF1B2A2D, 0xFFD6CFBB, 0xFF152225, 0xFF0F1819);
        return new ArtView(context, 0xFF1E2830, 0xFFC4A46F, 0xFF18222A, 0xFF121A20);
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        canvas.drawColor(ground);
        paint.setColor(sun);
        canvas.drawCircle(w * 0.78f, h * 0.5f, Math.min(w, h) * 0.17f, paint);
        paint.setColor(far);
        hill.reset();
        hill.moveTo(0, h * 0.78f);
        hill.cubicTo(w * 0.22f, h * 0.58f, w * 0.42f, h * 0.86f, w * 0.62f, h * 0.68f);
        hill.cubicTo(w * 0.80f, h * 0.52f, w * 0.92f, h * 0.70f, w, h * 0.62f);
        hill.lineTo(w, h); hill.lineTo(0, h); hill.close();
        canvas.drawPath(hill, paint);
        paint.setColor(near);
        hill.reset();
        hill.moveTo(0, h * 0.90f);
        hill.cubicTo(w * 0.25f, h * 0.76f, w * 0.5f, h * 0.98f, w * 0.75f, h * 0.84f);
        hill.cubicTo(w * 0.88f, h * 0.77f, w * 0.95f, h * 0.84f, w, h * 0.82f);
        hill.lineTo(w, h); hill.lineTo(0, h); hill.close();
        canvas.drawPath(hill, paint);
    }
}
