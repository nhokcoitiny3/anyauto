package com.mag.anyauto2;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

/** Optional input bridge for Standard mode. It only acts after the user enables it in Settings. */
public final class StandardAccessibilityService extends AccessibilityService {
    private static volatile StandardAccessibilityService active;

    private Handler main;
    private GestureDescription.StrokeDescription currentStroke;
    private boolean inFlight;
    private int gestureGen;
    private float lastX, lastY;
    private boolean hasPendingMove, hasPendingUp, moved;
    private float pendingX, pendingY, upX, upY;

    static boolean ready() { return active != null; }

    static void back() {
        StandardAccessibilityService s = active;
        if (s != null) s.performGlobalAction(GLOBAL_ACTION_BACK);
    }

    static void event(MotionEvent e, int sourceW, int sourceH) {
        StandardAccessibilityService s = active;
        if (s == null || sourceW <= 0 || sourceH <= 0) return;
        final int action = e.getActionMasked();
        final float ex = e.getX();
        final float ey = e.getY();
        s.postEvent(action, ex, ey, sourceW, sourceH);
    }

    private void realScreenSize(Point out) {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowManager wm = getSystemService(WindowManager.class);
            if (wm != null) {
                Rect b = wm.getMaximumWindowMetrics().getBounds();
                if (b.width() > 0 && b.height() > 0) {
                    out.set(b.width(), b.height());
                    return;
                }
            }
        }
        DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        Display d = dm != null ? dm.getDisplay(Display.DEFAULT_DISPLAY) : null;
        if (d != null) {
            d.getRealSize(out);
            if (out.x > 0 && out.y > 0) return;
        }
        DisplayMetrics m = getResources().getDisplayMetrics();
        out.set(m.widthPixels, m.heightPixels);
    }

    private void postEvent(int action, float ex, float ey, int sourceW, int sourceH) {
        Handler h = main;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            main = h;
        }
        Point real = new Point();
        realScreenSize(real);
        int realW = Math.max(1, real.x);
        int realH = Math.max(1, real.y);

        // MediaProjection letterboxes the real phone screen inside (sourceW, sourceH)
        // while preserving aspect ratio; invert that exact transform so taps align 1:1.
        float scale = Math.min((float) sourceW / realW, (float) sourceH / realH);
        float drawnW = realW * scale;
        float drawnH = realH * scale;
        float offsetX = (sourceW - drawnW) * 0.5f;
        float offsetY = (sourceH - drawnH) * 0.5f;

        final float x = Math.max(0f, Math.min(realW - 1f, (ex - offsetX) / scale));
        final float y = Math.max(0f, Math.min(realH - 1f, (ey - offsetY) / scale));
        h.post(() -> handleTouch(action, x, y));
    }

    private void handleTouch(int action, float x, float y) {
        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                gestureGen++;
                hasPendingMove = false;
                hasPendingUp = false;
                moved = false;
                currentStroke = null;
                inFlight = false;
                Path p = new Path();
                p.moveTo(x, y);
                p.lineTo(x, y);
                currentStroke = new GestureDescription.StrokeDescription(p, 0, 1, true);
                lastX = x;
                lastY = y;
                inFlight = true;
                dispatch(currentStroke, gestureGen);
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (currentStroke == null) return;
                pendingX = x;
                pendingY = y;
                hasPendingMove = true;
                moved = true;
                if (!inFlight) pumpNext();
                break;
            }
            case MotionEvent.ACTION_UP: {
                if (currentStroke == null) return;
                upX = x;
                upY = y;
                hasPendingUp = true;
                if (!inFlight) pumpNext();
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                if (currentStroke == null) return;
                upX = lastX;
                upY = lastY;
                hasPendingUp = true;
                if (!inFlight) pumpNext();
                break;
            }
        }
    }

    private void pumpNext() {
        if (currentStroke == null) {
            inFlight = false;
            return;
        }
        if (hasPendingMove) {
            hasPendingMove = false;
            if (pendingX != lastX || pendingY != lastY) {
                Path p = new Path();
                p.moveTo(lastX, lastY);
                p.lineTo(pendingX, pendingY);
                lastX = pendingX;
                lastY = pendingY;
                boolean cont = !hasPendingUp;
                currentStroke = currentStroke.continueStroke(p, 0, 16, cont);
                if (!cont) hasPendingUp = false;
                inFlight = true;
                GestureDescription.StrokeDescription toSend = currentStroke;
                if (!cont) currentStroke = null;
                dispatch(toSend, gestureGen);
                return;
            }
        }
        if (hasPendingUp) {
            hasPendingUp = false;
            Path p = new Path();
            p.moveTo(lastX, lastY);
            p.lineTo(upX, upY);
            long dur = moved ? 1 : 20;
            GestureDescription.StrokeDescription endStroke = currentStroke.continueStroke(p, 0, dur, false);
            currentStroke = null;
            inFlight = true;
            dispatch(endStroke, gestureGen);
            return;
        }
        inFlight = false;
    }

    private void dispatch(GestureDescription.StrokeDescription stroke, final int myGen) {
        GestureDescription g = new GestureDescription.Builder().addStroke(stroke).build();
        boolean ok = dispatchGesture(g, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gestureDescription) {
                if (myGen != gestureGen) return;
                pumpNext();
            }

            @Override
            public void onCancelled(GestureDescription gestureDescription) {
                if (myGen != gestureGen) return;
                inFlight = false;
                currentStroke = null;
                hasPendingMove = false;
                hasPendingUp = false;
            }
        }, main);
        if (!ok && myGen == gestureGen) {
            inFlight = false;
            currentStroke = null;
            hasPendingMove = false;
            hasPendingUp = false;
        }
    }

    @Override
    protected void onServiceConnected() {
        main = new Handler(Looper.getMainLooper());
        active = this;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }

    @Override
    public void onDestroy() {
        if (active == this) active = null;
        super.onDestroy();
    }
}
