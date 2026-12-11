package com.mag.anyauto2;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;

/** Best-effort recovery, only on explicit user opt-in and with the actual permission. */
final class WirelessDebuggingRecovery {
    private static final String PREFS = "wireless_adb";
    private static final String OPT_IN = "restore_debugging";

    static boolean enabled(Context c) { return c.getSharedPreferences(PREFS, 0).getBoolean(OPT_IN, false); }
    static void setEnabled(Context c, boolean enabled) {
        c.getSharedPreferences(PREFS, 0).edit().putBoolean(OPT_IN, enabled).apply();
    }
    static boolean hasPermission(Context c) {
        return c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }
    /** True means settings were written, not that adbd or the network is available. */
    static boolean tryRestore(Context c) {
        if (Build.VERSION.SDK_INT < 30 || !enabled(c) || !hasPermission(c)) return false;
        try {
            if (!Settings.Global.putInt(c.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1)) return false;
            return Settings.Global.putInt(c.getContentResolver(), "adb_wifi_enabled", 1);
        } catch (SecurityException | IllegalArgumentException e) {
            return false;
        }
    }
    private WirelessDebuggingRecovery() { }
}
