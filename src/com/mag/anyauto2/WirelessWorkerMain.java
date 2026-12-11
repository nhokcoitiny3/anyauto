package com.mag.anyauto2;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;

import java.io.DataInputStream;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** Experimental app_process entry point. The nonce is read from stdin, never arguments. */
public final class WirelessWorkerMain {

    public static void main(String[] args) throws Exception {
        if (Process.myUid() != Process.SHELL_UID || args.length != 1
                || !("com.mag.anyauto2".equals(args[0]) || "com.mag.anyauto2.test".equals(args[0])
                || "com.mag.anyauto2.oem".equals(args[0])))
            throw new SecurityException("Expected shell worker");
        byte[] nonce = new byte[32];
        String stage = "stdin";
        AtomicBoolean published = new AtomicBoolean(false);
        Thread watchdog = new Thread(() -> {
            try { Thread.sleep(30000); } catch (InterruptedException ignored) { return; }
            if (!published.get()) Process.killProcess(Process.myPid());
        }, "worker-start-timeout");
        watchdog.setDaemon(true);
        watchdog.start();
        try {
            mark(stage);
            new DataInputStream(System.in).readFully(nonce);
            stage = "context"; mark(stage);
            if (Looper.myLooper() == null) Looper.prepareMainLooper();
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object thread = activityThread.getMethod("systemMain").invoke(null);
            Context system = (Context) activityThread.getMethod("getSystemContext").invoke(thread);
            // systemContext identifies package android (UID 1000), while this process is UID 2000.
            // Resolve through the real shell package so provider attribution matches the caller.
            Context context = system.createPackageContext("com.android.shell", 0);
            int expectedUid = context.getPackageManager().getApplicationInfo(args[0], 0).uid;
            String authority = args[0] + ".worker-handshake";
            Bundle request = new Bundle();
            request.putInt("protocol", WorkerHandshakeProvider.PROTOCOL);
            request.putByteArray("nonce", nonce);
            stage = "claim"; mark(stage);
            ExternalWorkerProvider external = new ExternalWorkerProvider(authority, expectedUid / 100000);
            Bundle claim;
            try {
            claim = external.call("claim", request);
            stage = "claim_reply"; mark(stage);
            if (claim == null || claim.getInt("uid", -1) != expectedUid)
                throw new SecurityException("Unexpected client UID");
            IBinder lifetime = claim.getBinder("lifetime");
            stage = "service"; mark(stage);
            WorkerDisplayService worker = new WorkerDisplayService(expectedUid, lifetime);
            request.putBinder("worker", worker);
            stage = "publish"; mark(stage);
            if (external.call("publish", request) == null)
                throw new IllegalStateException("Worker publication failed");
            } finally { external.close(); }
            request.remove("nonce");
            Arrays.fill(nonce, (byte) 0);
            published.set(true);
            watchdog.interrupt();
            mark("published");
            Looper.loop();
        } catch (Exception | LinkageError e) {
            mark("failed_" + stage);
            Throwable cause = e;
            while (cause instanceof java.lang.reflect.InvocationTargetException && cause.getCause() != null) cause = cause.getCause();
            if (cause instanceof SecurityException) {
                String message = cause.getMessage();
                if ("Shell required".equals(message)) mark("error_uid");
                else if ("Invalid worker handshake".equals(message)) mark("error_challenge");
                else if ("Unexpected worker handshake phase".equals(message)) mark("error_phase");
                else if ("Unexpected client UID".equals(message)) mark("error_client_uid");
                else mark("error_security");
            }
            else if (cause instanceof android.os.RemoteException) mark("error_remote");
            else if (cause instanceof ClassNotFoundException || cause instanceof NoClassDefFoundError) mark("error_class");
            else if (e instanceof ReflectiveOperationException) mark("error_reflection");
            else if (e instanceof IllegalStateException) mark("error_state");
            else mark("error_other");
            throw e;
        } finally {
            Arrays.fill(nonce, (byte) 0);
        }
    }
    private static void mark(String stage) { System.out.println("ANYAUTO_STAGE:" + stage); System.out.flush(); }
}
