package com.mag.anyauto2;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import java.util.ArrayDeque;
import java.util.HashSet;

/** Discovers the current Wireless debugging port. Each instance owns one discovery operation. */
final class WirelessAdbDiscovery implements AutoCloseable {
    enum Kind {
        PAIRING("_adb-tls-pairing._tcp."), CONNECT("_adb-tls-connect._tcp.");
        final String type;
        Kind(String type) { this.type = type; }
    }

    interface Callback {
        void found(int port);
        void failed(String reason);
        default void lost(int port) { }
        default void finished() { }
    }

    private final NsdManager nsd;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Kind kind;
    private final Callback callback;
    private boolean closed;
    private boolean resolving;
    private boolean started;
    private boolean foundAny;
    private final ArrayDeque<NsdServiceInfo> pending = new ArrayDeque<>();
    private final HashSet<Integer> ports = new HashSet<>();
    private final java.util.Map<String, Integer> services = new java.util.HashMap<>();
    private final HashSet<String> lostServices = new HashSet<>();
    private final Runnable timeout = this::onTimeout;

    private void onTimeout() {
        if (foundAny) { close(); callback.finished(); }
        else finish(0, "Wireless debugging service was not found");
    }

    private final NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
        @Override public void onDiscoveryStarted(String type) { }
        @Override public void onServiceFound(NsdServiceInfo info) {
            main.post(() -> { if (!closed) { lostServices.remove(info.getServiceName()); pending.add(info); resolveNext(); } });
        }
        @Override public void onServiceLost(NsdServiceInfo info) {
            main.post(() -> {
                lostServices.add(info.getServiceName());
                Integer port = services.remove(info.getServiceName());
                if (port != null && !services.containsValue(port)) { ports.remove(port); callback.lost(port); }
            });
        }
        @Override public void onDiscoveryStopped(String type) { }
        @Override public void onStartDiscoveryFailed(String type, int error) {
            main.post(() -> finish(0, "Discovery failed (" + error + ")"));
        }
        @Override public void onStopDiscoveryFailed(String type, int error) { }
    };

    WirelessAdbDiscovery(Context context, Kind kind, Callback callback) {
        this.nsd = (NsdManager) context.getApplicationContext().getSystemService(Context.NSD_SERVICE);
        this.kind = kind;
        this.callback = callback;
    }

    /** Call on the main thread. Results and timeout are also delivered on the main thread. */
    void start(long timeoutMs) {
        if (started || closed) throw new IllegalStateException("Discovery already used");
        started = true;
        if (nsd == null) {
            finish(0, "Network service discovery unavailable");
            return;
        }
        try {
            nsd.discoverServices(kind.type, NsdManager.PROTOCOL_DNS_SD, listener);
            main.postDelayed(timeout, timeoutMs);
        } catch (RuntimeException e) {
            finish(0, "Could not start network discovery");
        }
    }

    @SuppressWarnings("deprecation")
    private void resolveNext() {
        if (closed || resolving || pending.isEmpty()) return;
        NsdServiceInfo info = pending.remove();
        resolving = true;
        try {
            nsd.resolveService(info, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo service, int error) {
                    main.post(() -> { resolving = false; resolveNext(); });
                }
                @Override public void onServiceResolved(NsdServiceInfo service) {
                    main.post(() -> {
                        resolving = false;
                        // Never connect to the discovered host: another device on the LAN can
                        // advertise the same service. The caller must connect to loopback only.
                        int port = service.getPort();
                        if (!closed && !lostServices.contains(service.getServiceName()) && isLocal(service.getHost()) && port > 0 && port <= 65535) {
                            services.put(service.getServiceName(), port);
                            if (!ports.add(port)) { resolveNext(); return; }
                            foundAny = true;
                            callback.found(port);
                        }
                        resolveNext();
                    });
                }
            });
        } catch (RuntimeException e) {
            resolving = false;
            resolveNext();
        }
    }

    private static boolean isLocal(java.net.InetAddress address) {
        if (address == null) return false;
        if (address.isLoopbackAddress()) return true;
        try {
            java.util.Enumeration<java.net.NetworkInterface> interfaces = java.net.NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                java.util.Enumeration<java.net.InetAddress> addresses = interfaces.nextElement().getInetAddresses();
                while (addresses.hasMoreElements()) if (address.equals(addresses.nextElement())) return true;
            }
        } catch (java.net.SocketException | SecurityException ignored) { }
        return false;
    }

    private void finish(int port, String error) {
        if (closed) return;
        close();
        if (error == null) callback.found(port);
        else callback.failed(error);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacks(timeout);
        if (started && nsd != null) {
            try { nsd.stopServiceDiscovery(listener); } catch (RuntimeException ignored) { }
        }
    }
}
