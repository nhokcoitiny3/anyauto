package com.mag.anyauto2;

import android.os.Build;
import android.content.Context;
import java.security.PrivateKey;
import java.security.Security;
import java.security.cert.Certificate;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import io.github.muntashirakon.adb.AbsAdbConnectionManager;
import io.github.muntashirakon.adb.AdbStream;
import org.conscrypt.Conscrypt;

/** Experimental local-only ADB transport. All operations must run off the main thread. */
final class WirelessAdbClient extends AbsAdbConnectionManager {
    private static boolean allowedPackage(String packageName) {
        return "com.mag.anyauto2".equals(packageName) || "com.mag.anyauto2.test".equals(packageName)
                || "com.mag.anyauto2.oem".equals(packageName);
    }
    private final PrivateKey key;
    private final Certificate certificate;
    private volatile String grantDiagnostic = "unavailable";
    String grantDiagnostic() { return grantDiagnostic; }

    WirelessAdbClient(Context context) throws Exception {
        if (Security.getProvider("Conscrypt") == null) {
            Security.insertProviderAt(Conscrypt.newProvider(), 1);
        }
        WirelessAdbIdentity identity = WirelessAdbIdentity.load(context);
        key = identity.key;
        certificate = identity.certificate;
        setApi(Build.VERSION.SDK_INT);
        setHostAddress("127.0.0.1");
        setTimeout(10, TimeUnit.SECONDS);
        setThrowOnUnauthorised(true);
    }

    @Override protected PrivateKey getPrivateKey() { return key; }
    @Override protected Certificate getCertificate() { return certificate; }
    @Override protected String getDeviceName() { return "AnyAuto"; }

    boolean pairLocal(int port, String code) throws Exception {
        if (port < 1 || port > 65535 || code == null || !code.matches("[0-9]{6}"))
            throw new IllegalArgumentException("Invalid pairing port or code");
        return pair("127.0.0.1", port, code);
    }

    boolean connectLocal(int port) throws Exception {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid ADB port");
        return isConnected() || connect("127.0.0.1", port);
    }

    AdbStream openWorker(String apk, String packageName) throws Exception {
        if (apk == null || !new java.io.File(apk).isAbsolute()) throw new IllegalArgumentException("Invalid APK path");
        if (!allowedPackage(packageName)) throw new IllegalArgumentException("Invalid package");
        String quoted = "'" + apk.replace("'", "'\\''") + "'";
        return openStream("shell:CLASSPATH=" + quoted
                + " exec app_process /system/bin com.mag.anyauto2.WirelessWorkerSupervisor " + packageName + " 2>&1");
    }

    /** Fixed command only; the caller must separately verify Android's permission state. */
    String grantSecureSettings(String packageName, int userId) throws Exception {
        if (!allowedPackage(packageName)) throw new IllegalArgumentException("Invalid package");
        if (userId < 0) throw new IllegalArgumentException("Invalid user");
        grantDiagnostic = "user=" + userId + " exit=unavailable";
        // Chỉ trả về các mã cố định; không đưa thông báo shell hay dữ liệu ADB vào log.
        AdbStream stream = openStream("shell:if [ \"$(id -u)\" != 2000 ]; then echo ANYAUTO_GRANT_UID; else "
                + "msg=$(pm grant --user " + userId + " " + packageName + " android.permission.WRITE_SECURE_SETTINGS 2>&1); rc=$?; "
                + "echo ANYAUTO_GRANT_EXIT_$rc; if [ \"$rc\" = 0 ]; then echo ANYAUTO_GRANT_OK; else case \"$msg\" in "
                + "*Shell*does*not*have*permission*access*user*) echo ANYAUTO_GRANT_USER_RESTRICTED;; "
                + "*INTERACT_ACROSS_USERS*) echo ANYAUTO_GRANT_CROSS_USER;; "
                + "*GRANT_RUNTIME_PERMISSIONS*) echo ANYAUTO_GRANT_SHELL_PERMISSION;; "
                + "*not*a*changeable*permission*type*) echo ANYAUTO_GRANT_NOT_CHANGEABLE;; "
                + "*has*not*requested*permission*) echo ANYAUTO_GRANT_NOT_REQUESTED;; "
                + "*managed*by*role*) echo ANYAUTO_GRANT_ROLE_MANAGED;; "
                + "*policy*fixed*permission*) echo ANYAUTO_GRANT_POLICY_FIXED;; "
                + "*SecurityException*|*denied*|*Denial*) echo ANYAUTO_GRANT_DENIED;; "
                + "*Unknown\\ package*|*not\\ found*) echo ANYAUTO_GRANT_PACKAGE;; "
                + "*) echo ANYAUTO_GRANT_PM_ERROR;; esac; fi; fi");
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        java.util.concurrent.atomic.AtomicBoolean timedOut = new java.util.concurrent.atomic.AtomicBoolean();
        timer.schedule(() -> { timedOut.set(true); try { stream.close(); } catch (Exception ignored) { } }, 10, TimeUnit.SECONDS);
        try {
            InputStream in = stream.openInputStream();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[256];
            while (output.size() < 1024) {
                int n = in.read(buffer);
                if (n < 0) break;
                output.write(buffer, 0, n);
                String text = new String(output.toByteArray(), StandardCharsets.UTF_8);
                for (String code : new String[] { "OK", "UID", "USER_RESTRICTED", "CROSS_USER", "SHELL_PERMISSION", "NOT_CHANGEABLE", "NOT_REQUESTED", "ROLE_MANAGED", "POLICY_FIXED", "DENIED", "PACKAGE", "PM_ERROR" })
                    if (text.contains("ANYAUTO_GRANT_" + code + "\n") || text.contains("ANYAUTO_GRANT_" + code + "\r\n")) {
                        java.util.regex.Matcher exit = java.util.regex.Pattern.compile("ANYAUTO_GRANT_EXIT_([0-9]{1,3})").matcher(text);
                        grantDiagnostic = "user=" + userId + " exit=" + (exit.find() ? exit.group(1) : "unavailable");
                        return code;
                    }
            }
            return timedOut.get() ? "TIMEOUT" : "NO_RESULT";
        } catch (java.io.IOException e) {
            if (timedOut.get()) return "TIMEOUT";
            throw e;
        } finally {
            timer.shutdownNow();
            stream.close();
        }
    }
}
