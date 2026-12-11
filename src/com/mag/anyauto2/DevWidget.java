package com.mag.anyauto2;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

public final class DevWidget extends AppWidgetProvider {
    @Override public void onUpdate(Context c, AppWidgetManager manager, int[] ids) { updateAll(c); }
    @Override public void onReceive(Context c, Intent i) {
        super.onReceive(c, i);
    }
    static void updateAll(Context c) {
        Context app = c.getApplicationContext();
        DevToggle.IO.execute(() -> {
            int state = DevToggle.read(app);
            RemoteViews views = new RemoteViews(app.getPackageName(), R.layout.dev_widget);
            views.setTextViewText(R.id.dev_widget_button, state < 0 ? "Developer options: không xác minh" : "Developer options: ON");
            Intent action = new Intent(app, DevWidgetAction.class);
            views.setOnClickPendingIntent(R.id.dev_widget_button, PendingIntent.getBroadcast(app, 0, action, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            AppWidgetManager.getInstance(app).updateAppWidget(new ComponentName(app, DevWidget.class), views);
        });
    }
}
