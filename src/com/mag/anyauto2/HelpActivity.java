package com.mag.anyauto2;

import android.app.ActionBar;
import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Help: set-up, what happens while in the car, the limits. */
public final class HelpActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle("Help");
        ActionBar ab = getActionBar();
        if (ab != null) ab.setDisplayHomeAsUpEnabled(true);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(8), dp(16), dp(16));
        boolean oem = MainActivity.isOemFlavor(this);

        heading(col, "Set up");
        para(col, "1. For Advanced, open Wireless ADB setup, enable Wireless debugging in Developer options and pair using the code. Android 11 or newer is required. You can use Standard mode without debugging.");
        para(col, oem
                ? "2. This OEM system-image build is installed and updated by the device manufacturer. Follow the OEM's Android Auto and OTA instructions."
                : "2. For a car, install AnyAuto with UnknownAuto: Android Auto only runs apps installed from Google Play. The desktop head unit doesn't check.");
        para(col, "3. Choose the apps for the car. Try shows an app at car size on this phone.");
        para(col, "4. In the car, open AnyAuto and pick an app. AnyAuto's navigation bar runs down the left of the car screen: Back, Apps, Keyboard, Close and Hide. To have it on the right, choose ⋮ → Navigation bar side.");

        heading(col, "While an app is on the car screen");
        para(col, "On many phones the car screen runs on its own and the phone is left alone: lock it or use it as usual. Where the car screen would sleep with the phone (Android 17 on a Pixel, for example), the phone stays awake with its screen off. The power button still puts it to sleep; the car screen then pauses until you tap it. When Android Auto stops showing AnyAuto, the phone goes back to how it was.");
        para(col, "To use the phone at the same time, turn on ⋮ → Keep the phone's screen on.");
        para(col, "If your phone turns its screen straight back on, or goes to sleep, when AnyAuto turns it off, AnyAuto stops doing that so the screen doesn't flicker, and turns on Keep the phone's screen on for later drives.");
        para(col, "Tap a text field and the keyboard opens on the car screen. The Keyboard button opens it for the selected text field, or closes it. To type on the phone instead, choose ⋮ → Keyboard → On the phone; the phone's screen then stays on.");
        para(col, "Back is the app's own Back. Apps goes to the apps grid. Close closes the app, like swiping it away in Recents. Hide gives the app the whole width; the bar button at the top right of the car screen brings the bar back.");
        para(col, "That bar button is Android Auto's own: it floats over the app until it hides, and a tap on the screen shows it again. To keep it out of the app's way, turn off ⋮ → Full screen in the car.");

        heading(col, "Cars without a touch screen");
        para(col, "With a rotary knob or a touchpad, select Android Auto's pan button (✥) at the bottom right and press: a ring, AnyAuto's pointer, appears. Push the knob to move it; quick pushes go further. Press the knob to click where the ring is, and press the pan button again for the next click.");
        para(col, "Push past the top or bottom edge to scroll. Push the ring into the navigation bar and it lands on a button; up and down go from button to button. The car's Back button is the app's Back, and once you have used the pointer, Android Auto's buttons include Apps too.");
        para(col, "After 10 seconds without the knob, Android Auto hides its buttons and the ring goes away. The next press of the pan button then clicks nothing; press it again to bring the ring back.");

        heading(col, oem ? "System image updates" : "Updates");
        para(col, oem
                ? "This build does not download or install updates itself. Updates must be delivered by the device manufacturer through its signed image or OTA process."
                : "When you open AnyAuto, it looks for a new version on GitHub. When one is ready, tap Update on the Home screen, then Install in UnknownAuto, so Android Auto keeps accepting AnyAuto. Nothing runs in the background. Turn it off with ⋮ → Check for updates automatically.");

        heading(col, "Limits");
        para(col, "Apps that protect their windows (banking, DRM video, incognito tabs) show black.");
        para(col, "The Keyboard button needs Android 11 or newer.");
        para(col, "Apps on the car screen skip the phone's lock.");
        para(col, "While AnyAuto is on the car screen, use View car screen on the phone to see and control that same live display. Closing the phone view does not stop the car.");

        if (!oem) {
            Button ua = Ui.textButton(this, MainActivity.unknownAutoLabel(this));
            ua.setOnClickListener(v -> MainActivity.openUnknownAuto(this));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(16);
            col.addView(ua, lp);
        }

        ScrollView scroll = new ScrollView(this);
        scroll.addView(col);
        scroll.setClipToPadding(false);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(WindowInsets.Type.systemBars()).top
                    : insets.getSystemWindowInsetTop();
            int bottom = Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(WindowInsets.Type.systemBars()).bottom
                    : insets.getSystemWindowInsetBottom();
            v.setPadding(0, top, 0, bottom);
            return insets;
        });
        setContentView(scroll);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void heading(LinearLayout col, String s) {
        TextView t = Ui.text(this, s, 16, true, Ui.text(this));
        t.setPadding(0, dp(20), 0, dp(4));
        col.addView(t);
    }

    private void para(LinearLayout col, String s) {
        TextView t = Ui.text(this, s, 14, false, Ui.text2(this));
        t.setPadding(0, dp(4), 0, dp(4));
        t.setLineSpacing(0, 1.15f);
        col.addView(t);
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }
}
