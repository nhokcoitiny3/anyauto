package com.mag.anyauto2;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.widget.Toast;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Truy cập setting được tuần tự hóa để tránh hai thao tác ghi đồng thời. */
final class DevToggle {
    static final ExecutorService IO = Executors.newSingleThreadExecutor();
    static boolean allowed(Context c) { return c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED; }
    // Android documents that third-party reads of this setting may be masked to zero.
    // Zero therefore cannot safely be interpreted as OFF.
    static int read(Context c) { return Settings.Global.getInt(c.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0 ? 1 : -1; }
    static void toggle(Context context, Runnable done) {
        toggleOrSet(context, -1, done);
    }
    static void set(Context context, int value, Runnable done) {
        toggleOrSet(context, value, done);
    }
    private static void toggleOrSet(Context context, int requested, Runnable done) {
        Context c = context.getApplicationContext();
        IO.execute(() -> {
            try {
                if (!allowed(c)) throw new SecurityException();
                int observed = read(c);
                if (requested < 0 && observed < 0) {
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> Toast.makeText(c, "Không xác minh được trạng thái; mở Developer options trong AnyAuto", Toast.LENGTH_LONG).show());
                    return;
                }
                int value = requested < 0 ? 0 : requested;
                // Người dùng tắt thủ công: không để cơ chế phục hồi bật lại ngay.
                if (value == 0) WirelessDebuggingRecovery.setEnabled(c, false);
                if (!Settings.Global.putInt(c.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, value))
                    throw new IllegalStateException();
                if (c.getSharedPreferences("dev_toggle", 0).getBoolean("usb", false))
                    if (!Settings.Global.putInt(c.getContentResolver(), Settings.Global.ADB_ENABLED, value)) throw new IllegalStateException();
            } catch (SecurityException e) {
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> Toast.makeText(c, "Chưa cấp quyền", Toast.LENGTH_SHORT).show());
            } catch (RuntimeException e) {
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> Toast.makeText(c, "Không thể thay đổi cài đặt", Toast.LENGTH_SHORT).show());
            } finally { if (done != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(done); }
        });
    }
    private DevToggle() { }
}
