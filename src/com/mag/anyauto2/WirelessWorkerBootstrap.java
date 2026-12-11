package com.mag.anyauto2;

import android.content.Context;
import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;

import io.github.muntashirakon.adb.AdbStream;

/** Experimental one-worker bootstrap. Call start and close off the main thread. */
final class WirelessWorkerBootstrap implements AutoCloseable {
    private final Binder lifetime = new Binder();
    private AdbStream stream;
    private IBinder worker;
    private boolean starting;
    private boolean cancelled;
    private byte[] session;
    private volatile String stage = "not_started";
    private volatile String workerError = "";
    String stage() { return stage + workerError + " provider_" + WorkerHandshakeProvider.claimProgress(); }

    IDisplayService start(Context context, WirelessAdbClient adb) throws Exception {
        synchronized (this) {
            if (starting || stream != null || worker != null) throw new IllegalStateException("Already started");
            starting = true;
            cancelled = false;
        }
        String apk = context.getApplicationInfo().sourceDir;
        byte[] nonce = null;
        boolean success = false;
        try {
            if (apk == null || !new File(apk).isAbsolute()) throw new IOException("Invalid APK path");
            nonce = WorkerHandshakeProvider.prepare(lifetime);
            synchronized (this) {
                if (cancelled) {
                    WorkerHandshakeProvider.cancelAndTake(nonce);
                    throw new IOException("Startup cancelled");
                }
                session = nonce.clone();
            }
            // The fixed command carries no secret. Quoting protects paths containing shell syntax.
            AdbStream opened = adb.openWorker(apk, context.getPackageName());
            synchronized (this) {
                if (cancelled) { opened.close(); throw new IOException("Startup cancelled"); }
                stream = opened;
            }
            byte[] monitorToken = nonce.clone();
            new Thread(() -> {
                try {
                    java.io.BufferedReader output = new java.io.BufferedReader(new java.io.InputStreamReader(opened.openInputStream(), java.nio.charset.StandardCharsets.US_ASCII));
                    String line;
                    while ((line = output.readLine()) != null) {
                        if (line.matches("ANYAUTO_STAGE:(supervisor_spawned|stdin|context|claim|claim_reply|service|publish|published|failed_(stdin|context|claim|claim_reply|service|publish))"))
                            stage = line.substring("ANYAUTO_STAGE:".length());
                        else if (line.matches("ANYAUTO_STAGE:error_(security|uid|challenge|phase|client_uid|remote|class|reflection|state|other|launcher)"))
                            workerError = " " + line.substring("ANYAUTO_STAGE:".length());
                        else if (workerError.isEmpty()) {
                            // Whitelist coarse startup failures only; never persist raw stderr.
                            if (line.contains("Could not find or load main class") || line.contains("ClassNotFoundException"))
                                workerError = " error_start_class";
                            else if (line.contains("Permission denied")) workerError = " error_start_permission";
                            else if (line.contains("NoClassDefFoundError")) workerError = " error_start_dependency";
                        }
                    }
                } catch (IOException ignored) {
                    // ADB streams may signal EOF as an IOException.
                } finally {
                    // The short-lived supervisor intentionally exits after it has forwarded the
                    // nonce to a detached child.  EOF therefore is not a worker failure; await()
                    // below remains the sole handshake timeout/cancellation authority.
                    Arrays.fill(monitorToken, (byte) 0);
                }
            }, "worker-stream-monitor").start();
            java.io.OutputStream stdin = opened.openOutputStream();
            stdin.write(nonce);
            stdin.flush();
            IBinder received = WorkerHandshakeProvider.await(nonce, 30000);
            if (received == null || !received.pingBinder()) {
                if (cancelled) stage = "cancelled";
                else if ("not_started".equals(stage)) stage = "no_worker_output_or_timeout";
                else if (!stage.endsWith("_eof") && !stage.startsWith("failed_")) stage += "_timeout";
                throw new IOException("Worker handshake unavailable");
            }
            synchronized (this) {
                if (cancelled) {
                    try { IDisplayService.Stub.asInterface(received).destroy(); } catch (RemoteException ignored) { }
                    throw new IOException("Startup cancelled");
                }
                worker = received;
            }
            received.linkToDeath(() -> new Thread(this::close, "worker-death-cleanup").start(), 0);
            IDisplayService service = IDisplayService.Stub.asInterface(received);
            // Calling info also exercises the worker's UID transaction guard.
            String info = service == null ? null : service.info();
            if (info == null || !info.contains(", uid 2000")) throw new IOException("Worker verification failed");
            success = true;
            // The worker is now owned by the app's Binder lifetime token, not the ADB transport.
            releaseAdbStream();
            return service;
        } finally {
            IBinder pending;
            synchronized (this) {
                pending = WorkerHandshakeProvider.cancelAndTake(nonce);
                if (session != null) Arrays.fill(session, (byte) 0);
                session = null;
                starting = false;
            }
            if (pending != null) try { IDisplayService.Stub.asInterface(pending).destroy(); } catch (RemoteException ignored) { }
            if (nonce != null) Arrays.fill(nonce, (byte) 0);
            if (!success) close();
        }
    }

    @Override public synchronized void close() {
        cancelled = true;
        IBinder pending = WorkerHandshakeProvider.cancelAndTake(session);
        if (pending != null) {
            try { IDisplayService.Stub.asInterface(pending).destroy(); } catch (RemoteException ignored) { }
        }
        if (worker != null) {
            try { IDisplayService.Stub.asInterface(worker).destroy(); } catch (RemoteException ignored) { }
            worker = null;
        }
        releaseAdbStream();
    }

    /** Releases only the short-lived bootstrap transport, never a published worker. */
    private synchronized void releaseAdbStream() {
        if (stream == null) return;
        try { stream.close(); } catch (IOException ignored) { }
        stream = null;
    }
}
