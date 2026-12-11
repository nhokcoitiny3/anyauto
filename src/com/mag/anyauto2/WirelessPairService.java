package com.mag.anyauto2;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/** Keeps a user-initiated pairing attempt alive beyond the broadcast deadline. */
public final class WirelessPairService extends Service {
    private static final String CHANNEL = "wireless_pair_work";
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Wireless pairing in progress", NotificationManager.IMPORTANCE_LOW));
        Notification notification = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_warning).setContentTitle("Pairing Wireless debugging")
                .setContentText("Waiting for pairing to complete").setVisibility(Notification.VISIBILITY_SECRET).build();
        startForeground(4109, notification);
        if (intent == null) { stopSelf(startId); return START_NOT_STICKY; }
        int port = intent.getIntExtra("port", 0);
        String code = intent.getStringExtra("code");
        long attempt = intent.getLongExtra("attempt", -1);
        intent.removeExtra("code");
        android.os.Handler handler = new android.os.Handler(getMainLooper());
        Runnable timeout = () -> { WirelessPairNotification.timedOut(this, attempt); stopSelf(startId); };
        handler.postDelayed(timeout, 30000);
        new Thread(() -> {
            WirelessAdbClient client = null;
            String stage = "identity";
            try {
                if (!WirelessPairNotification.active(attempt)) return;
                client = new WirelessAdbClient(this);
                if (!WirelessPairNotification.active(attempt)) return;
                int pairingPort = port;
                if (pairingPort == 0) pairingPort = WirelessPairNotification.discoveredPort();
                if (pairingPort == 0) {
                    stage = "discovery";
                    java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
                    java.util.Set<Integer> ports = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
                    WirelessAdbDiscovery[] discovery = new WirelessAdbDiscovery[1];
                    handler.post(() -> {
                        discovery[0] = new WirelessAdbDiscovery(this, WirelessAdbDiscovery.Kind.PAIRING,
                                new WirelessAdbDiscovery.Callback() {
                                    @Override public void found(int value) { ports.add(value); }
                                    @Override public void lost(int value) { ports.remove(value); }
                                    @Override public void failed(String reason) { done.countDown(); }
                                    @Override public void finished() { done.countDown(); }
                                });
                        discovery[0].start(8000);
                    });
                    done.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    handler.post(() -> { if (discovery[0] != null) discovery[0].close(); });
                    if (!WirelessPairNotification.active(attempt)) return;
                    synchronized (ports) {
                        if (ports.size() != 1) throw new IllegalStateException();
                        pairingPort = ports.iterator().next();
                    }
                }
                stage = "pairing";
                if (!client.pairLocal(pairingPort, code)) throw new IllegalStateException();
                handler.removeCallbacks(timeout);
                WirelessPairNotification.paired(this, attempt);
                // Keep foreground lifetime while Shell discovers ADB and bootstraps the worker.
                long until = android.os.SystemClock.elapsedRealtime() + 50000;
                while (WirelessPairNotification.active(attempt) && Shell.state() == Shell.State.CONNECTING
                        && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(250);
            } catch (Exception | LinkageError e) {
                String reason = diagnose(stage, e);
                if (WirelessPairNotification.active(attempt)) PairDiagnostics.record(this, stage, e);
                android.util.Log.w("AnyAuto", "Wireless pairing failed at " + stage + ": " + reason
                        + "; Android API " + android.os.Build.VERSION.SDK_INT);
                WirelessPairNotification.failed(this, attempt, reason);
            } finally {
                handler.removeCallbacks(timeout);
                if (client != null) try { client.disconnect(); } catch (Exception ignored) { }
                stopSelf(startId);
            }
        }, "wireless-pair").start();
        return START_NOT_STICKY;
    }

    /** Only coarse, fixed labels are exposed: exception messages may contain private data. */
    private static String diagnose(String stage, Throwable error) {
        if ("discovery".equals(stage)) return "pairing service not found uniquely; keep the pairing dialog open and retry";
        if ("identity".equals(stage)) return "could not initialize ADB identity or crypto";
        java.util.ArrayDeque<Throwable> queue = new java.util.ArrayDeque<>();
        java.util.Set<Throwable> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
        queue.add(error);
        String reason = "pairing protocol or device rejected request";
        while (!queue.isEmpty() && seen.size() < 20) {
            Throwable t = queue.remove();
            if (!seen.add(t)) continue;
            if (t instanceof java.net.ConnectException) return "pairing port unreachable";
            if (t instanceof java.net.SocketTimeoutException) return "pairing connection timed out";
            if (t instanceof UnsatisfiedLinkError || t instanceof NoClassDefFoundError) return "native pairing library unavailable";
            if (t instanceof java.security.InvalidKeyException) reason = "Keystore rejected signing key";
            else if (t instanceof javax.net.ssl.SSLHandshakeException && !reason.equals("Keystore rejected signing key"))
                reason = "TLS handshake failed";
            else if (t instanceof javax.net.ssl.SSLException && !reason.equals("Keystore rejected signing key")
                    && !reason.equals("TLS handshake failed")) reason = "TLS connection failed";
            if (t.getCause() != null) queue.add(t.getCause());
            for (Throwable suppressed : t.getSuppressed()) queue.add(suppressed);
        }
        return reason;
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
