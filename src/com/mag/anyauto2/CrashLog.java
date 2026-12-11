package com.mag.anyauto2;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Small persistent crash journal. It works without ADB and is deliberately kept private to app. */
public final class CrashLog {
    private static final String NAME = "anyauto-crash.log";
    private static final int MAX_BYTES = 192 * 1024;
    private static volatile boolean installed;
    private static Context app;

    private CrashLog() { }

    static synchronized void install(Context context) {
        app = context.getApplicationContext();
        if (installed) return;
        installed = true;
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            record("Uncaught exception on " + thread.getName(), error);
            if (previous != null) previous.uncaughtException(thread, error);
        });
    }

    /** Records caught boundaries too, so a car-host failure can be correlated with the UI report. */
    public static void record(String where, Throwable error) {
        Context c = app;
        if (c == null) return;
        try {
            StringWriter stack = new StringWriter();
            error.printStackTrace(new PrintWriter(stack));
            String header = "\n--- " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                    .format(new Date()) + " ---\n"
                    + where + "\n"
                    + "device=" + Build.MANUFACTURER + " " + Build.MODEL
                    + ", sdk=" + Build.VERSION.SDK_INT + ", thread=" + Thread.currentThread().getName() + "\n";
            append(c, header + stack);
        } catch (Throwable ignored) {
            // Never let diagnostics hide or replace the original crash.
        }
    }

    static boolean has(Context c) {
        return file(c).length() > 0;
    }

    static String read(Context c) {
        try {
            byte[] data = java.nio.file.Files.readAllBytes(file(c).toPath());
            return new String(data, StandardCharsets.UTF_8);
        } catch (Throwable e) {
            return "Unable to read crash report: " + e;
        }
    }

    static void clear(Context c) {
        try { file(c).delete(); } catch (SecurityException ignored) { }
    }

    private static synchronized void append(Context c, String text) throws Exception {
        File f = file(c);
        byte[] next = text.getBytes(StandardCharsets.UTF_8);
        if (f.length() + next.length > MAX_BYTES) {
            // Preserve the most recent half of the old report, then begin a fresh entry.
            String old = read(c);
            byte[] keep = old.substring(Math.max(0, old.length() / 2)).getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream out = new FileOutputStream(f, false)) { out.write(keep); }
        }
        try (FileOutputStream out = new FileOutputStream(f, true)) { out.write(next); }
    }

    private static File file(Context c) {
        return new File(c.getFilesDir(), NAME);
    }
}
