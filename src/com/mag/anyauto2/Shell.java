package com.mag.anyauto2;

import android.content.Context;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import java.util.concurrent.CopyOnWriteArrayList;

/** App-process owner of the Wireless ADB worker. */
public final class Shell {
    enum State { CONNECTING, WIRELESS_READY, WIRELESS_STOPPED }
    interface Listener { void onShellChanged(); }
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private static Context app;
    private static volatile IDisplayService service;
    private static volatile boolean connecting;
    private static WirelessWorkerBootstrap worker;
    private static WirelessAdbClient client;
    private static WirelessAdbDiscovery discovery;
    private static WirelessWorkerBootstrap pendingWorker;
    private static WirelessAdbClient pendingClient;
    private static int generation;
    private static long lastAttempt;
    private static int retries;
    private static volatile String detail = "Not connected. Pair, then start Advanced.";

    public static synchronized void init(Context c) { if (app == null) app = c.getApplicationContext(); }
    static State state() { return service != null && service.asBinder().isBinderAlive() ? State.WIRELESS_READY : connecting ? State.CONNECTING : State.WIRELESS_STOPPED; }
    static boolean workerAlive() { return service != null && service.asBinder().isBinderAlive(); }
    static String detail() { return detail; }
    static synchronized void startRequested() {
        retries = 0; lastAttempt = 0;
        // Once published, a worker does not depend on Wireless ADB.  Do not reconnect merely
        // because Wi-Fi went away: that must not disturb the live Binder worker.
        if (workerAlive()) { detail = "Worker Advanced vẫn đang kết nối."; changed(); return; }
        if (service != null) service = null;
        connect();
    }
    static synchronized void requestSecureSettingsGrant() {
        if (app == null || !SecureSettingsGrant.consent(app)) return;
        if (SecureSettingsGrant.policyBlocked(app)) {
            detail = "Android từ chối lệnh cấp quyền trên thiết bị này. Worker Advanced vẫn có thể hoạt động.";
            changed();
            return;
        }
        if (client == null || !client.isConnected()) { reconnectAdbForGrant(true, true, result -> { detail = result; changed(); }); return; }
        WirelessAdbClient current = client;
        new Thread(() -> {
            boolean granted = SecureSettingsGrant.tryGrant(app, current);
            detail = granted ? "Secure settings permission granted." : SecureSettingsGrant.policyBlocked(app)
                    ? "Android từ chối lệnh cấp quyền trên thiết bị này. Worker Advanced vẫn có thể hoạt động."
                    : "Secure settings permission was not granted.";
            changed();
        }, "secure-settings-grant").start();
    }
    static synchronized void grantSecureSettingsNow(java.util.function.Consumer<String> done) {
        if (app == null) { main.post(() -> done.accept("AnyAuto chưa sẵn sàng.")); return; }
        WirelessAdbClient current = client;
        Context context = app;
        if (current == null || !current.isConnected()) { reconnectAdbForGrant(true, false, done); return; }
        new Thread(() -> {
            String result = SecureSettingsGrant.grantNow(context, current);
            main.post(() -> done.accept(result));
        }, "manual-secure-settings-grant").start();
    }
    /** Fixed worker RPC; it neither reconnects nor accepts arbitrary settings or a disable action. */
    static synchronized void enableDeveloperOptionsNow(java.util.function.Consumer<String> done) {
        IDisplayService current = service;
        if (current == null || !current.asBinder().isBinderAlive()) {
            main.post(() -> done.accept("Worker Advanced chưa kết nối."));
            return;
        }
        new Thread(() -> {
            String result;
            try { result = current.enableDeveloperOptions(); }
            catch (android.os.RemoteException e) { result = "TRANSPORT_LOST"; }
            catch (SecurityException e) { result = "CALLER_REJECTED"; }
            catch (RuntimeException e) { result = "ERROR"; }
            String message;
            switch (result) {
                case "OK": message = "Worker đọc lại development_settings_enabled=1; chưa xác nhận Settings UI hoặc adbd đã đổi."; break;
                case "ALREADY_ON": message = "Worker đọc lại development_settings_enabled=1; chưa xác nhận Settings UI hoặc adbd đã đổi."; break;
                case "WRITE_FALSE": message = "Android không chấp nhận ghi Developer options."; break;
                case "READBACK_MISMATCH": message = "Android không xác nhận lại Developer options sau khi ghi."; break;
                case "SECURITY": message = "Android từ chối worker shell ghi Developer options."; break;
                case "UNSUPPORTED": message = "Thiết bị không hỗ trợ thao tác này qua worker."; break;
                case "TRANSPORT_LOST": message = "Kết nối worker mất trước khi có kết quả."; break;
                case "CALLER_REJECTED": message = "Worker từ chối yêu cầu từ tiến trình này."; break;
                default: message = "Worker không thể thay đổi Developer options."; break;
            }
            String detailMessage = message;
            main.post(() -> { detail = detailMessage; changed(); done.accept(detailMessage); });
        }, "worker-enable-developer-options").start();
    }
    /** Separate short-lived ADB connection: never replace a live worker or its transport. */
    private static void reconnectAdbForGrant(boolean grant, boolean requireConsent, java.util.function.Consumer<String> done) {
        Context context = app;
        if (!context.getSharedPreferences("wireless_adb", 0).getBoolean("paired", false)) {
            main.post(() -> done.accept("Chưa ghép đôi. Mở Wireless ADB và ghép đôi lại.")); return;
        }
        main.post(() -> {
            java.util.Set<Integer> candidates = new java.util.LinkedHashSet<>();
            WirelessAdbDiscovery scan = new WirelessAdbDiscovery(context, WirelessAdbDiscovery.Kind.CONNECT,
                    new WirelessAdbDiscovery.Callback() {
                @Override public void found(int port) { candidates.add(port); }
                @Override public void lost(int port) { candidates.remove(port); }
                @Override public void failed(String reason) { done.accept("Không tìm thấy Wireless ADB. Kiểm tra Wireless debugging và thử lại."); }
                @Override public void finished() {
                    java.util.List<Integer> ports = new java.util.ArrayList<>(candidates);
                    new Thread(() -> {
                        String result = "Không kết nối được Wireless ADB. Kiểm tra Wi-Fi và Wireless debugging rồi thử lại.";
                        for (int port : ports) {
                            WirelessAdbClient temporary = null;
                            try {
                                temporary = new WirelessAdbClient(context);
                                if (temporary.connectLocal(port)) {
                                    if (grant && (!requireConsent || SecureSettingsGrant.consent(context)))
                                        result = SecureSettingsGrant.grantNow(context, temporary);
                                    else if (grant) result = "Đã hủy yêu cầu cấp quyền.";
                                    else result = "Đã kiểm tra kết nối Wireless ADB; worker vẫn hoạt động.";
                                    break;
                                }
                            } catch (Exception ignored) {
                            } finally { if (temporary != null) try { temporary.disconnect(); } catch (Exception ignored) { } }
                        }
                        String message = result;
                        main.post(() -> done.accept(message));
                    }, "adb-grant-reconnect").start();
                }
            });
            scan.start(10000);
        });
    }
    static IDisplayService service() { IDisplayService s = service; if (s == null) connect(); return s; }

