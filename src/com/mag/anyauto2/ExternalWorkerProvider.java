package com.mag.anyauto2;

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import java.lang.reflect.Method;

/** Provider acquisition for an app_process worker not registered as an application process. */
final class ExternalWorkerProvider implements AutoCloseable {
    private final Object manager;
    private final Object provider;
    private final String authority;
    private final IBinder token = new Binder();

    ExternalWorkerProvider(String authority, int user) throws Exception {
        this.authority = authority;
        Class<?> activityManager = Class.forName("android.app.ActivityManager");
        manager = activityManager.getMethod("getService").invoke(null);
        Class<?> iface = Class.forName("android.app.IActivityManager");
        Method acquire = iface.getMethod("getContentProviderExternal", String.class, int.class, IBinder.class, String.class);
        Object holder = acquire.invoke(manager, authority, user, token, authority);
        if (holder == null) throw new IllegalStateException("Provider unavailable");
        provider = holder.getClass().getField("provider").get(holder);
        if (provider == null) throw new IllegalStateException("Provider unavailable");
    }
    Bundle call(String method, Bundle extras) throws Exception {
        Class<?> iface = Class.forName("android.content.IContentProvider");
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            android.content.AttributionSource source = new android.content.AttributionSource.Builder(Process.myUid())
                    .setPackageName("com.android.shell").build();
            Method call = iface.getMethod("call", android.content.AttributionSource.class, String.class, String.class, String.class, Bundle.class);
            return (Bundle) call.invoke(provider, source, authority, method, null, extras);
        }
        Method call = iface.getMethod("call", String.class, String.class, String.class, String.class, String.class, Bundle.class);
        return (Bundle) call.invoke(provider, "com.android.shell", null, authority, method, null, extras);
    }
    @Override public void close() {
        try {
            Class<?> iface = Class.forName("android.app.IActivityManager");
            iface.getMethod("removeContentProviderExternal", String.class, IBinder.class).invoke(manager, authority, token);
        } catch (Exception ignored) { }
    }
}
