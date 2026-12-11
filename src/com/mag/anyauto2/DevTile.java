package com.mag.anyauto2;

import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

public final class DevTile extends TileService {
    private final ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) { refresh(); }
    };
    @Override public void onStartListening() {
        super.onStartListening();
        getContentResolver().registerContentObserver(Settings.Global.getUriFor(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED), false, observer);
        refresh();
    }
    @Override public void onStopListening() { getContentResolver().unregisterContentObserver(observer); super.onStopListening(); }
    private void refresh() {
        DevToggle.IO.execute(() -> {
            int value = DevToggle.read(this);
            new Handler(Looper.getMainLooper()).post(() -> {
                Tile tile = getQsTile();
                if (tile != null) { tile.setState(value < 0 ? Tile.STATE_UNAVAILABLE : Tile.STATE_ACTIVE); tile.updateTile(); }
            });
        });
    }
    @Override public void onClick() { super.onClick(); DevToggle.toggle(this, () -> { refresh(); DevWidget.updateAll(this); }); }
}
