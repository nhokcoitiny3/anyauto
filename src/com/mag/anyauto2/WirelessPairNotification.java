package com.mag.anyauto2;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/** One-shot direct reply keeps Android's pairing dialog visible. */
public final class WirelessPairNotification extends BroadcastReceiver {
    private static final String CHANNEL = "wireless_pairing";
    private static final String INPUT = "pair_input";
    private static final int ID = 4108;
    private static final Object LOCK = new Object();
    private static long generation;
    private static WirelessAdbDiscovery earlyDiscovery;
    private static final java.util.Set<Integer> earlyPorts = new java.util.HashSet<>();
    private static long earlyUntil;

    static boolean available(Context c) {
        NotificationManager manager = c.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Wireless ADB pairing", NotificationManager.IMPORTANCE_HIGH));
        NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
        return manager.areNotificationsEnabled() && channel != null && channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    static void show(Context c) {
        startDiscovery(c.getApplicationContext());
        show(c, "Enter the six-digit pairing code shown in Settings.");
    }

    private static void startDiscovery(Context c) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            synchronized (LOCK) {
                if (earlyDiscovery != null) earlyDiscovery.close();
                earlyPorts.clear();
                earlyUntil = android.os.SystemClock.elapsedRealtime() + 300000;
                earlyDiscovery = new WirelessAdbDiscovery(c, WirelessAdbDiscovery.Kind.PAIRING,
                        new WirelessAdbDiscovery.Callback() {
                            @Override public void found(int port) { synchronized (LOCK) { earlyPorts.add(port); } }
                            @Override public void lost(int port) { synchronized (LOCK) { earlyPorts.remove(port); } }
                            @Override public void failed(String reason) { }
                        });
                earlyDiscovery.start(300000);
            }
        });
    }

    static int discoveredPort() {
        synchronized (LOCK) {
            return android.os.SystemClock.elapsedRealtime() < earlyUntil && earlyPorts.size() == 1
                    ? earlyPorts.iterator().next() : 0;
        }
    }

    private static void show(Context c, String message) {
        NotificationManager manager = c.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Wireless ADB pairing", NotificationManager.IMPORTANCE_HIGH));
        Intent intent = new Intent(c, WirelessPairNotification.class).setAction("com.mag.anyauto2.PAIR_REPLY");
        PendingIntent reply = PendingIntent.getBroadcast(c, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_MUTABLE);
        RemoteInput input = new RemoteInput.Builder(INPUT).setLabel("Six-digit pairing code").build();
        Notification.Action action = new Notification.Action.Builder(null, "Enter pairing details", reply)
                .addRemoteInput(input).setAllowGeneratedReplies(false).build();
        PendingIntent cancel = PendingIntent.getBroadcast(c, 1,
                new Intent(c, WirelessPairNotification.class).setAction("com.mag.anyauto2.PAIR_CANCEL"),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(c, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("Pair Wireless debugging")
                .setContentText(message).setStyle(new Notification.BigTextStyle().bigText(message))
                .setVisibility(Notification.VISIBILITY_SECRET).setLocalOnly(true)
                .setAutoCancel(false).setTimeoutAfter(300000).addAction(action)
                .addAction(new Notification.Action.Builder(null, "Cancel", cancel).build()).build();
        manager.notify(ID, n);
    }

    @Override public void onReceive(Context c, Intent intent) {
        if ("com.mag.anyauto2.PAIR_CANCEL".equals(intent.getAction())) {
            synchronized (LOCK) { generation++; earlyPorts.clear(); earlyUntil = 0;
                if (earlyDiscovery != null) { earlyDiscovery.close(); earlyDiscovery = null; } }
            c.getSystemService(NotificationManager.class).cancel(ID);
            return;
        }
        Bundle results = RemoteInput.getResultsFromIntent(intent);
        CharSequence input = results == null ? null : results.getCharSequence(INPUT);
        String code = input == null ? "" : input.toString().trim();
        if (!code.matches("[0-9]{6}")) { show(c, "Enter the six-digit pairing code and try again."); return; }
        Context app = c.getApplicationContext();
        long attempt;
        synchronized (LOCK) { attempt = ++generation; }
        Intent service = new Intent(app, WirelessPairService.class)
                .putExtra("port", 0).putExtra("code", code).putExtra("attempt", attempt);
        try {
            app.startForegroundService(service);
        } catch (RuntimeException e) {
            synchronized (LOCK) { if (generation == attempt) generation++; }
            show(app, "Could not start pairing. Open AnyAuto and try again.");
        }
    }

    static boolean active(long attempt) { synchronized (LOCK) { return generation == attempt; } }
    static void timedOut(Context c, long attempt) {
        synchronized (LOCK) {
            if (generation != attempt) return;
            generation++;
            show(c, "Pairing timed out. Open a new pairing code in Settings and try again.");
        }
    }
    static void paired(Context c, long attempt) {
        synchronized (LOCK) {
            if (generation != attempt) return;
            c.getSharedPreferences("wireless_adb", 0).edit().putBoolean("paired", true).apply();
            PairDiagnostics.success(c, "pairing");
            Shell.init(c); Shell.startRequested();
            result(c, "Paired. AnyAuto is trying the separate connection port. Tap to check status.");
        }
    }
    static void failed(Context c, long attempt, String reason) {
        synchronized (LOCK) {
            if (generation == attempt) show(c, "Pairing failed: " + reason + ". Open AnyAuto for further troubleshooting.");
        }
    }

    private static void result(Context c, String message) {
        Notification notification = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_warning).setContentTitle("Wireless debugging")
                .setContentText(message).setStyle(new Notification.BigTextStyle().bigText(message))
                .setContentIntent(PendingIntent.getActivity(c, 0,
                        new Intent(c, WirelessSetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .setVisibility(Notification.VISIBILITY_SECRET).setAutoCancel(true).build();
        c.getSystemService(NotificationManager.class).notify(ID, notification);
    }
}
