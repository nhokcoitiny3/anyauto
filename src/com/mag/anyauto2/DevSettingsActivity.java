package com.mag.anyauto2;

import android.app.Activity;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class DevSettingsActivity extends Activity {
    private TextView status;
    private Button grantNow, workerEnable, toggle, off;
    private CheckBox usb;
    private final Shell.Listener shellListener = this::refresh;
    private final ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) { refresh(); DevWidget.updateAll(DevSettingsActivity.this); }
    };
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("Developer options");
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = Ui.dp(this, 16);
        layout.setPadding(padding, padding, padding, padding);
        status = new TextView(this);
        layout.addView(status);
        CheckBox grant = new CheckBox(this);
        grant.setText("Cho phép AnyAuto tự cấp quyền cài đặt bảo mật qua ADB sau khi ghép đôi");
        grant.setChecked(SecureSettingsGrant.consent(this));
        grant.setOnCheckedChangeListener((button, checked) -> {
            SecureSettingsGrant.setConsent(this, checked);
        });
        layout.addView(grant);
        grantNow = new Button(this);
        grantNow.setText("Cấp quyền qua Wireless ADB");
        grantNow.setOnClickListener(v -> {
            grantNow.setEnabled(false);
            status.setText("Đang yêu cầu cấp quyền qua ADB…");
            Shell.init(this);
            Shell.grantSecureSettingsNow(result -> {
                grantNow.setEnabled(true);
                android.widget.Toast.makeText(this, result, android.widget.Toast.LENGTH_LONG).show();
                refresh();
            });
        });
        layout.addView(grantNow);
        workerEnable = new Button(this);
        workerEnable.setText("Bật Tùy chọn nhà phát triển qua worker Advanced");
        workerEnable.setOnClickListener(v -> {
            workerEnable.setEnabled(false);
            status.setText("Đang yêu cầu worker shell bật Developer options…");
            Shell.init(this);
            Shell.enableDeveloperOptionsNow(result -> {
                android.widget.Toast.makeText(this, result, android.widget.Toast.LENGTH_LONG).show();
                refresh();
            });
        });
        layout.addView(workerEnable);
        toggle = new Button(this);
        toggle.setText("Bật Tùy chọn nhà phát triển");
        toggle.setOnClickListener(v -> DevToggle.set(this, 1, () -> { refresh(); DevWidget.updateAll(this); }));
        layout.addView(toggle);
        off = new Button(this);
        off.setText("Tắt Tùy chọn nhà phát triển");
        off.setOnClickListener(v -> DevToggle.set(this, 0, () -> { refresh(); DevWidget.updateAll(this); }));
        layout.addView(off);
        usb = new CheckBox(this);
        usb.setText("Bật / tắt kèm Gỡ lỗi USB");
        usb.setChecked(getSharedPreferences("dev_toggle", 0).getBoolean("usb", false));
        usb.setOnCheckedChangeListener((button, checked) -> getSharedPreferences("dev_toggle", 0).edit().putBoolean("usb", checked).apply());
        layout.addView(usb);
        TextView note = new TextView(this);
        note.setText("Trạng thái được đọc từ Android; một số phiên bản hoặc thiết bị có thể không cho ứng dụng đọc đúng. Tắt tùy chọn nhà phát triển có thể ngắt Wireless debugging và Advanced.");
        layout.addView(note);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(layout);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            int top, bottom;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars());
                top = bars.top; bottom = bars.bottom;
            } else { top = insets.getSystemWindowInsetTop(); bottom = insets.getSystemWindowInsetBottom(); }
            v.setPadding(0, top, 0, bottom); return insets;
        });
        setContentView(scroll);
    }
    @Override protected void onResume() {
        super.onResume();
        Shell.init(this);
        Shell.addListener(shellListener);
        getContentResolver().registerContentObserver(Settings.Global.getUriFor(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED), false, observer);
        refresh();
    }
    @Override protected void onPause() { Shell.removeListener(shellListener); getContentResolver().unregisterContentObserver(observer); super.onPause(); }
    private void refresh() {
        DevToggle.IO.execute(() -> {
            boolean permission = DevToggle.allowed(this);
            int value = DevToggle.read(this);
            boolean blocked = SecureSettingsGrant.policyBlocked(this);
            runOnUiThread(() -> {
                status.setText((permission ? "Đã cấp quyền" : "Chưa cấp quyền")
                        + (blocked ? "\nAndroid từ chối lệnh cấp quyền trên thiết bị này. Worker Advanced vẫn có thể hoạt động." : "")
                        + "\nTrạng thái Android trả về: " + (value > 0 ? "Bật" : "Không xác minh được"));
                toggle.setEnabled(permission);
                off.setEnabled(permission);
                usb.setEnabled(permission);
                workerEnable.setEnabled(!permission && Shell.workerAlive());
                grantNow.setText(blocked ? "Thử lại cấp quyền qua Wireless ADB" : "Cấp quyền qua Wireless ADB");
            });
        });
    }
}
