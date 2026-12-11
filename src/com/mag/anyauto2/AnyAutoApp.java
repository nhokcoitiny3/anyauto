package com.mag.anyauto2;

import android.app.Application;

/** Installs diagnostics before either the phone activity or Android Auto service is created. */
public final class AnyAutoApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        CrashLog.install(this);
        android.content.pm.ShortcutManager shortcuts = getSystemService(android.content.pm.ShortcutManager.class);
        if (shortcuts != null) {
            android.content.Intent intent = new android.content.Intent(this, DevShortcutActivity.class)
                    .setAction(android.content.Intent.ACTION_VIEW);
            android.content.pm.ShortcutInfo shortcut = new android.content.pm.ShortcutInfo.Builder(this, "dev_toggle")
                    .setShortLabel(getString(R.string.dev_shortcut))
                    .setIcon(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_shell))
                    .setIntent(intent).build();
            try { shortcuts.addDynamicShortcuts(java.util.Collections.singletonList(shortcut)); } catch (RuntimeException ignored) { }
        }
    }
}
