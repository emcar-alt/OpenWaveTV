package org.openwave.tv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.widget.ImageView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Small image loader for posters and logos. Newest requests run first and requests for views that
 * have since been recycled are dropped, so holding the D-pad in a long grid doesn't queue up work.
 */
public final class ImageLoader {
    private static final int TARGET_PX = 380;
    private static final BlockingQueue<Runnable> NEWEST_FIRST = new LinkedBlockingDeque<Runnable>() {
        @Override public boolean offer(Runnable r) { return super.offerFirst(r); }
    };
    private static final ThreadPoolExecutor io = new ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS, NEWEST_FIRST);
    private static final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(32 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount() / 1024; }
    };
    private static File diskDir;
    private static final long DISK_LIMIT = 120L * 1024 * 1024;
    private ImageLoader() { }

    /** Call once at startup: posters and logos are kept on disk so they appear instantly next time. */
    public static void init(Context context) {
        File dir = new File(context.getCacheDir(), "img");
        if (dir.isDirectory() || dir.mkdirs()) diskDir = dir;
        new Thread(ImageLoader::trimDisk, "img-trim").start();
    }

    private static File diskFile(String url) {
        return diskDir == null ? null : new File(diskDir, Integer.toHexString(url.hashCode()) + "_" + url.length());
    }

    private static void trimDisk() {
        File[] files = diskDir == null ? null : diskDir.listFiles();
        if (files == null) return;
        long total = 0;
        for (File f : files) total += f.length();
        if (total <= DISK_LIMIT) return;
        java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File f : files) { if (total <= DISK_LIMIT * 3 / 4) break; total -= f.length(); f.delete(); }
    }

    public static void into(ImageView view, String url) {
        view.setTag(url);
        view.setImageDrawable(null);
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return;
        Bitmap cached = cache.get(url);
        if (cached != null) { view.setImageBitmap(cached); return; }
        io.execute(() -> {
            if (!url.equals(view.getTag())) return;
            HttpURLConnection connection = null;
            try {
                File onDisk = diskFile(url);
                if (onDisk != null && onDisk.isFile()) {
                    byte[] data = java.nio.file.Files.readAllBytes(onDisk.toPath());
                    onDisk.setLastModified(System.currentTimeMillis());
                    if (show(view, url, data)) return;
                }
                connection = (HttpURLConnection) new URL(url).openConnection();
                connection.setConnectTimeout(8000); connection.setReadTimeout(8000);
                connection.setRequestProperty("User-Agent", "OpenWaveTV/0.1");
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (InputStream in = connection.getInputStream()) {
                    byte[] buffer = new byte[16384]; int n;
                    while ((n = in.read(buffer)) != -1) {
                        bytes.write(buffer, 0, n);
                        if (bytes.size() > 4 * 1024 * 1024) return;
                    }
                }
                if (!url.equals(view.getTag())) return;
                byte[] data = bytes.toByteArray();
                if (onDisk != null && show(view, url, data)) {
                    try (FileOutputStream o = new FileOutputStream(onDisk)) { o.write(data); } catch (Exception ignored) { }
                } else show(view, url, data);
            } catch (Exception ignored) { }
            finally { if (connection != null) connection.disconnect(); }
        });
    }

    private static boolean show(ImageView view, String url, byte[] data) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        int sample = 1;
        int side = Math.min(bounds.outWidth, bounds.outHeight);
        while (side / (sample * 2) >= TARGET_PX) sample *= 2;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length, options);
        if (bitmap == null) return false;
        cache.put(url, bitmap);
        view.post(() -> { if (url.equals(view.getTag())) view.setImageBitmap(bitmap); });
        return true;
    }
}
