package com.mag.anyauto2;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.os.DeadObjectException;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * One screen that shows the virtual display: the car's surface (car/MirrorScreen) or the phone
 * preview. Keeps what should be shown (screen surface, its usable area, the app) and pushes it to
 * {@link DisplayService} whenever it changes or the service (re)connects. All service calls run on
 * one worker thread, in order; input goes through {@link Touch} on the same thread.
 *
 * <p>The display draws into a {@link Compositor}, which puts it into the <b>content rect</b>: the
 * part of the screen surface the user can see. That is the car's stable area (not covered by the
 * action strip, and the dashboard card's slice when AnyAuto is in the map card), else its visible
 * area, else the whole surface. The display is sized to the content rect, and car coordinates
 * are moved into it before they reach {@link Touch}.
 *
 * <p>On the car, AnyAuto's <b>navigation bar</b> (Back, Apps, Keyboard, Close, Hide) takes a band
 * at the left (or, by the setting, the right) of the full-width view, beside the app; taps in it
 * are AnyAuto's, not the app's.
 *
 * <p>Cars without a touch screen (a rotary knob, a touchpad) get the <b>pointer</b>. Their only way
 * into the surface is Android Auto's pan mode: the pan button (which touch screens don't show)
 * turns it on, a nudge of the knob then arrives as a scroll of a fixed distance (75 px on the
 * desktop head unit) and a touchpad as finger distances; turning the knob sends nothing, and a
 * press of the knob just ends pan mode (the car's Back does not). So in pan mode the pointer
 * moves, pushing on against an edge scrolls the app (mouse-wheel events), and the end of pan mode
 * is a tap at the pointer, on the app or on the navigation bar. On the bar the pointer goes from
 * button to button. Pressing the pan button again brings the pointer back where it was.
 *
 * <p>Android Auto doesn't end pan mode when the user goes idle (10 s): it only hides its own
 * buttons, nudges then move the knob's focus instead, and the next press of the pan button ends
 * the pan mode that is still on. So after {@value #PAN_IDLE_MS} ms without the knob the pointer
 * hides, and that press doesn't tap.
 *
 * <p>The display outlives the screen surface: without one (another app in front, the apps grid)
 * it is paused, and the app is still there when the surface comes back. {@link #release()}
 * closes the display; its tasks move back to the phone screen.
 */
public final class Mirror implements Touch.Sink, Shell.Listener {
    private static final String TAG = "AnyAuto";
    // the car sends the visible and the stable area one after the other: resize once
    private static final long CONTENT_SETTLE_MS = 150;
    // while the car shows AnyAuto: how often to ask whether the phone refused to stay dark
    private static final long FIGHT_CHECK_MS = 10_000;

    public interface Listener {
        /** Main thread: {@link #problem()} or the navigation bar setting may have changed. */
        void onMirrorChanged();
    }

    /** What the car screen does for the navigation bar (main thread). */
    public interface Nav {
        /** The Apps button: show the apps grid. */
        void apps();

        /** Mở danh sách Apps với slot mục tiêu chọn sẵn (0 = Trái, 1 = Phải). */
        default void appsForSlot(int slot) {
            apps();
        }

        /** A short message for the driver (a toast). */
        void message(String text, boolean longer);
    }

    /** The one live phone preview may show its own picker when Apps is pressed on the car bar. */
    public interface PreviewAppsListener {
        void showAppsForSlot(int slot);
    }

    // drives on which the car says that the phone's dark screen is on purpose
    private static final int DARK_TELL_TIMES = 3;

    // the pointer (knob and touchpad cars), sizes in dp: a nudge moves it one step, quick nudges
    // the same way up to POINTER_MAX_SPEED steps; at most a 48 dp touch target apart, so any
    // button can be reached
    private static final float POINTER_STEP_DP = 32;
    private static final int POINTER_MAX_SPEED = 4;
    private static final long POINTER_ACCEL_MS = 600;
    // a knob's nudge: along one axis, at least this far (touchpad finger distances are not)
    private static final float NUDGE_MIN_DP = 30;
    // a touchpad finger pushing this far past an edge scrolls once
    private static final float EDGE_PUSH_DP = 48;
    // an edge push scrolls this share of the app's height (or width)
    private static final float SCROLL_SHARE = 0.45f;
    // a press ends pan mode; wait this long before the tap, so leaving the screen cancels it
    private static final long PAN_CLICK_MS = 150;
    private static final long POINTER_HIDE_MS = 2000;
    // Android Auto's own idle time: after it, the end of pan mode is not a click
    private static final long PAN_IDLE_MS = 10_000;
    // the pointer keeps this far inside the screen, so its dot stays visible
    private static final float POINTER_INSET_DP = 4;
    // drives on which the car explains the pointer
    private static final int POINTER_TELL_TIMES = 3;
    private static final int UP = 0, DOWN = 1, LEFT = 2, RIGHT = 3;

    /** What keeps the app off the screen: a short title and one sentence with the fix. */
    public static final class Problem {
        public final String title, text;

        Problem(String title, String text) {
            this.title = title;
            this.text = text;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Problem && ((Problem) o).title.equals(title)
                    && Objects.equals(((Problem) o).text, text);
        }

        @Override
        public int hashCode() {
            return title.hashCode();
        }
    }

    private final HandlerThread thread = new HandlerThread("anyauto-io");
    private final Handler io;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Listener listener;
    // the car: its surfaces are ours to release (a SurfaceView's are not), and the phone is kept
    // awake with its screen dark while AnyAuto is in use on the car screen (PhonePower)
    private final boolean car;
    // PreviewActivity uses the same bottom control strip as a car without becoming the active car
    // session (and without changing PhonePower or carShowing).
    private boolean phonePreviewControls;
    private final Touch touch;
    private final Compositor compositor;
    private final Context context;

    // worker thread state
    private Surface screen;           // the car's (or the preview's) surface, or null
    private int screenW, screenH, dpi;
    private final Rect stable = new Rect(), visible = new Rect();
    private Rect forced;              // the preview's simulated dashboard card
    private final Rect content = new Rect();
    private final Rect navBar = new Rect(); // thanh điều hướng ở cạnh dưới, hoặc rỗng
    private boolean navTouching;            // đang giữ chạm trên thanh dưới ở chế độ Direct
    private volatile Nav nav;
    private volatile PreviewAppsListener previewAppsListener;
    private boolean darkTold;         // this drive was told that the phone's screen is dark on purpose
    private boolean panning;          // Android Auto's pan mode: knob and touchpad move the pointer
    private boolean panTouched;       // a touch-screen tap came during this pan mode: no click at its end
    private boolean panIdle;          // no knob for PAN_IDLE_MS: Android Auto went idle, no click at the end
    private boolean knobFound;        // pan mode showed this drive that the car has a knob or touchpad
    private boolean pointerTold;      // this drive explained the pointer
    private float px = -1, py = -1;   // the pointer in screen-surface pixels (-1: not placed yet)
    private boolean pointerShown;
    private int lastDir = -1, streak;
    private long lastNudge;
    private float pushX, pushY;       // a touchpad finger's distance past the edge
    private boolean hold;             // the car shows AnyAuto's apps grid
    private ComponentName app;        // what should be on the display
    private ComponentName appRight;   // right app in split screen mode
    private volatile ComponentName launchedRight;
    private final Touch touchRight;
    private boolean splitMode;
    private boolean lastTapRight; // theo dõi pane nào nhận tap cuối cùng (cho scroll/fling/scale routing)
    private boolean pushedSplitMode;
    // A live task is not resized in place: after the car changes its usable geometry, Apps opens
    // again so the new virtual display starts with a clean, interactive task.
    private boolean showAppsAfterResizeReset;

    private IDisplayService pushedTo; // the service the state below belongs to
    private boolean pushedOn;
    private int pushedW, pushedH, pushedDpi;
    private boolean pushedKeep;
    private Boolean pushedKeyboard;   // keyboard on the display (true) or on the phone (false)
    private Boolean pushedPhoneOn;    // "Keep the phone's screen on"
    private int displayId = -1;
    private volatile ComponentName launched;
    private volatile Problem problem;
    private final Runnable applyContent = this::applyContent;
    // a car Mirror has the display right now; the phone preview stays out of its way
    private static volatile Mirror carShowing;
    private static final CopyOnWriteArrayList<Runnable> carListeners = new CopyOnWriteArrayList<>();

    public Mirror(Context context, Listener listener, boolean car) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        this.car = car;
        compositor = new Compositor(this.context);
        thread.start();
        io = new Handler(thread.getLooper());
        touch = new Touch(io, this);
        touchRight = new Touch(io, e -> injectSlot(1, e));
        Shell.addListener(this);
    }

    /** A new or changed screen surface (size or dpi), from the main thread. */
    public void surface(Surface s, int w, int h, int d) {
        io.post(() -> {
            boolean changed = screen != s;
            boolean resized = screenW != w || screenH != h;
            if (changed) {
                compositor.detach();
                drop(screen);
            }
            screen = s;
            screenW = w;
            screenH = h;
            dpi = d;
            if (changed) compositor.attach(s, w, h);
            else if (resized) compositor.resizeOutput(w, h);
            io.removeCallbacks(applyContent);
            applyContent();
        });
    }

    /** The car's visible area (not covered right now) changed. */
    public void visibleArea(Rect r) {
        Rect c = new Rect(r);
        io.post(() -> {
            visible.set(c);
            contentChanged();
        });
    }

    /** The car's stable area (never covered) changed. */
    public void stableArea(Rect r) {
        Rect c = new Rect(r);
        io.post(() -> {
            stable.set(c);
            contentChanged();
        });
    }

    /** The preview's simulated dashboard card (null: the whole surface). */
    void forceContent(Rect r) {
        Rect c = r == null ? null : new Rect(r);
        io.post(() -> {
            forced = c;
            contentChanged();
        });
    }

    /**
     * The surface is going away. Blocks (up to a second) until the display and the compositor
     * have let go of it, because the host may destroy it as soon as this returns.
     */
    public void surfaceGone(Surface expected) {
        touch.cancel();
        CountDownLatch done = new CountDownLatch(1);
        io.post(() -> {
            // A host can destroy the previous Surface after publishing a replacement.  Do not
            // detach the current EGL window for that stale callback.
            if (screen != expected) {
                done.countDown();
                return;
            }
            compositor.detach();
            drop(screen);
            screen = null;
            // the template is gone, and pan mode with it: no tap at the pointer
            panning = false;
            io.removeCallbacks(pointerClick);
            io.removeCallbacks(panIdleNow);
            showPointer(false);
            sync();
            done.countDown();
        });
        try {
            done.await(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Attaches the phone's preview as another compositor output. The car display is unchanged. */
    public void previewSurface(Surface s, int w, int h) {
        io.post(() -> compositor.attachPreview(s, w, h));
    }

    /** Lets a phone SurfaceView go away without releasing the car display or its app. */
    public void previewSurfaceGone() {
        compositor.detachPreview();
    }

    /** Registers the phone UI that accompanies the live car preview; null removes it. */
    public void setPreviewAppsListener(PreviewAppsListener listener) {
        previewAppsListener = listener;
    }

    /** Makes a phone-only Try session render the same bottom controls as the car. */
    public void setPhonePreviewControls(boolean on) {
        io.post(() -> {
            if (phonePreviewControls == on) return;
            phonePreviewControls = on;
            applyContent();
        });
    }

    private void showPreviewApps(int slot) {
        PreviewAppsListener listener = previewAppsListener;
        if (listener != null) main.post(() -> listener.showAppsForSlot(slot));
    }

    private float previewX(float x, int w) {
        return w > 0 && screenW > 0 ? x * screenW / w : x;
    }

    private float previewY(float y, int h) {
        return h > 0 && screenH > 0 ? y * screenH / h : y;
    }

    /** Input from the scaled phone preview, mapped back into the car surface coordinates. */
    public void previewClick(float x, float y, int w, int h) {
        io.post(() -> {
            if (panning) panTouched = true;
            tap(previewX(x, w), previewY(y, h));
        });
    }

    public void previewScroll(float dx, float dy, int w, int h) {
        io.post(() -> {
            if (panning) movePointer(previewX(dx, w), previewY(dy, h));
            else if (splitMode && lastTapRight) touchRight.scroll(previewX(dx, w), previewY(dy, h));
            else touch.scroll(previewX(dx, w), previewY(dy, h));
        });
    }

    public void previewFling(float vx, float vy, int w, int h) {
        io.post(() -> {
            if (panning) return;
            if (splitMode && lastTapRight) touchRight.fling(previewX(vx, w), previewY(vy, h));
            else touch.fling(previewX(vx, w), previewY(vy, h));
        });
    }

    public void previewScale(float x, float y, float factor, int w, int h) {
        scale(previewX(x, w), previewY(y, h), factor);
    }

    /** The car shows AnyAuto's apps grid: AnyAuto is still in use, keep the phone dark. */
    public void hold(boolean on) {
        io.post(() -> {
            hold = on;
            sync();
        });
    }

    /** Shows this app on the display (starting it there, or moving its task there). */
    public void open(ComponentName c) {
        io.post(() -> {
            app = c;
            launched = null;
            if (Prefs.standardMode(context)) launchOnPhone(c);
            relayout(); // a hidden navigation bar goes once an app is open
        });
    }

    public void openRight(ComponentName c) {
        io.post(() -> {
            if (Prefs.standardMode(context)) {
                say("In Standard mode, split the apps on the phone first", false);
                return;
            }
            appRight = c;
            launchedRight = null;
            relayout();
        });
    }

    public ComponentName currentAppRight() {
        return launchedRight;
    }

    /** The car screen's handler for the navigation bar's Apps button and messages. */
    public void setNav(Nav n) {
        nav = n;
    }

    /** Android Auto's own button: shows or hides the navigation bar. */
    public void toggleNav() {
        Prefs.setNavBar(context, !Prefs.navBar(context));
        io.post(this::applyContent);
        main.post(listener::onMirrorChanged);
    }

    // ---- input in screen-surface coordinates (the car's or the preview's)

    public void click(float x, float y) {
        io.post(() -> {
            // a touch screen as well (some cars have both): its taps aren't the end of pan mode
            if (panning) panTouched = true;
            tap(x, y);
        });
    }

    /** A tap at a point of the screen surface: the navigation bar's, or the app's (worker thread). */
    private void tap(float x, float y) {
        if (navBar.contains((int) x, (int) y)) {
            int slot = Compositor.navSlotAt(navBar, splitMode, x);
            int btn = Compositor.navButtonAt(navBar, splitMode, x);
            navTap(slot, btn);
        } else if (content.contains((int) x, (int) y)) {
            if (splitMode) {
                int halfW = content.width() / 2;
                boolean right = x >= content.left + halfW;
                if (lastTapRight != right) {
                    lastTapRight = right;
                    compositor.nav(navBar, true, lastTapRight, launched != null, launchedRight != null);
                }
                if (!right) {
                    touch.click(x - content.left, y - content.top);
                } else {
                    touchRight.click(x - content.left - halfW, y - content.top);
                }
            } else {
                touch.click(x - content.left, y - content.top);
            }
        }
    }

    /**
     * Android Auto's pan mode came on or went off (main thread). Only cars without a touch screen
     * show the pan button, so this is the knob's or touchpad's way in: on, the pointer shows; off,
     * which is how a press of the knob arrives, it taps where the pointer is.
     */
    public void panMode(boolean on) {
        io.post(() -> {
            if (on == panning) return;
            panning = on;
            io.removeCallbacks(hidePointer);
            io.removeCallbacks(pointerClick);
            io.removeCallbacks(panIdleNow);
            if (on) {
                panTouched = false;
                panActive();
                pushX = pushY = 0;
                lastDir = -1;
                if (!Prefs.carKnob(context)) {
                    Prefs.setCarKnob(context);
                    knobFound = true;
                }
                showPointer(true);
                tellPointer();
            } else {
                if (!panTouched && !panIdle) io.postDelayed(pointerClick, PAN_CLICK_MS);
                else Log.d(TAG, "pan mode ended without a click (" + (panIdle ? "idle" : "touch") + ")");
                io.postDelayed(hidePointer, POINTER_HIDE_MS);
                // the action strip gets Apps; refreshed only now, so pan mode isn't disturbed
                if (knobFound) {
                    knobFound = false;
                    main.post(listener::onMirrorChanged);
                }
            }
        });
    }

    private final Runnable pointerClick = this::pointerClick;
    private final Runnable hidePointer = this::hidePointer;
    private final Runnable panIdleNow = this::panIdleNow;

    /** The knob was used in pan mode: the pointer is live (again) for PAN_IDLE_MS. */
    private void panActive() {
        io.removeCallbacks(panIdleNow);
        io.postDelayed(panIdleNow, PAN_IDLE_MS);
        if (panIdle) {
            panIdle = false;
            showPointer(true);
        }
    }

    /** Android Auto went idle: its pan mode is dead until the pan button is pressed again. */
    private void panIdleNow() {
        if (!panning) return;
        panIdle = true;
        showPointer(false);
    }

    /** The end of pan mode: a tap where the pointer is, unless the screen went away meanwhile. */
    private void pointerClick() {
        if (screen == null || px < 0) return;
        Log.d(TAG, "pointer click " + Math.round(px) + "," + Math.round(py));
        compositor.cursorPressed();
        tap(px, py);
    }

    private void hidePointer() {
        if (!panning) showPointer(false);
    }

    /** Shows or hides the pointer, placing it first: in the middle the first time, else where it was. */
    private void showPointer(boolean on) {
        pointerShown = on;
        if (on) placePointer();
        if (px >= 0) compositor.cursor(px, py, on);
    }

    /** The pointer goes over the app and the navigation bar, a little inside the screen's edges. */
    private Rect pointerArea() {
        Rect r = new Rect(content);
        if (!navBar.isEmpty()) r.union(navBar);
        int in = Math.round(POINTER_INSET_DP * dpi / 160f);
        if (r.width() > 4 * in && r.height() > 4 * in) {
            r.inset(r.left <= 0 ? in : 0, r.top <= 0 ? in : 0);
            if (r.right >= screenW) r.right -= in;
            if (r.bottom >= screenH) r.bottom -= in;
        }
        return r;
    }

    private void placePointer() {
        Rect a = pointerArea();
        if (a.isEmpty()) return;
        if (px < 0) {
            px = content.exactCenterX();
            py = content.exactCenterY();
        }
        px = clamp(px, a.left, a.right - 1);
        py = clamp(py, a.top, a.bottom - 1);
    }

    /**
     * Pan mode's scroll (worker thread). The distances point the way the knob was pushed (the
     * opposite of a finger drag's). A knob's nudge moves the pointer by a step; quick nudges the
     * same way take bigger steps. A touchpad's finger distances move it as they are. Pushing on
     * against an edge scrolls the app instead.
     */
    private void movePointer(float dx, float dy) {
        Rect a = pointerArea();
        if (a.isEmpty()) return;
        panActive();
        placePointer();
        float s = dpi / 160f;
        boolean nudge = (dx == 0) != (dy == 0) && Math.max(Math.abs(dx), Math.abs(dy)) >= NUDGE_MIN_DP * s;
        if (nudge) {
            int dir = dx > 0 ? RIGHT : dx < 0 ? LEFT : dy > 0 ? DOWN : UP;
            long now = SystemClock.uptimeMillis();
            streak = dir == lastDir && now - lastNudge < POINTER_ACCEL_MS ? Math.min(streak + 1, POINTER_MAX_SPEED - 1) : 0;
            lastDir = dir;
            lastNudge = now;
            if (!navBar.isEmpty() && navNudge(dir, POINTER_STEP_DP * s * (1 + streak), a)) {
                compositor.cursor(px, py, true);
                return;
            }
            boolean atEdge = dir == RIGHT ? px >= a.right - 1 : dir == LEFT ? px <= a.left
                    : dir == DOWN ? py >= a.bottom - 1 : py <= a.top;
            if (atEdge) {
                edgeScroll(dir);
                return;
            }
            float step = POINTER_STEP_DP * s * (1 + streak);
            px = clamp(px + Math.signum(dx) * step, a.left, a.right - 1);
            py = clamp(py + Math.signum(dy) * step, a.top, a.bottom - 1);
        } else {
            float nx = px + dx, ny = py + dy;
            px = clamp(nx, a.left, a.right - 1);
            py = clamp(ny, a.top, a.bottom - 1);
            pushX = nx != px ? pushX + nx - px : 0;
            pushY = ny != py ? pushY + ny - py : 0;
            float limit = EDGE_PUSH_DP * s;
            if (Math.abs(pushY) >= limit) {
                edgeScroll(pushY > 0 ? DOWN : UP);
                pushY = 0;
            }
            if (Math.abs(pushX) >= limit) {
                edgeScroll(pushX > 0 ? RIGHT : LEFT);
                pushX = 0;
            }
        }
        compositor.cursor(px, py, true);
    }

    /**
     * Điều hướng con trỏ bằng núm xoay (knob) trên thanh dưới cùng: sang trái/phải để chuyển nút,
     * lên trên để quay lại vùng nội dung app.
     */
    private boolean navNudge(int dir, float step, Rect a) {
        int n = Compositor.navCount(splitMode);
        boolean onBar = navBar.contains((int) px, (int) py);
        if (onBar) {
            int i = navButtonNear(px);
            if (dir == LEFT || dir == RIGHT) {
                i = Math.max(0, Math.min(n - 1, i + (dir == RIGHT ? 1 : -1)));
                px = Compositor.navCentreX(navBar, splitMode, i);
            } else if (dir == UP) {
                py = clamp(navBar.top - step, a.top, a.bottom - 1);
            }
            return true;
        }
        if (dir != DOWN) return false;
        float ny = py + step;
        if (ny < navBar.top) return false;
        py = navBar.exactCenterY();
        px = Compositor.navCentreX(navBar, splitMode, navButtonNear(px));
        return true;
    }

    /** Nút trên thanh dưới gần tọa độ x nhất. */
    private int navButtonNear(float x) {
        int n = Compositor.navCount(splitMode);
        float slotW = (float) navBar.width() / n;
        int i = (int) Math.floor((x - navBar.left) / slotW);
        return Math.max(0, Math.min(n - 1, i));
    }

    /**
     * Scrolls the app by about half a screen with the mouse wheel: up or down at the pointer's x and
     * the app's middle height (so a bar at the very top or bottom doesn't catch it), left or right
     * at the pointer's y and the middle width.
     */
    private void edgeScroll(int dir) {
        if (content.isEmpty()) return;
        boolean vertical = dir == UP || dir == DOWN;
        float notch = 64f * dpi / 160f;
        int n = Math.max(1, Math.round(SCROLL_SHARE * (vertical ? content.height() : content.width()) / notch));
        float x = vertical ? clamp(px, content.left, content.right - 1) : content.exactCenterX();
        float y = vertical ? content.exactCenterY() : clamp(py, content.top, content.bottom - 1);
        float v = dir == DOWN ? -n : dir == UP ? n : 0;
        float h = dir == RIGHT ? n : dir == LEFT ? -n : 0;
        Log.d(TAG, "pointer scroll " + (vertical ? "v " + v : "h " + h));
        inject(Touch.wheel(x - content.left, y - content.top, v, h));
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** The first few drives with pan mode: how the pointer works, once per drive. */
    private void tellPointer() {
        if (pointerTold || Prefs.pointerTold(context) >= POINTER_TELL_TIMES) return;
        pointerTold = true;
        Prefs.addPointerTold(context);
        say("Move the ring, then press to click there. Push past an edge to scroll.", true);
    }

    /** Xử lý chạm vào nút trên thanh điều hướng dưới cùng (worker thread). */
    private void navTap(int slot, int button) {
        if (button < 0) return;
        if (car && pushedKeep) call(s -> s.keepRunning(true));
        if (!splitMode) {
            boolean open = launched != null;
            if (!open && button != Compositor.NAV_APPS && button != Compositor.NAV_SPLIT
                    && button != Compositor.NAV_RESET) return;
            compositor.navPressed(0, button);
            switch (button) {
                case Compositor.NAV_BACK:
                    call(s -> s.keySlot(0, KeyEvent.KEYCODE_BACK));
                    break;
                case Compositor.NAV_APPS:
                    showPreviewApps(0);
                    main.post(() -> {
                        Nav n = nav;
                        if (n != null) n.appsForSlot(0);
                    });
                    break;
                case Compositor.NAV_KEYBOARD:
                    toggleKeyboard(r -> say(keyboardMessage(r), false));
                    break;
                case Compositor.NAV_SPLIT:
                    if (Prefs.standardMode(context)) {
                        say("Use the phone's split-screen, then it will be mirrored here", true);
                    } else {
                        setSplitModeAndReset(true, true);
                    }
                    break;
                case Compositor.NAV_RESET:
                    resetApps();
                    break;
                case Compositor.NAV_CLOSE:
                    closeSlot(0);
                    break;
            }
        } else {
            boolean paneOpen = (slot == 1) ? (launchedRight != null) : (launched != null);
            if (!paneOpen && button != Compositor.SPLIT_FOCUS
                    && button != Compositor.SPLIT_SWAP_APPS
                    && button != Compositor.SPLIT_APPS
                    && button != Compositor.SPLIT_RESET) {
                return;
            }
            compositor.navPressed(slot, button);
            switch (button) {
                case Compositor.SPLIT_BACK:
                    lastTapRight = (slot == 1);
                    compositor.nav(navBar, true, lastTapRight, launched != null, launchedRight != null);
                    call(s -> s.keySlot(slot, KeyEvent.KEYCODE_BACK));
                    break;
                case Compositor.SPLIT_FOCUS:
                    lastTapRight = (slot == 1);
                    compositor.nav(navBar, true, lastTapRight, launched != null, launchedRight != null);
                    break;
                case Compositor.SPLIT_SWAP_APPS:
                    // This is deliberately a position swap, not a focus toggle. The Focus button
                    // next to it is the explicit way to choose which pane receives controls.
                    swapApps();
                    break;
                case Compositor.SPLIT_APPS:
                    lastTapRight = (slot == 1);
                    compositor.nav(navBar, true, lastTapRight, launched != null, launchedRight != null);
                    showPreviewApps(slot);
                    main.post(() -> {
                        Nav n = nav;
                        if (n != null) n.appsForSlot(slot);
                    });
                    break;
                case Compositor.SPLIT_RESET:
                    resetApps();
                    break;
                case Compositor.SPLIT_CLOSE:
                    closeSlot(slot);
                    break;
            }
        }
    }

    /** Trả về slot đang được focus (0 = Trái/Toàn màn, 1 = Phải). */
    public int activeSlot() {
        return splitMode && lastTapRight ? 1 : 0;
    }

    /**
     * Closes the app on the display (its tasks are removed, as a swipe in Recents does) and
     * leaves the display empty; the next drive starts at the apps grid.
     */
    public void closeApp() {
        if (splitMode) {
            closeSlot(lastTapRight ? 1 : 0);
        } else {
            closeSlot(0);
        }
    }

    public void closeSlot(int slot) {
        io.post(() -> {
            if (Prefs.standardMode(context)) {
                StandardAccessibilityService.back();
                if (slot == 0) {
                    app = null;
                    launched = null;
                    Prefs.clearLastSlot(context, 0);
                }
                relayout();
                return;
            }
            ComponentName was = (slot == 1) ? launchedRight : launched;
            String[] r = {null};
            call(s -> r[0] = s.closeAppSlot(slot));
            Log.i(TAG, "close slot " + slot + " " + (was == null ? "-" : was.flattenToShortString()) + ": " + r[0]);
            if (slot == 1) {
                appRight = null;
                launchedRight = null;
                Prefs.clearLastSlot(context, 1);
            } else {
                app = null;
                launched = null;
                Prefs.clearLastSlot(context, 0);
            }
            relayout();
            main.post(listener::onMirrorChanged);
        });
    }

    public void swapApps() {
        io.post(() -> {
            if (!splitMode) return;
            ComponentName temp = app;
            app = appRight;
            appRight = temp;
            launched = null;
            launchedRight = null;
            if (app != null) Prefs.setLast(context, app);
            else Prefs.clearLastSlot(context, 0);
            if (appRight != null) Prefs.setLastRight(context, appRight);
            else Prefs.clearLastSlot(context, 1);
            relayout();
            main.post(listener::onMirrorChanged);
        });
    }

    /**
     * Switching layouts recreates the displays' buffers.  Leaving old tasks attached across a
     * resize can freeze or distort a frame on some Android builds, so start both panes clean.
     */
    public void setSplitModeAndReset(boolean split, boolean showApps) {
        io.post(() -> {
            if (Prefs.standardMode(context)) {
                say("Standard mode mirrors the phone's own split-screen", true);
                return;
            }
            if (splitMode == split) return;
            clearAppsNow();
            releaseDisplaysForLayout();
            Prefs.setSplitMode(context, split);
            lastTapRight = false;
            // applyContent owns the active layout transition.  Do not pre-commit splitMode here:
            // full and split can have the same content Rect, and that would skip the compositor
            // buffer/layout update while virtual displays are recreated at a new width.
            applyContent();
            main.post(() -> {
                listener.onMirrorChanged();
                if (showApps) {
                    Nav n = nav;
                    if (n != null) n.appsForSlot(0);
                    else showPreviewApps(0);
                }
            });
        });
    }

    /** Worker thread only. Layout switches recreate both virtual displays after tasks close. */
    private void releaseDisplaysForLayout() {
        IDisplayService s = pushedTo;
        if (s == null || displayId < 0) return;
        try {
            s.close();
        } catch (RemoteException e) {
            lost(s);
            return;
        }
        displayId = -1;
        pushedOn = false;
        pushedW = pushedH = pushedDpi = 0;
        pushedSplitMode = false;
        pushedKeyboard = null;
        pushedPhoneOn = null;
        pushedKeep = false;
    }

    /** Clears both display tasks and returns AnyAuto to a known-good empty state. */
    public void resetApps() {
        io.post(() -> {
            clearAppsNow();
            lastTapRight = false;
            relayout();
            main.post(listener::onMirrorChanged);
        });
    }

    /** Worker thread only. */
    private void clearAppsNow() {
        call(s -> {
            s.closeAppSlot(0);
            s.closeAppSlot(1);
        });
        app = null;
        appRight = null;
        launched = null;
        launchedRight = null;
        Prefs.clearLast(context);
        compositor.nav(navBar, splitMode, lastTapRight, false, false);
    }

    private void say(String text, boolean longer) {
        if (text == null) return;
        main.post(() -> {
            Nav n = nav;
            if (n != null) n.message(text, longer);
        });
    }

    /** A drag's distances; in pan mode, the knob's or touchpad's (they move the pointer). */
    public void scroll(float dx, float dy) {
        io.post(() -> {
            if (panning) {
                movePointer(dx, dy);
            // Android Auto only supplies distances here, not the finger position.  The focused
            // pane is therefore the sole reliable target; px is the knob pointer and may be stale.
            } else if (splitMode && lastTapRight) {
                touchRight.scroll(dx, dy);
            } else {
                touch.scroll(dx, dy);
            }
        });
    }

    public void fling(float vx, float vy) {
        io.post(() -> {
            if (!panning) {
                if (splitMode && lastTapRight) {
                    touchRight.fling(vx, vy);
                } else {
                    touch.fling(vx, vy);
                }
            }
        });
    }

    public void scale(float fx, float fy, float factor) {
        io.post(() -> {
            float x = fx, y = fy;
            boolean direct = x >= 0 && y >= 0;
            if (x < 0 || y < 0) {
                if (panning && px >= 0) {
                    x = px;
                    y = py;
                } else {
                    x = content.exactCenterX();
                    y = content.exactCenterY();
                }
            }
            // A pinch with coordinates is a direct touch and also focuses that pane.  Calls
            // without coordinates (for example from the knob) follow the explicit focus.
            boolean targetRight = splitMode && (direct
                    ? x >= content.left + content.width() / 2 : lastTapRight);
            if (splitMode && direct && lastTapRight != targetRight) {
                lastTapRight = targetRight;
                compositor.nav(navBar, true, lastTapRight, launched != null, launchedRight != null);
            }
            if (targetRight) {
                touchRight.scale(x - content.left - content.width() / 2, y - content.top, factor);
            } else {
                touch.scale(x - content.left, y - content.top, factor);
            }
        });
    }

    /** A real touch, passed through as it is (the preview's "Direct" mode). */
    void raw(MotionEvent e) {
        MotionEvent copy = MotionEvent.obtain(e);
        copy.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        io.post(() -> {
            int action = copy.getActionMasked();
            float x = copy.getX();
            float y = copy.getY();
            if (action == MotionEvent.ACTION_DOWN && navBar.contains((int) x, (int) y)) {
                navTouching = true;
                int slot = Compositor.navSlotAt(navBar, splitMode, x);
                int btn = Compositor.navButtonAt(navBar, splitMode, x);
                navTap(slot, btn);
                copy.recycle();
                return;
            }
            if (navTouching) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    navTouching = false;
                }
                copy.recycle();
                return;
            }
            copy.offsetLocation(-content.left, -content.top);
            if (splitMode) {
                int halfW = content.width() / 2;
                boolean right = copy.getX() >= halfW;
                if (action == MotionEvent.ACTION_DOWN && lastTapRight != right) {
                    lastTapRight = right;
                    compositor.nav(navBar, true, lastTapRight, launched != null, launchedRight != null);
                }
                if (!right) {
                    lastTapRight = false;
                    injectSlot(0, copy);
                } else {
                    lastTapRight = true;
                    copy.offsetLocation(-halfW, 0);
                    injectSlot(1, copy);
                }
            } else {
                injectSlot(0, copy);
            }
            copy.recycle();
        });
    }

    /** The keyboard button (car action strip, preview rail). {@code done} gets the service's
     *  answer on the main thread; {@link #keyboardMessage} turns it into a short message.
     */
    public void toggleKeyboard(java.util.function.Consumer<String> done) {
        io.post(() -> {
            String[] r = {"error: no display"};
            call(s -> r[0] = s.toggleKeyboardSlot(activeSlot()));
            main.post(() -> done.accept(r[0]));
        });
    }

    /** A short message for the keyboard button's answer, or null when the screen says enough. */
    public static String keyboardMessage(String r) {
        if (r == null) return null;
        switch (r) {
            case "shown":
            case "hidden":
                return null;
            case "no field":
                return "Tap a text field first";
            case "old android":
                return "The keyboard button needs Android 11 or newer";
            default:
                return "Keyboard: " + (r.startsWith("error: ") ? r.substring(7) : r);
        }
    }

    /** A setting changed (keyboard, full screen, phone screen): the car's Mirror applies it now. */
    public static void settingsChanged() {
        Mirror m = carShowing;
        if (m != null) m.io.post(m::applyContent);
    }

    /** The app's Back (the car's Back button, the preview's rail). */
    public void back() {
        if (splitMode) {
            backSlot(lastTapRight ? 1 : 0);
        } else {
            backSlot(0);
        }
    }

    public void backSlot(int slot) {
        io.post(() -> {
            if (Prefs.standardMode(context)) {
                StandardAccessibilityService.back();
                return;
            }
            if (car && pushedKeep) call(s -> s.keepRunning(true));
            call(s -> s.keySlot(slot, KeyEvent.KEYCODE_BACK));
        });
    }

    /** Closes the display and stops the worker. */
    public void release() {
        Shell.removeListener(this);
        if (carShowing == this) setCarShowing(null);
        io.post(() -> {
            touch.cancel();
            touchRight.cancel();
            IDisplayService s = pushedTo;
            if (s != null) {
                try {
                    s.close();
                } catch (RemoteException ignore) {
                }
            }
            compositor.detach();
            compositor.release();
            drop(screen);
            screen = null;
            thread.quitSafely();
        });
    }

    /** Stops the worker without touching the display (a preview that never used it). */
    public void releaseQuietly() {
        Shell.removeListener(this);
        compositor.release();
        thread.quitSafely();
    }

    /** True while AnyAuto is on the car screen: the one display is the car's then. */
    public static boolean carShowing() {
        return carShowing != null;
    }

    /** The live car session, or null. Used only by PreviewActivity to attach a second output. */
    static Mirror carMirror() {
        return carShowing;
    }

    /** Called on the main thread whenever {@link #carShowing()} changes. */
    public static void addCarListener(Runnable r) {
        carListeners.addIfAbsent(r);
    }

    public static void removeCarListener(Runnable r) {
        carListeners.remove(r);
    }

    private static void setCarShowing(Mirror m) {
        if (carShowing == m) return;
        carShowing = m;
        new Handler(Looper.getMainLooper()).post(() -> {
            for (Runnable r : carListeners) r.run();
        });
    }

    /** What keeps the app off the screen; null when it is shown. */
    public Problem problem() {
        return problem;
    }

    /** The app on the display now, or null. */
    public ComponentName currentApp() {
        return launched;
    }

    @Override
    public void onShellChanged() {
        io.post(this::sync);
    }

    @Override
    public void inject(MotionEvent e) {
        injectSlot(0, e);
    }

    private void injectSlot(int slot, MotionEvent e) {
        if (Prefs.standardMode(context)) {
            StandardAccessibilityService.event(e, content.width(), content.height());
            e.recycle();
            return;
        }
        IDisplayService s = pushedTo;
        if (s == null || displayId < 0) {
            e.recycle();
            return;
        }
        try {
            if (car && e.getActionMasked() == MotionEvent.ACTION_DOWN) s.keepRunning(true);
            s.touchSlot(slot, e);
        } catch (RemoteException ex) {
            lost(s);
        } finally {
            e.recycle();
        }
    }

    // ------------------------------------------------------------------ worker thread

    /** The navigation bar may come or go: lay out again, or just sync before the first surface. */
    private void relayout() {
        if (screenW > 0 && screenH > 0) applyContent();
        else sync();
    }

    private void contentChanged() {
        io.removeCallbacks(applyContent);
        io.postDelayed(applyContent, CONTENT_SETTLE_MS);
    }

    /** Stable area, else visible area, else the whole surface (an area must fit the surface). */
    private void applyContent() {
        Rect full = new Rect(0, 0, screenW, screenH);
        Rect r;
        if (forced != null && full.contains(forced) && !forced.isEmpty()) r = forced;
        else if (!visible.isEmpty() && full.contains(visible)) {
            if (car && visible.width() >= screenW * 0.75f) {
                r = new Rect(visible.left, 0, visible.right, screenH);
            } else {
                r = visible;
            }
        } else if (!stable.isEmpty() && full.contains(stable)) r = fullScreen(stable);
        else r = full;
        if (r.isEmpty()) return;
        Rect bar = new Rect();
        if (!Prefs.standardMode(context) && (car || phonePreviewControls) && r.height() >= screenH * 0.7f) {
            int bh = Compositor.navHeight(screenH, dpi);
            bar.set(r.left, r.bottom - bh, r.right, r.bottom);
            r = new Rect(r.left, r.top, r.right, r.bottom - bh);
        }
        if (!bar.equals(navBar)) {
            navBar.set(bar);
            Log.i(TAG, "bottom nav bar " + (bar.isEmpty() ? "hidden" : bar.toShortString()));
        }

        // The phone's native split-screen is already part of Standard mode's captured image.
        boolean split = !Prefs.standardMode(context) && Prefs.splitMode(context);
        boolean splitChanged = (split != splitMode);
        int nextAppW = split ? r.width() / 2 : r.width();
        int oldAppW = splitMode ? content.width() / 2 : content.width();
        boolean appGeometryChanged = !content.isEmpty()
                && (oldAppW != nextAppW || content.height() != r.height());
        if (car && displayId >= 0 && appGeometryChanged && (launched != null || launchedRight != null)) {
            Log.i(TAG, "car content geometry changed; closing apps before recreating display");
            clearAppsNow();
            lastTapRight = false;
            showAppsAfterResizeReset = true;
        }
        if (splitChanged) {
            Log.i(TAG, "layout transition " + (splitMode ? "split" : "full") + " -> "
                    + (split ? "split" : "full") + "; reconfiguring compositor buffers");
        }
        splitMode = split;

        compositor.nav(navBar, splitMode, lastTapRight, launched != null, launchedRight != null);
        if (!r.equals(content) || splitChanged) {
            content.set(r);
            Log.i(TAG, "content " + content.toShortString() + " of " + screenW + "x" + screenH + (splitMode ? " (split)" : ""));
            if (!compositor.content(content, dpi, splitMode)) {
                setProblem(new Problem("Display layout is busy", "Trying the screen layout again."));
                // content is our geometry cache.  Invalidate it so the delayed retry cannot
                // skip the compositor barrier merely because the Rect itself is unchanged.
                content.setEmpty();
                io.removeCallbacks(applyContent);
                io.postDelayed(applyContent, CONTENT_SETTLE_MS);
                return;
            }
            int appW = splitMode ? content.width() / 2 : content.width();
            touch.area(appW, content.height(), dpi, null);
            touchRight.area(appW, content.height(), dpi, null);
        }
        if (px >= 0) showPointer(pointerShown);
        sync();
        if (showAppsAfterResizeReset) {
            showAppsAfterResizeReset = false;
            main.post(() -> {
                Nav n = nav;
                if (n != null) n.appsForSlot(0);
            });
        }
    }

    private Rect fullScreen(Rect s) {
        if (s.width() < screenW * 0.8f) return s;
        return new Rect(0, 0, screenW, screenH);
    }

    private final Runnable checkFights = this::checkFights;

    private void checkFights() {
        IDisplayService s = pushedTo;
        if (s == null || !car || !pushedKeep) return;
        try {
            if (s.phoneScreenFights()) {
                if (!Prefs.keepPhoneOn(context)) {
                    Prefs.setKeepPhoneOn(context, true);
                    Log.i(TAG, "the phone does not stay dark: Keep the phone's screen on is now on");
                    applyContent();
                }
                return;
            }
        } catch (RemoteException e) {
            lost(s);
            return;
        }
        io.postDelayed(checkFights, FIGHT_CHECK_MS);
    }

    private void sync() {
        if (Prefs.standardMode(context)) {
            syncStandard();
            return;
        }
        IDisplayService s = Shell.service();
        if (s == null) {
            pushedTo = null;
            displayId = -1;
            setProblem(shellProblem(Shell.state()));
            return;
        }
        if (s != pushedTo) {
            pushedTo = s;
            pushedOn = false;
            pushedKeep = false;
            pushedKeyboard = null;
            pushedPhoneOn = null;
            displayId = -1;
            launched = null;
            launchedRight = null;
        }
        try {
            if (content.isEmpty()) {
                setProblem(null);
                return;
            }
            boolean on = screen != null;
            if (!on) {
                // The car Surface is gone.  Keep an existing display paused and wait for a new
                // Surface rather than creating or resizing slot 0/1 with null surfaces.
                boolean keep = hold;
                if (car && pushedKeep != keep) {
                    pushedKeep = keep;
                    s.keepRunning(keep);
                    if (keep) setCarShowing(this);
                    else if (carShowing == this) setCarShowing(null);
                }
                return;
            }
            int w = content.width(), h = content.height();
            int appW = splitMode ? w / 2 : w;
            // Normal toggles release displays before updating the preference.  Keep this
            // fallback for older callers so a split mismatch is never resized in place.
            if (displayId >= 0 && splitMode != pushedSplitMode) releaseDisplaysForLayout();
            if (displayId < 0 || on != pushedOn || w != pushedW || h != pushedH || dpi != pushedDpi || splitMode != pushedSplitMode) {
                int nextDisplayId = s.showSlot(0, compositor.input(), appW, h, dpi);
                int rightDisplayId = -1;
                if (splitMode) {
                    rightDisplayId = s.showSlot(1, compositor.input2(), appW, h, dpi);
                }
                if (nextDisplayId < 0 || (splitMode && rightDisplayId < 0)) {
                    // Keep the cache uncommitted so the next sync retries both panes.  Do not
                    // call close(): it also changes worker wake/headless state.
                    displayId = -1;
                    pushedOn = false;
                    pushedW = pushedH = pushedDpi = 0;
                    pushedSplitMode = false;
                    pushedKeyboard = null;
                    pushedPhoneOn = null;
                    setProblem(new Problem("Can't make the car display", s.lastError()));
                    return;
                }
                displayId = nextDisplayId;
                pushedOn = true;
                pushedW = w;
                pushedH = h;
                pushedDpi = dpi;
                pushedSplitMode = splitMode;
                pushedKeyboard = null;
                Log.i(TAG, s.info());
                Prefs.setPhoneGroup(context, s.phoneGroup());
            }
            Boolean keyboard = car && Prefs.keyboardOnCar(context);
            if (!keyboard.equals(pushedKeyboard)) {
                s.keyboardHere(keyboard);
                pushedKeyboard = keyboard;
            }
            Boolean phoneOn = car && Prefs.keepPhoneOn(context);
            if (!phoneOn.equals(pushedPhoneOn)) {
                s.phoneScreenOn(phoneOn);
                pushedPhoneOn = phoneOn;
            }
            boolean keep = screen != null || hold;
            if (car && pushedKeep != keep) {
                pushedKeep = keep;
                s.keepRunning(keep);
                if (keep) setCarShowing(this);
                else if (carShowing == this) setCarShowing(null);
                io.removeCallbacks(checkFights);
                if (keep) io.postDelayed(checkFights, FIGHT_CHECK_MS);
                if (keep) tellDark(s);
            }
            if (app != null && !app.equals(launched)) {
                String r = s.launchSlot(0, app);
                if (!"ok".equals(r)) {
                    setProblem(new Problem("Can't open " + label(app), r + ". Try again from Apps."));
                    return;
                }
                launched = app;
                Log.i(TAG, "opened " + app.flattenToShortString() + " on display " + displayId);
            }
            if (splitMode && appRight != null && !appRight.equals(launchedRight)) {
                String r = s.launchSlot(1, appRight);
                if ("ok".equals(r)) {
                    launchedRight = appRight;
                    Log.i(TAG, "opened right " + appRight.flattenToShortString());
                } else {
                    setProblem(new Problem("Can't open " + label(appRight), r + ". Try again from Apps."));
                    return;
                }
            }
            compositor.nav(navBar, splitMode, lastTapRight, launched != null, launchedRight != null);
            setProblem(null);
        } catch (DeadObjectException e) {
            lost(s);
        } catch (RemoteException e) {
            setProblem(new Problem("Can't reach the display service", String.valueOf(e)));
        }
    }

    /** Standard mode captures and shows the phone's real display instead of creating shell tasks. */
    private void syncStandard() {
        if (content.isEmpty() || screen == null) return;
        if (!StandardProjectionService.ready()) {
            String detail = StandardProjectionService.error();
            setProblem(new Problem("Allow phone screen sharing",
                    detail != null ? "Screen sharing stopped (" + detail + "). Approve it again on the phone."
                            : "Open AnyAuto on the phone, choose Standard mode and approve screen sharing."));
            return;
        }
        StandardProjectionService.target(compositor.input(), content.width(), content.height(), dpi);
        if (car) setCarShowing(this);
        if (app != null && !app.equals(launched)) {
            launchOnPhone(app);
            launched = app;
        }
        compositor.nav(navBar, false, false, true, false);
        setProblem(null);
    }

    /** Starts the selected app normally; the approved projection then shows it on the car. */
    private void launchOnPhone(ComponentName c) {
        try {
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                    .setComponent(c)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(i);
        } catch (RuntimeException e) {
            setProblem(new Problem("Can't open " + label(c), String.valueOf(e)));
        }
    }

    /**
     * The first few drives: the car says that the phone's dark screen is on purpose, once per
     * drive, when this phone's screen does go dark (it shares the car display's group, and no
     * setting keeps it on). New users otherwise take the black phone for a crash.
     */
    private void tellDark(IDisplayService s) throws RemoteException {
        if (darkTold || Prefs.darkTold(context) >= DARK_TELL_TIMES) return;
        if (s.phoneGroup() != 1 || Prefs.keepPhoneOn(context) || !Prefs.keyboardOnCar(context)) return;
        darkTold = true;
        Prefs.addDarkTold(context);
        say("Your phone's screen is off on purpose while AnyAuto runs. It comes back when you leave AnyAuto.", true);
    }

    private String label(ComponentName c) {
        try {
            PackageManager pm = context.getPackageManager();
            return String.valueOf(pm.getActivityInfo(c, 0).loadLabel(pm));
        } catch (PackageManager.NameNotFoundException e) {
            return c.getPackageName();
        }
    }

    private interface Call {
        void call(IDisplayService s) throws RemoteException;
    }

    private void call(Call c) {
        IDisplayService s = pushedTo;
        if (s == null || displayId < 0) return;
        try {
            c.call(s);
        } catch (RemoteException e) {
            lost(s);
        }
    }

    private void lost(IDisplayService s) {
        Log.w(TAG, "display service died");
        pushedTo = null;
        displayId = -1;
        Shell.lost(s);
        setProblem(shellProblem(Shell.state()));
    }

    private void drop(Surface s) {
        if (s != null && car) s.release();
    }

    private void setProblem(Problem p) {
        updateOverlay(p);
        if (Objects.equals(p, problem)) return;
        problem = p;
        if (p != null) Log.i(TAG, "car screen: " + p.title + " (" + p.text + ")");
        main.post(listener::onMirrorChanged);
    }

    /** What the surface shows when there is no app frame. */
    private void updateOverlay(Problem p) {
        if (p != null) {
            // the car shows the text in its own message box; the phone preview has only this
            compositor.overlay(Compositor.PROBLEM, p.title, car ? null : p.text);
        } else if (pushedTo == null && Shell.state() == Shell.State.CONNECTING) {
            compositor.overlay(Compositor.CONNECTING, "Connecting to Wireless ADB…", null);
        } else if (app == null) {
            compositor.overlay(Compositor.IDLE, "No app open", car ? "Choose Apps to open one" : null);
        } else {
            compositor.overlay(Compositor.NONE, null, null);
        }
    }

    /** The car's and the phone's wording for a Shizuku state (no problem while connecting). */
    static Problem shellProblem(Shell.State st) {
        switch (st) {
            case WIRELESS_STOPPED:
                return new Problem("Wireless worker stopped", "Open AnyAuto on the phone to connect again.");
            default:
                return null;
        }
    }
}
