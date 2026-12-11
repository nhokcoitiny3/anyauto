package com.mag.anyauto2;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.IBinder;
import android.view.Surface;

/**
 * Owns the user-approved screen capture for Standard mode.  It deliberately captures the phone's
 * real display: Android's native split-screen is therefore reflected exactly, without pretending
 * that an ordinary app may create two independent tasks.
 */
public final class StandardProjectionService extends Service {
    private static final int NOTICE = 41;
    private static final String CHANNEL = "standard_mirror";
    private static volatile StandardProjectionService active;
    private static volatile String lastError;

    private MediaProjection projection;
    private VirtualDisplay display;
    private Surface target;
    private int width, height, density;

    static void request(Context c, int resultCode, Intent data) {
        Intent i = new Intent(c, StandardProjectionService.class)
                .putExtra("result", resultCode).putExtra("data", data);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    static boolean ready() {
        return active != null && active.projection != null && lastError == null;
    }

    static String error() { return lastError; }

    static void target(Surface surface, int w, int h, int dpi) {
        StandardProjectionService s = active;
        if (s != null) s.setTargetSafely(surface, w, h, dpi);
    }

    @Override public void onCreate() {
        super.onCreate();
        active = this;
        lastError = null;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(CHANNEL, "AnyAuto screen mirror",
                    NotificationManager.IMPORTANCE_LOW);
            getSystemService(NotificationManager.class).createNotificationChannel(c);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.presence_video_online)
                .setContentTitle("AnyAuto is mirroring the phone screen")
                .setContentText("Stop screen sharing from Android's notification when finished.")
                .setOngoing(true);
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTICE, b.build(),
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(NOTICE, b.build());
    }

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        if (projection == null && i != null) {
            Intent data = i.getParcelableExtra("data");
            int result = i.getIntExtra("result", 0);
            if (data != null && result == android.app.Activity.RESULT_OK) {
                MediaProjectionManager m = getSystemService(MediaProjectionManager.class);
                projection = m.getMediaProjection(result, data);
                if (projection != null) {
                    projection.registerCallback(new MediaProjection.Callback() {
                        @Override public void onStop() { stopSelf(); }
                    }, null);
                    if (target != null) setTargetSafely(target, width, height, density);
                } else {
                    lastError = "Android did not grant screen sharing";
                }
            }
        }
        return START_NOT_STICKY;
    }

    private void setTargetSafely(Surface s, int w, int h, int d) {
        try {
            setTarget(s, w, h, d);
        } catch (RuntimeException e) {
            // Some Android versions revoke a projection when the car replaces its surface.  Never
            // let that exception escape onto the car session's worker thread.
            lastError = e.getClass().getSimpleName();
            if (display != null) {
                try { display.release(); } catch (RuntimeException ignored) { }
                display = null;
            }
        }
    }

    private synchronized void setTarget(Surface s, int w, int h, int d) {
        boolean changed = target != s || width != w || height != h || density != d;
        target = s;
        width = w;
        height = h;
        density = d;
        if (projection == null || s == null || w <= 0 || h <= 0) return;
        if (display == null) {
            display = projection.createVirtualDisplay("AnyAuto standard mirror", w, h, d,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, s, null, null);
        } else if (changed) {
            display.setSurface(s);
            display.resize(w, h, d);
        }
    }

    @Override public void onDestroy() {
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (active == this) active = null;
        lastError = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
