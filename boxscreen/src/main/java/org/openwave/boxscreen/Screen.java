package org.openwave.boxscreen;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Point;
import android.os.IBinder;
import android.os.Process;
import android.util.Log;

/**
 * The system-wide screen size, through the window manager's hidden interface (the one "adb shell wm"
 * uses). Android only lets apps that target 8.1 or older call it, which is why this app targets 8.0,
 * and only with WRITE_SECURE_SETTINGS.
 */
final class Screen {
    private static final int DISPLAY = 0;

    /** A size in pixels and a density. */
    static final class Mode {
        final int width, height, density;
        Mode(int width, int height, int density) { this.width = width; this.height = height; this.density = density; }
        boolean sameAs(Mode o) { return width == o.width && height == o.height && density == o.density; }
    }

    private final Object wm;
    private final Class<?> type;

    Screen() throws Exception {
        IBinder binder = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "window");
        wm = Class.forName("android.view.IWindowManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, binder);
        type = Class.forName("android.view.IWindowManager");
    }

    static boolean permitted(Context context) {
        return context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED;
    }

    /** The box's own size and density. */
    Mode original() throws Exception { return read("getInitialDisplaySize", "getInitialDisplayDensity"); }

    /** What is in use now. */
    Mode current() throws Exception { return read("getBaseDisplaySize", "getBaseDisplayDensity"); }

    private Mode read(String sizeMethod, String densityMethod) throws Exception {
        Point size = new Point();
        type.getMethod(sizeMethod, int.class, Point.class).invoke(wm, DISPLAY, size);
        int density = (Integer) type.getMethod(densityMethod, int.class).invoke(wm, DISPLAY);
        return new Mode(size.x, size.y, density);
    }

    void set(Mode mode) throws Exception {
        Mode original = original();
        if (mode.width == original.width && mode.height == original.height)
            type.getMethod("clearForcedDisplaySize", int.class).invoke(wm, DISPLAY);
        else
            type.getMethod("setForcedDisplaySize", int.class, int.class, int.class).invoke(wm, DISPLAY, mode.width, mode.height);
        int user = Process.myUid() / 100000;
        if (mode.density == original.density)
            type.getMethod("clearForcedDisplayDensityForUser", int.class, int.class).invoke(wm, DISPLAY, user);
        else
            type.getMethod("setForcedDisplayDensityForUser", int.class, int.class, int.class).invoke(wm, DISPLAY, mode.density, user);
    }

    // ---- a change that is waiting for "Keep" is written down first, so it can always be undone

    private static SharedPreferences prefs(Context context) { return context.getSharedPreferences("screen", Context.MODE_PRIVATE); }

    void tryOut(Context context, Mode next) throws Exception {
        Mode before = current();
        if (!prefs(context).edit().putInt("width", before.width).putInt("height", before.height).putInt("density", before.density).commit())
            throw new IllegalStateException("Could not save the current size");
        set(next);
    }

    static void keep(Context context) { prefs(context).edit().clear().commit(); }

    /** Returns false only if there was something to undo and it failed. */
    static boolean undoUnconfirmed(Context context) {
        SharedPreferences saved = prefs(context);
        if (!saved.contains("width")) return true;
        try {
            new Screen().set(new Mode(saved.getInt("width", 0), saved.getInt("height", 0), saved.getInt("density", 0)));
            keep(context);
            return true;
        } catch (Exception e) {
            Log.e("BoxScreen", "Could not undo", e);
            return false;
        }
    }
}
