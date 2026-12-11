package com.mag.anyauto2.car;

import android.content.ComponentName;
import android.content.pm.PackageManager;

import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.Screen;
import androidx.car.app.constraints.ConstraintManager;
import androidx.car.app.model.Action;
import androidx.car.app.model.ActionStrip;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.GridItem;
import androidx.car.app.model.GridTemplate;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.MessageTemplate;
import androidx.car.app.model.Template;
import androidx.core.graphics.drawable.IconCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import com.mag.anyauto2.Apps;
import com.mag.anyauto2.Mirror;
import com.mag.anyauto2.Prefs;
import com.mag.anyauto2.R;

import java.util.List;

/**
 * The apps chosen on the phone, as a grid by name; "Open" under the one on the display now. A
 * tap shows the app on the mirror screen below. Header: Back when an app is on the display
 * (back to it), the app icon on first use.
 */
final class AppsScreen extends Screen {
    // small icons: the whole template goes over binder in one parcel
    private static final int ICON_PX = 96;
    private final Mirror mirror;
    private int targetSlot = 0; // 0 = Bên Trái, 1 = Bên Phải

    AppsScreen(CarContext c, Mirror mirror) {
        this(c, mirror, -1);
    }

    AppsScreen(CarContext c, Mirror mirror, int initialSlot) {
        super(c);
        this.mirror = mirror;
        if (initialSlot == 0 || initialSlot == 1) {
            targetSlot = initialSlot;
        } else if (Prefs.splitMode(c) && mirror.currentApp() != null && mirror.currentAppRight() == null) {
            targetSlot = 1;
        }
        getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override
            public void onStart(@NonNull LifecycleOwner owner) {
                // the grid is part of using AnyAuto: keep the phone dark while it shows
                mirror.hold(true);
                // apps ticked on the phone meanwhile
                invalidate();
            }

            @Override
            public void onStop(@NonNull LifecycleOwner owner) {
                mirror.hold(false);
            }
        });
    }

    @NonNull
    @Override
    public Template onGetTemplate() {
        CarContext c = getCarContext();
        List<Apps.App> apps = Apps.chosen(c);
        if (apps.isEmpty()) {
            return new MessageTemplate.Builder(
                    "No apps chosen yet.\nOpen AnyAuto on the phone and tick the apps for the car.")
                    .setTitle("AnyAuto")
                    .setHeaderAction(Action.APP_ICON)
                    .setIcon(CarIcon.APP_ICON)
                    .build();
        }
        boolean isSplit = Prefs.splitMode(c);
        ComponentName openLeft = mirror.currentApp();
        ComponentName openRight = mirror.currentAppRight();

        ActionStrip.Builder strip = new ActionStrip.Builder();
        strip.addAction(new Action.Builder()
                .setTitle(isSplit ? "Chia Đôi" : "Toàn Màn")
                .setOnClickListener(() -> {
                    // A layout switch starts clean so old virtual-display frames cannot corrupt
                    // or stall the new geometry.
                    mirror.setSplitModeAndReset(!isSplit, false);
                    invalidate();
                })
                .build());

        int limit = c.getCarService(ConstraintManager.class)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID);
        PackageManager pm = c.getPackageManager();
        ItemList.Builder list = new ItemList.Builder();
        int added = 0;

        CarIcon iconSwap = new CarIcon.Builder(IconCompat.createWithResource(c, R.drawable.ic_apps)).build();

        // Tùy chọn chọn bên và hoán đổi 2 bên (Back & Đóng đã chuyển xuống thanh dưới từng màn hình)
        if (isSplit) {
            if (added < limit) {
                list.addItem(new GridItem.Builder()
                        .setTitle(targetSlot == 0 ? "Mở vào: ◀ Trái" : "Mở vào: Phải ▶")
                        .setText("Chạm để đổi bên mở app")
                        .setImage(iconSwap)
                        .setOnClickListener(() -> {
                            targetSlot = (targetSlot == 0) ? 1 : 0;
                            invalidate();
                        })
                        .build());
                added++;
            }
            if (openLeft != null && openRight != null && added < limit) {
                list.addItem(new GridItem.Builder()
                        .setTitle("Đổi 2 Bên ⇄")
                        .setText("Hoán đổi Trái ⇄ Phải")
                        .setImage(iconSwap)
                        .setOnClickListener(() -> {
                            mirror.swapApps();
                            invalidate();
                        })
                        .build());
                added++;
            }
        }

        // Danh sách ứng dụng
        for (int i = 0; i < apps.size() && added < limit; i++) {
            Apps.App a = apps.get(i);
            CarIcon icon = new CarIcon.Builder(IconCompat.createWithBitmap(Apps.bitmap(a.icon(pm), ICON_PX))).build();
            GridItem.Builder item = new GridItem.Builder()
                    .setTitle(a.label)
                    .setImage(icon, GridItem.IMAGE_TYPE_LARGE);

            if (isSplit) {
                if (a.component.equals(openLeft)) {
                    item.setText("◀ Đang mở Trái (Xem)");
                    item.setOnClickListener(() -> getScreenManager().pop());
                } else if (a.component.equals(openRight)) {
                    item.setText("▶ Đang mở Phải (Xem)");
                    item.setOnClickListener(() -> getScreenManager().pop());
                } else {
                    item.setText(targetSlot == 0 ? "◀ Mở vào Trái" : "▶ Mở vào Phải");
                    item.setOnClickListener(() -> {
                        if (targetSlot == 0) {
                            Prefs.setLast(c, a.component);
                            mirror.open(a.component);
                        } else {
                            Prefs.setLastRight(c, a.component);
                            mirror.openRight(a.component);
                        }
                        getScreenManager().pop();
                    });
                }
            } else {
                if (a.component.equals(openLeft)) {
                    item.setText("Đang mở (Xem)");
                    item.setOnClickListener(() -> getScreenManager().pop());
                } else {
                    item.setText("Mở ứng dụng");
                    item.setOnClickListener(() -> {
                        Prefs.setLast(c, a.component);
                        mirror.open(a.component);
                        getScreenManager().pop();
                    });
                }
            }

            list.addItem(item.build());
            added++;
        }

        return new GridTemplate.Builder()
                .setTitle(isSplit ? ("Apps (" + (targetSlot == 0 ? "Mục tiêu: Trái" : "Mục tiêu: Phải") + ")") : "Apps")
                .setHeaderAction((openLeft != null || openRight != null) ? Action.BACK : Action.APP_ICON)
                .setActionStrip(strip.build())
                .setSingleList(list.build())
                .build();
    }
}
