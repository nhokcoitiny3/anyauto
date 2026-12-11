package com.mag.anyauto2;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;

/** Display Binder for the experimental shell worker, never published on its own. */
final class WorkerDisplayService extends DisplayService implements IBinder.DeathRecipient {
    private final int clientUid;
    private final IBinder clientLifetime;
    private boolean stopped;

    WorkerDisplayService(int clientUid, IBinder clientLifetime) throws RemoteException {
        super();
        if (Process.myUid() != Process.SHELL_UID || clientUid < Process.FIRST_APPLICATION_UID
                || clientLifetime == null || !clientLifetime.isBinderAlive()) {
            throw new SecurityException("Invalid worker identity or client");
        }
        this.clientUid = clientUid;
        this.clientLifetime = clientLifetime;
        clientLifetime.linkToDeath(this, 0);
        if (!clientLifetime.isBinderAlive()) {
            clientLifetime.unlinkToDeath(this, 0);
            throw new RemoteException("Client already dead");
        }
    }

    @Override
    public boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        // Interface descriptor discovery is non-privileged and is needed by the app's
        // rendezvous provider during publish; all service operations remain UID-gated.
        if (code == IBinder.INTERFACE_TRANSACTION) return super.onTransact(code, data, reply, flags);
        // Apply the check to every transaction, including future additions to the AIDL.
        if (Binder.getCallingUid() != clientUid) throw new SecurityException("Wrong client UID");
        synchronized (this) {
            if (stopped) throw new RemoteException("Worker stopped");
        }
        return super.onTransact(code, data, reply, flags);
    }

    @Override public void binderDied() {
        synchronized (this) {
            if (stopped) return;
            stopped = true;
        }
        // close() releases display, Surface and power resources. The worker owns this process.
        try { close(); } finally { Process.killProcess(Process.myPid()); }
    }
}
