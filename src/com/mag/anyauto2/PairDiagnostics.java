package com.mag.anyauto2;

import android.content.Context;

/** Bounded diagnostic: stage and approved exception types only, never messages or values. */
final class PairDiagnostics {
    private static final String PREFS = "pair_diagnostics";
    private static final String LAST = "last";
    private static final String GRANT = "secure_settings_grant";

    static void record(Context c, String stage, Throwable error) {
        record(c, LAST, stage, error);
    }
    static void grantRecord(Context c, String stage, Throwable error) {
        record(c, GRANT, stage, error);
    }
    private static void record(Context c, String key, String stage, Throwable error) {
        StringBuilder text = new StringBuilder("Time: ").append(new java.util.Date()).append("\nStage: ").append(stage).append("\nAndroid API: ")
                .append(android.os.Build.VERSION.SDK_INT).append("\nAPK SHA-256 prefix: ").append(apkHash(c)).append("\nException types:");
        java.util.ArrayDeque<Throwable> queue = new java.util.ArrayDeque<>();
        java.util.Set<Throwable> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
        queue.add(error);
        while (!queue.isEmpty() && seen.size() < 12) {
            Throwable t = queue.remove();
            if (!seen.add(t)) continue;
            String name = t.getClass().getName();
            if (!(name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("android.")
                    || name.startsWith("org.conscrypt.") || name.startsWith("io.github.muntashirakon.adb."))) name = "other";
            text.append("\n").append(name);
            if (t instanceof javax.net.ssl.SSLException && t.getMessage() != null) {
                String message = t.getMessage().toLowerCase(java.util.Locale.ROOT);
                if (message.contains("no suitable signature algorithm")) text.append(" [no suitable signature algorithm]");
                else if (message.contains("unsupported private key")) text.append(" [unsupported private key]");
                else if (message.contains("certificate required")) text.append(" [certificate required]");
                else if (message.contains("handshake failure")) text.append(" [handshake failure]");
            }
            int frames = 0;
            for (StackTraceElement frame : t.getStackTrace()) {
                String cls = frame.getClassName();
                if (cls.startsWith("com.mag.anyauto2.") || cls.startsWith("io.github.muntashirakon.adb.")
                        || cls.startsWith("org.conscrypt.") || cls.startsWith("android.security.keystore")) {
                    text.append("\n  ").append(cls).append('.').append(frame.getMethodName())
                            .append(':').append(frame.getLineNumber());
                    if (++frames == 3) break;
                }
            }
            if (t.getCause() != null) queue.add(t.getCause());
            for (Throwable suppressed : t.getSuppressed()) queue.add(suppressed);
        }
        c.getSharedPreferences(PREFS, 0).edit().putString(key, text.toString()).apply();
        android.util.Log.w("AnyAuto", "Pair diagnostic: " + text.toString().replace('\n', ' '));
    }
    private static String apkHash(Context c) {
        try (java.io.InputStream in = new java.io.FileInputStream(c.getApplicationInfo().sourceDir)) {
            java.security.MessageDigest hash = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[16384];
            int n;
            while ((n = in.read(buffer)) != -1) hash.update(buffer, 0, n);
            byte[] digest = hash.digest();
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < 8; i++) out.append(String.format(java.util.Locale.ROOT, "%02x", digest[i] & 255));
            return out.toString();
        } catch (Exception e) { return "unavailable"; }
    }
    static void success(Context c, String stage) {
        writeSuccess(c, LAST, stage);
    }
    static void grantSuccess(Context c, String stage) { writeSuccess(c, GRANT, stage); }
    private static void writeSuccess(Context c, String key, String stage) {
        c.getSharedPreferences(PREFS, 0).edit().putString(key,
                "Time: " + new java.util.Date() + "\nStage: " + stage + "\nAndroid API: " + android.os.Build.VERSION.SDK_INT
                + "\nAPK SHA-256 prefix: " + apkHash(c) + "\nCompleted; later stages may still fail.").apply();
    }
    static String read(Context c) {
        android.content.SharedPreferences prefs = c.getSharedPreferences(PREFS, 0);
        String latest = prefs.getString(LAST, "No pairing error recorded.");
        String grant = prefs.getString(GRANT, null);
        return grant == null ? latest : latest + "\n\nSecure-settings diagnostic:\n" + grant;
    }
    private PairDiagnostics() { }
}
