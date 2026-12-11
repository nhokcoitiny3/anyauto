package com.mag.anyauto2;

import android.app.Activity;
import android.os.Bundle;

/** Shortcut yêu cầu Activity; không hiển thị giao diện. */
public final class DevShortcutActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        DevToggle.toggle(this, () -> DevWidget.updateAll(this));
        finish();
    }
}
