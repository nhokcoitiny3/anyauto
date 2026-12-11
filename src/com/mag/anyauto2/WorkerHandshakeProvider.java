package com.mag.anyauto2;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.os.SystemClock;
import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

/** Experimental rendezvous. A pending challenge is valid for one worker and a short time. */
public final class WorkerHandshakeProvider extends ContentProvider {
    static final int PROTOCOL = 1;
    private static byte[] challenge;
    private static byte[] owner;
    private static long deadline;
    private static IBinder lifetime;
    private static IBinder accepted;
    private static boolean claimed;
    private static int claimantPid;
    private static volatile String claimProgress = "not_entered";
    static String claimProgress() { return claimProgress; }
    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static final Runnable expiry = WorkerHandshakeProvider::cancel;

    /** Called by the app before sending the returned bytes over the ADB stream's stdin. */
    static synchronized byte[] prepare(IBinder clientLifetime) {
        if (clientLifetime == null || !clientLifetime.isBinderAlive()) throw new IllegalArgumentException();
        if (owner != null)
            throw new IllegalStateException("Worker startup already pending");
        claimProgress = "not_entered";
        challenge = new byte[32];
        new SecureRandom().nextBytes(challenge);
        owner = challenge.clone();
        deadline = SystemClock.elapsedRealtime() + 30000;
        lifetime = clientLifetime;
        accepted = null;
        claimed = false;
        claimantPid = 0;
        handler.removeCallbacks(expiry);
        handler.postDelayed(expiry, 30000);
        return challenge.clone();
    }

    static synchronized IBinder take() {
        IBinder result = accepted;
        accepted = null;
        return result;
    }

    static synchronized IBinder await(byte[] token, long timeoutMs) throws InterruptedException {
        long until = SystemClock.elapsedRealtime() + timeoutMs;
        while (owns(token) && accepted == null && challenge != null) {
            long left = until - SystemClock.elapsedRealtime();
            if (left <= 0) break;
            WorkerHandshakeProvider.class.wait(left);
        }
        return owns(token) ? take() : null;
    }

    static synchronized void cancel() {
        if (challenge != null) Arrays.fill(challenge, (byte) 0);
        if (owner != null) Arrays.fill(owner, (byte) 0);
        owner = null;
        challenge = null;
        lifetime = null;
        accepted = null;
        claimed = false;
        claimantPid = 0;
        handler.removeCallbacks(expiry);
        WorkerHandshakeProvider.class.notifyAll();
    }

    private static boolean owns(byte[] token) { return token != null && owner != null && MessageDigest.isEqual(owner, token); }

    static synchronized IBinder cancelAndTake(byte[] token) {
        if (!owns(token)) return null;
        IBinder result = accepted;
        cancel();
        return result;
    }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        claimProgress = "entered";
        if (Binder.getCallingUid() != Process.SHELL_UID) { claimProgress = "uid_rejected"; throw new SecurityException("Shell required"); }
        synchronized (WorkerHandshakeProvider.class) {
            byte[] supplied = extras == null ? null : extras.getByteArray("nonce");
            if (challenge == null) { claimProgress = "no_challenge"; throw new SecurityException("Invalid worker handshake"); }
            if (supplied == null) { claimProgress = "missing_nonce"; throw new SecurityException("Invalid worker handshake"); }
            if (SystemClock.elapsedRealtime() > deadline) { claimProgress = "expired"; throw new SecurityException("Invalid worker handshake"); }
            if (!MessageDigest.isEqual(challenge, supplied)) { claimProgress = "nonce_mismatch"; throw new SecurityException("Invalid worker handshake"); }
            if (extras.getInt("protocol", -1) != PROTOCOL) {
                claimProgress = "protocol_mismatch";
                throw new SecurityException("Invalid worker handshake");
            }
            Bundle result = new Bundle();
            if ("claim".equals(method) && !claimed) {
                claimed = true;
                claimProgress = "claim_accepted";
                claimantPid = Binder.getCallingPid();
                result.putBinder("lifetime", lifetime);
                result.putInt("uid", Process.myUid());
                return result;
            }
            if ("publish".equals(method) && claimed && claimantPid != 0
                    && claimantPid == Binder.getCallingPid()) {
                IBinder worker = extras.getBinder("worker");
                if (worker == null || !worker.pingBinder() || lifetime == null || !lifetime.isBinderAlive()) {
                    cancel();
                    throw new SecurityException("Dead binder");
                }
                try {
                    if (!"com.mag.anyauto2.IDisplayService".equals(worker.getInterfaceDescriptor()))
                        throw new SecurityException("Unexpected Binder interface");
                } catch (RemoteException e) {
                    cancel();
                    throw new SecurityException("Worker binder failed", e);
                }
                accepted = worker;
                Arrays.fill(challenge, (byte) 0);
                challenge = null;
                lifetime = null;
                claimed = false;
                claimantPid = 0;
                handler.removeCallbacks(expiry);
                WorkerHandshakeProvider.class.notifyAll();
                return result;
            }
            throw new SecurityException("Unexpected worker handshake phase");
        }
    }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { throw new UnsupportedOperationException(); }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