    /** Best effort discovery; retry only after cooldown and only following a successful pair. */
    static synchronized void connect() {
        if (app == null || service != null || connecting || android.os.Build.VERSION.SDK_INT < 30
                || !app.getSharedPreferences("wireless_adb", 0).getBoolean("paired", false)
                || (lastAttempt != 0 && android.os.SystemClock.elapsedRealtime() - lastAttempt < 15000)) return;
        lastAttempt = android.os.SystemClock.elapsedRealtime();
        connecting = true;
        detail = "Finding the Wireless debugging connection port…";
        int attempt = ++generation;
        changed();
        main.post(() -> {
            WirelessDebuggingRecovery.tryRestore(app);
            discovery = new WirelessAdbDiscovery(app, WirelessAdbDiscovery.Kind.CONNECT, new WirelessAdbDiscovery.Callback() {
                private final java.util.ArrayDeque<Integer> candidates = new java.util.ArrayDeque<>();
                private boolean running;
                private boolean finished;
                @Override public void found(int port) {
                    synchronized (Shell.class) {
                        if (generation != attempt || !connecting) return;
                        candidates.add(port);
                        next();
                    }
                }
                @Override public void lost(int port) { synchronized (Shell.class) { candidates.remove(port); } }
                private void next() {
                    if (running || generation != attempt || !connecting) return;
                    Integer port = candidates.poll();
                    if (port == null) {
                        if (finished) { connecting = false; detail = "Connection failed. Check Wireless debugging and retry."; changed(); retryLater(); }
                        return;
                    }
                    running = true;
                    new Thread(() -> {
                        WirelessAdbClient nextClient = null;
                        WirelessWorkerBootstrap nextWorker = null;
                        try {
                            nextClient = new WirelessAdbClient(app);
                            synchronized (Shell.class) {
                                if (generation != attempt) throw new IllegalStateException("Stale attempt");
                                if (!app.getSharedPreferences("wireless_adb", 0).getBoolean("paired", false))
                                    throw new IllegalStateException("Identity requires pairing");
                                pendingClient = nextClient;
                            }
                            if (!nextClient.connectLocal(port)) throw new IllegalStateException("ADB connection failed");
                            detail = "ADB connected. Starting shell worker…"; changed();
                            nextWorker = new WirelessWorkerBootstrap();
                            synchronized (Shell.class) {
                                if (generation != attempt) throw new IllegalStateException("Stale attempt");
                                pendingWorker = nextWorker;
                            }
                            IDisplayService nextService = nextWorker.start(app, nextClient);
                            synchronized (Shell.class) {
                                if (generation != attempt) throw new IllegalStateException("Stale attempt");
                                useWireless(nextService, nextWorker, nextClient);
                                pendingWorker = null;
                                pendingClient = null;
                            }
                            nextWorker = null; nextClient = null;
                        } catch (Exception | LinkageError e) {
                            synchronized (Shell.class) {
                                if (generation == attempt) PairDiagnostics.record(app, nextWorker == null ? "ADB connection" : "worker " + nextWorker.stage(), e);
                            }
                            // Other advertised ports may belong to this device.
                        } finally {
                            synchronized (Shell.class) {
                                if (pendingWorker == nextWorker) pendingWorker = null;
                                if (pendingClient == nextClient) pendingClient = null;
                            }
                            if (nextWorker != null) nextWorker.close();
                            if (nextClient != null) try { nextClient.disconnect(); } catch (Exception ignored) { }
                            synchronized (Shell.class) { running = false; next(); }
                        }
                    }, "wireless-reconnect").start();
                }
                @Override public void failed(String reason) {
                    synchronized (Shell.class) { if (generation == attempt) { connecting = false; detail = "Wireless ADB not found. Check Wireless debugging and retry."; changed(); retryLater(); } }
                }
                @Override public void finished() { synchronized (Shell.class) { finished = true; next(); } }
            });
            discovery.start(10000);
            main.postDelayed(() -> { synchronized (Shell.class) {
                if (generation == attempt && connecting && !triedService()) {
                    generation++; connecting = false; detail = "Worker connection timed out. Open diagnostics for details."; changed();
                    WirelessWorkerBootstrap staleWorker = pendingWorker; pendingWorker = null;
                    WirelessAdbClient staleClient = pendingClient; pendingClient = null;
                    if (staleWorker != null) new Thread(staleWorker::close, "worker-timeout-close").start();
                    if (staleClient != null) new Thread(() -> { try { staleClient.disconnect(); } catch (Exception ignored) { } }, "adb-timeout-close").start();
                    retryLater();
                }
            } }, 45000);
        });
    }
    private static boolean triedService() { return service != null; }

