package com.mag.anyauto2;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class DevWidgetAction extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent intent) {
        PendingResult pending = goAsync();
        DevToggle.toggle(c, () -> { DevWidget.updateAll(c); pending.finish(); });
    }
}
