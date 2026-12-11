package com.mag.anyauto2;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Manual transport diagnostic, kept separate until the worker is verified on devices. */
public final class WirelessSetupActivity extends Activity {
    private TextView status;
    private volatile boolean destroyed;
    private final Shell.Listener shellListener = () -> { if (!destroyed) status.setText(Shell.detail()); };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("Wireless ADB");
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (16 * getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding, padding, padding);
        TextView instructions = new TextView(this);
        instructions.setText("Wireless ADB grants broad device control. Enable Wireless debugging, tap Pair and enter the six-digit code in the notification. AnyAuto will then try to connect and start Advanced automatically.");
        layout.addView(instructions);
        Button settings = new Button(this);
        settings.setText("Open Developer options");
        settings.setOnClickListener(v -> {
            try { startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)); }
            catch (RuntimeException e) { status.setText("Open Developer options in Settings."); }
        });
        layout.addView(settings);
        Button notification = new Button(this);
        notification.setText("1. Pair from notification");
        notification.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 4108);
                return;
            }
            if (!WirelessPairNotification.available(this)) {
                status.setText("Pairing notifications are blocked. Enable the Wireless ADB pairing notification channel in app settings.");
                return;
            }
            WirelessPairNotification.show(this);
            status.setText("Open Wireless debugging pairing in Settings, then enter the six-digit code in the notification.");
        });
        layout.addView(notification);
        CheckBox grant = new CheckBox(this);
        grant.setText("Allow AnyAuto to grant itself secure settings access through ADB for Developer options controls");
        grant.setChecked(SecureSettingsGrant.consent(this));
        grant.setOnCheckedChangeListener((button, checked) -> SecureSettingsGrant.setConsent(this, checked));
        layout.addView(grant);
        Button automatic = new Button(this);
        automatic.setText("Retry connection");
        automatic.setOnClickListener(v -> { Shell.init(this); Shell.startRequested(); status.setText(Shell.detail()); });
        layout.addView(automatic);
        status = new TextView(this);
        layout.addView(status);
        LinearLayout advanced = new LinearLayout(this);
        advanced.setOrientation(LinearLayout.VERTICAL);
        advanced.setVisibility(android.view.View.GONE);
        Button more = new Button(this);
        more.setText("Advanced options");
        more.setOnClickListener(v -> advanced.setVisibility(advanced.getVisibility() == android.view.View.GONE
                ? android.view.View.VISIBLE : android.view.View.GONE));
        layout.addView(more);
        layout.addView(advanced);
        Button diagnostics = new Button(this);
        diagnostics.setText("View pairing diagnostics");
        diagnostics.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                .setTitle("Pairing diagnostics").setMessage(PairDiagnostics.read(this))
                .setPositiveButton("Close", null).show());
        advanced.addView(diagnostics);
        Button resetIdentity = new Button(this);
        resetIdentity.setText("Reset ADB identity");
        resetIdentity.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                .setTitle("Reset ADB identity?")
                .setMessage("This removes AnyAuto's saved ADB identity and closes the app. You must pair again. Android may retain the old paired entry; remove it in Wireless debugging settings if needed.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Reset and close", (dialog, which) -> new Thread(() -> {
                    try {
                        WirelessAdbIdentity.reset(this);
                        android.os.Process.killProcess(android.os.Process.myPid());
                    } catch (Exception e) {
                        runOnUiThread(() -> status.setText("Could not reset the ADB identity. Try again."));
                    }
                }, "reset-adb-identity").start()).show());
        advanced.addView(resetIdentity);
        CheckBox restore = new CheckBox(this);
        restore.setText("Try to restore Wireless debugging when starting (requires secure settings permission)");
        restore.setChecked(WirelessDebuggingRecovery.enabled(this));
        restore.setOnCheckedChangeListener((button, checked) -> WirelessDebuggingRecovery.setEnabled(this, checked));
        advanced.addView(restore);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(layout);
        scroll.setClipToPadding(false);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            int top, bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars());
                top = bars.top; bottom = bars.bottom;
            } else {
                top = insets.getSystemWindowInsetTop(); bottom = insets.getSystemWindowInsetBottom();
            }
            view.setPadding(0, top, 0, bottom);
            return insets;
        });
        setContentView(scroll);
        if (Build.VERSION.SDK_INT < 30) {
            notification.setEnabled(false); automatic.setEnabled(false);
            status.setText("Wireless debugging requires Android 11 or newer.");
        }
    }

    @Override protected void onResume() {
        super.onResume();
        Shell.init(this);
        Shell.addListener(shellListener);
        status.setText(Shell.detail());
    }

    @Override protected void onPause() {
        Shell.removeListener(shellListener);
        super.onPause();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != 4108) return;
        if (results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (!WirelessPairNotification.available(this)) {
                status.setText("Pairing notifications are blocked. Enable the Wireless ADB pairing notification channel in app settings.");
                return;
            }
            WirelessPairNotification.show(this);
            status.setText("Open pairing in Settings, then enter the six-digit code in the notification.");
        } else {
            status.setText("Notifications are disabled. Allow them to pair while Settings stays open.");
        }
    }

    @Override protected void onDestroy() {
        destroyed = true;
        super.onDestroy();
    }
}