    private static void retryLater() {
        if (retries >= 2) return;
        long delay = 15000L << retries++;
        main.postDelayed(Shell::connect, delay);
    }

    static synchronized void lost(IDisplayService s) {
        if (service == s) { service = null; connecting = false; detail = "Worker disconnected. Retrying…"; changed(); main.postDelayed(Shell::connect, 15000); }
    }
    static synchronized void useWireless(IDisplayService s, WirelessWorkerBootstrap w, WirelessAdbClient c) throws RemoteException {
        if (s == null || !s.asBinder().pingBinder()) throw new RemoteException("Worker unavailable");
        IBinder binder = s.asBinder();
        binder.linkToDeath(() -> lost(s), 0);
        WirelessWorkerBootstrap oldWorker = worker;
        WirelessAdbClient oldClient = client;
        // Manual permission grants use a separate short-lived connection.  A live worker never
        // retains an ADB transport that can be torn down when Wi-Fi disappears.
        worker = w; client = null; service = s; connecting = false; retries = 0;
        detail = "Worker connected. Display and controls are not yet verified."
                + (SecureSettingsGrant.consent(app) ? (DevToggle.allowed(app)
                ? " Secure settings permission granted."
                : SecureSettingsGrant.policyBlocked(app)
                ? " Android từ chối lệnh cấp quyền trên thiết bị này."
                : " Secure settings permission not granted.") : "");
        generation++;
        PairDiagnostics.success(app, "worker Binder");
        if (discovery != null) { main.post(discovery::close); discovery = null; }
        changed();
        if (oldWorker != null && oldWorker != w) new Thread(oldWorker::close).start();
        if (oldClient != null && oldClient != c) new Thread(() -> { try { oldClient.disconnect(); } catch (Exception ignored) { } }).start();
        if (c != null) new Thread(() -> { try { c.disconnect(); } catch (Exception ignored) { } }, "wireless-worker-transport-release").start();
    }
    static void addListener(Listener l) { listeners.addIfAbsent(l); }
    static void removeListener(Listener l) { listeners.remove(l); }
    private static void changed() { main.post(() -> { for (Listener l : listeners) l.onShellChanged(); }); }
    private Shell() { }
}
