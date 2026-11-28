package org.openwave.tv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Keeps downloads running while the viewer is elsewhere in the app or on the home screen. */
public final class DownloadService extends Service {
    private Thread worker;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel("downloads", "Downloads", NotificationManager.IMPORTANCE_LOW));
            builder = new Notification.Builder(this, "downloads");
        } else builder = new Notification.Builder(this);
        Notification note = builder.setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("OpenWave TV").setContentText("Downloading").setOngoing(true).build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(7, note);
        synchronized (this) {
            if (worker == null) {
                worker = new Thread(this::run, "downloads");
                worker.start();
            }
        }
        return START_NOT_STICKY;
    }

    private void run() {
        while (true) {
            try { Downloads.work(getApplicationContext()); }
            catch (Exception e) { android.util.Log.e("OpenWave", "Download worker stopped", e); break; }
            synchronized (this) {
                if (!Downloads.hasWork(this)) break;
            }
        }
        synchronized (this) { worker = null; }
        stopForeground(true);
        stopSelf();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
