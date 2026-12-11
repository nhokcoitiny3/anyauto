package com.mag.anyauto2;

import android.os.Process;

import java.io.DataInputStream;
import java.io.File;
import java.io.OutputStream;
import java.util.Arrays;

/**
 * Short-lived shell entry point. It forwards the one-time nonce through an anonymous pipe to a
 * separate-session worker, then exits before adbd can tie the worker lifetime to its transport.
 */
public final class WirelessWorkerSupervisor {
    private static boolean allowedPackage(String value) {
        return "com.mag.anyauto2".equals(value) || "com.mag.anyauto2.test".equals(value)
                || "com.mag.anyauto2.oem".equals(value);
    }

    public static void main(String[] args) throws Exception {
        if (Process.myUid() != Process.SHELL_UID || args.length != 1 || !allowedPackage(args[0]))
            throw new SecurityException("Expected shell supervisor");
        byte[] nonce = new byte[32];
        try {
            new DataInputStream(System.in).readFully(nonce);
            String classPath = System.getenv("CLASSPATH");
            if (classPath == null || classPath.isEmpty()) throw new IllegalStateException("Missing class path");
            File setsid = new File("/system/bin/setsid");
            File appProcess = new File("/system/bin/app_process");
            if (!setsid.canExecute() || !appProcess.canExecute()) {
                markLauncherUnavailable();
                return;
            }
            ProcessBuilder child = new ProcessBuilder(setsid.getPath(), appProcess.getPath(), "/system/bin",
                    "com.mag.anyauto2.WirelessWorkerMain", args[0]);
            child.environment().put("CLASSPATH", classPath);
            child.redirectOutput(ProcessBuilder.Redirect.to(new File("/dev/null")));
            child.redirectError(ProcessBuilder.Redirect.to(new File("/dev/null")));
            try {
                java.lang.Process process = child.start();
                try (OutputStream stdin = process.getOutputStream()) {
                    stdin.write(nonce);
                    stdin.flush();
                }
                System.out.println("ANYAUTO_STAGE:supervisor_spawned");
                System.out.flush();
            } catch (java.io.IOException e) {
                markLauncherUnavailable();
            }
        } finally {
            Arrays.fill(nonce, (byte) 0);
        }
    }

    private static void markLauncherUnavailable() {
        System.out.println("ANYAUTO_STAGE:error_launcher");
        System.out.flush();
    }

    private WirelessWorkerSupervisor() { }
}
