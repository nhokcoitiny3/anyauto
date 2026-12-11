package com.mag.anyauto2;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Puts the virtual display into the part of the screen surface the user can actually see.
 *
 * <p>A virtual display always fills its surface from the top-left corner, but Android Auto shows
 * only part of the surface it gives a navigation app: the dashboard's map card is a slice on the
 * right (e.g. x 792–1178 of 1190), and in full screen the action strip covers the top. So the
 * display draws into {@link #input()} (a SurfaceTexture of the content size), and every frame is
 * drawn into the content rect of the screen surface with OpenGL ES 2; the rest stays black.
 * One copy per frame on the GPU, no CPU work.
 *
 * <p>When there is no app frame to show (idle, connecting, a problem) an <b>overlay</b> is drawn
 * instead: a glyph, a title and maybe a hint, rendered with a Canvas into a bitmap of the content
 * size and drawn as a second texture.
 *
 * <p>The car's <b>navigation bar</b> (Back, Apps, Keyboard, Close, Hide) is a third texture, drawn
 * into its own rect beside the content; {@link Mirror} hit-tests the taps with {@link #navButton}.
 *
 * <p>On cars with a rotary knob or a touchpad, the <b>pointer</b> (a ring around the point it
 * clicks) is drawn last, over the app and the bar, blended by its alpha.
 *
 * <p>All GL work runs on its own thread. {@link #attach} / {@link #detach} wait for it, because
 * the host may destroy the screen surface as soon as its callback returns.
 */
final class Compositor implements SurfaceTexture.OnFrameAvailableListener {
    private static final String TAG = "AnyAuto";
    private static final int EGL_RECORDABLE_ANDROID = 0x3142;

    private static final String VERTEX =
            "attribute vec4 aPos;\n"
                    + "attribute vec4 aTex;\n"
                    + "uniform mat4 uTexM;\n"
                    + "varying vec2 vTex;\n"
                    + "void main() {\n"
                    + "  gl_Position = aPos;\n"
                    + "  vTex = (uTexM * aTex).xy;\n"
                    + "}\n";
    private static final String FRAGMENT_2D =
            "precision mediump float;\n"
                    + "varying vec2 vTex;\n"
                    + "uniform sampler2D sTex;\n"
                    + "void main() {\n"
                    + "  gl_FragColor = texture2D(sTex, vTex);\n"
                    + "}\n";
    // a bitmap's first row is the top, GL's t = 0 is the bottom: t' = 1 - t
    private static final float[] FLIP_Y = {1, 0, 0, 0, 0, -1, 0, 0, 0, 0, 1, 0, 0, 1, 0, 1};

    // overlay kinds
    static final int NONE = 0, IDLE = 1, CONNECTING = 2, PROBLEM = 3;

    // Các nút trên thanh điều hướng dưới cùng (toàn màn hình), từ trái sang phải
    static final int NAV_BACK = 0, NAV_APPS = 1, NAV_KEYBOARD = 2, NAV_SPLIT = 3, NAV_RESET = 4, NAV_CLOSE = 5;
    private static final int[] NAV_ICONS = {R.drawable.ic_back, R.drawable.ic_apps, R.drawable.ic_keyboard,
            R.drawable.ic_split, R.drawable.ic_reset, R.drawable.ic_close};
    private static final String[] NAV_LABELS = {"Back", "Apps", "Phím", "Chia đôi", "Reset", "Đóng"};

    // Các nút trên thanh điều hướng dưới mỗi màn hình (chế độ chia đôi), từ trái sang phải
    static final int SPLIT_BACK = 0, SPLIT_FOCUS = 1, SPLIT_SWAP_APPS = 2, SPLIT_APPS = 3, SPLIT_RESET = 4, SPLIT_CLOSE = 5;
    private static final int[] SPLIT_ICONS = {R.drawable.ic_back, R.drawable.ic_touch, R.drawable.ic_swap_horiz,
            R.drawable.ic_apps, R.drawable.ic_reset, R.drawable.ic_close};
    private static final String[] SPLIT_LABELS = {"Back", "Focus", "Đổi chỗ", "Apps", "Reset", "Đóng"};

    private static final int NAV_BG = 0xFF16171A;
    private static final int FOCUS_ACCENT = 0xFF3B82F6;
    private static final int FOCUS_BG = 0x1A3B82F6;
    private static final long NAV_PRESS_MS = 180;
    // the pointer: ring radius and the bitmap's size, dp
    private static final float CURSOR_RING_DP = 14, CURSOR_BOX_DP = 40;

    private static final String FRAGMENT =
            "#extension GL_OES_EGL_image_external : require\n"
                    + "precision mediump float;\n"
                    + "varying vec2 vTex;\n"
                    + "uniform samplerExternalOES sTex;\n"
                    + "void main() {\n"
                    + "  gl_FragColor = texture2D(sTex, vTex);\n"
                    + "}\n";
    // full-viewport quad as a triangle strip: x, y, s, t
    private static final float[] QUAD = {
            -1, -1, 0, 0,
            1, -1, 1, 0,
            -1, 1, 0, 1,
            1, 1, 1, 1,
    };

    private final Context context;
    private final HandlerThread thread = new HandlerThread("anyauto-gl");
    private final Handler gl;
    private EGLDisplay dpy = EGL14.EGL_NO_DISPLAY;
    private EGLContext ctx = EGL14.EGL_NO_CONTEXT;
    private EGLConfig config;
    private EGLSurface pbuffer = EGL14.EGL_NO_SURFACE;
    private EGLSurface window = EGL14.EGL_NO_SURFACE;
    private int surfaceW, surfaceH;
    // The phone preview is a second output of the same car compositor, never a second display.
    private EGLSurface previewWindow = EGL14.EGL_NO_SURFACE;
    private int previewW, previewH;
    private final Rect content = new Rect();
    private int program, aPos, aTex, uTexM, texture;
    private int program2, aPos2, aTex2, uTexM2, overlayTex, navTex;
    private final Rect nav = new Rect();
    private boolean navReady, navSplit, navActiveRight, navLeftOpen, navRightOpen;
    private int navPressed = -1;
    private int navPressedSlot = -1;
    private final Runnable navRelease = () -> {
        navPressed = -1;
        navPressedSlot = -1;
        renderNav();
        draw();
    };
    private int dpi = 160;
    private int cursorTex, cursorDownTex, cursorSize, cursorDpi;
    private float cursorX, cursorY;
    private boolean cursorShown, cursorDown;
    private final Runnable cursorRelease = () -> {
        cursorDown = false;
        draw();
    };
    private int overlayKind = NONE;
    private String overlayTitle, overlayHint;
    private boolean overlayReady;
    private FloatBuffer quad;
    private SurfaceTexture texIn;
    private Surface input;
    private final float[] texM = new float[16];
    private boolean haveFrame;

    private int texture2;
    private SurfaceTexture texIn2;
    private Surface input2;
    private final float[] texM2_split = new float[16];
    private boolean haveFrame2;
    private boolean splitMode;

    private volatile boolean released;

    Compositor(Context context) {
        this.context = context;
        thread.start();
        gl = new Handler(thread.getLooper());
        runSync(this::setUp);
    }

    /** The surface the virtual display draws into; its buffers are the content size. */
    Surface input() {
        return input;
    }

    /** The surface for slot 1 (right app in split screen mode). */
    Surface input2() {
        return input2;
    }

    /** Draws into this screen surface from now on (waits until done). */
    void attach(Surface s, int w, int h) {
        runSync(() -> {
            dropWindow();
            try {
                window = EGL14.eglCreateWindowSurface(dpy, config, s, new int[]{EGL14.EGL_NONE}, 0);
            } catch (RuntimeException e) {
                window = EGL14.EGL_NO_SURFACE;
            }
            if (window == null || window == EGL14.EGL_NO_SURFACE) {
                Log.w(TAG, "compositor: no EGL surface for the screen (0x"
                        + Integer.toHexString(EGL14.eglGetError()) + ")");
                window = EGL14.EGL_NO_SURFACE;
                return;
            }
            surfaceW = w;
            surfaceH = h;
            renderOverlay();
            draw();
        });
    }

    /** Updates geometry without tearing down an EGL window backed by the same Surface. */
    void resizeOutput(int w, int h) {
        runSync(() -> {
            if (window == EGL14.EGL_NO_SURFACE) return;
            surfaceW = w;
            surfaceH = h;
            draw();
        });
    }

    /** Stops drawing into the screen surface and lets go of it (waits until done). */
    void detach() {
        runSync(this::dropWindow);
    }

    /** Starts or replaces the phone preview output without disturbing the car surface. */
    void attachPreview(Surface s, int w, int h) {
        runSync(() -> {
            dropPreviewWindow();
            try {
                previewWindow = EGL14.eglCreateWindowSurface(dpy, config, s, new int[]{EGL14.EGL_NONE}, 0);
            } catch (RuntimeException e) {
                previewWindow = EGL14.EGL_NO_SURFACE;
            }
            if (previewWindow == null || previewWindow == EGL14.EGL_NO_SURFACE) {
                Log.w(TAG, "compositor: no EGL surface for the phone preview (0x"
                        + Integer.toHexString(EGL14.eglGetError()) + ")");
                previewWindow = EGL14.EGL_NO_SURFACE;
                return;
            }
            previewW = w;
            previewH = h;
            draw();
        });
    }

    /** Stops the phone preview only; the car keeps receiving frames. */
    void detachPreview() {
        runSync(this::dropPreviewWindow);
    }

    /** Where in the screen surface the display goes, and so the size of {@link #input()}'s buffers. */
    boolean content(Rect r, int dpi) {
        return content(r, dpi, false);
    }

    /** Returns false when the GL thread has not applied the input-buffer geometry. */
    boolean content(Rect r, int dpi, boolean split) {
        Rect copy = new Rect(r);
        // Mirror resizes the shell virtual display immediately after this call.  Make the input
        // buffers match first: posting this asynchronously can leave a full display attached to
        // the former half-width split buffer for one or more frames.
        return runSync(() -> {
            boolean changed = !content.equals(copy) || splitMode != split;
            content.set(copy);
            this.dpi = Math.max(1, dpi);
            splitMode = split;
            int w = split ? copy.width() / 2 : copy.width();
            int h = copy.height();
            if (w > 0 && h > 0) {
                texIn.setDefaultBufferSize(w, h);
                texIn2.setDefaultBufferSize(w, h);
            }
            if (changed) {
                // Virtual displays are recreated for a layout transition; do not stretch their
                // former frame into the new full/split viewport while waiting for fresh input.
                haveFrame = false;
                haveFrame2 = false;
            }
            renderOverlay();
            if (cursorDpi != this.dpi) renderCursor();
            draw();
        });
    }

    /** The pointer's point in screen-surface pixels, and whether it shows. */
    void cursor(float x, float y, boolean shown) {
        gl.post(() -> {
            if (x == cursorX && y == cursorY && shown == cursorShown) return;
            cursorX = x;
            cursorY = y;
            cursorShown = shown;
            if (shown && cursorDpi != dpi) renderCursor();
            draw();
        });
    }

    /** The pointer clicks: its ring fills for a moment. */
    void cursorPressed() {
        gl.post(() -> {
            gl.removeCallbacks(cursorRelease);
            cursorDown = true;
            draw();
            gl.postDelayed(cursorRelease, NAV_PRESS_MS);
        });
    }

    /** What to draw instead of the app: {@link #NONE} shows the app's frames. */
    void overlay(int kind, String title, String hint) {
        gl.post(() -> {
            if (kind == overlayKind && TextUtils.equals(title, overlayTitle) && TextUtils.equals(hint, overlayHint)) {
                return;
            }
            overlayKind = kind;
            overlayTitle = title;
            overlayHint = hint;
            renderOverlay();
            draw();
        });
    }

    /**
     * Thanh điều hướng nằm dưới cùng màn hình (rỗng = ẩn). Ở chế độ chia đôi, thanh tự chia làm 2
     * phần độc lập cho màn Trái và Phải kèm chỉ báo bên đang Focus.
     */
    void nav(Rect r, boolean split, boolean activeRight, boolean leftOpen, boolean rightOpen) {
        Rect copy = new Rect(r);
        gl.post(() -> {
            if (copy.equals(nav) && split == navSplit && activeRight == navActiveRight
                    && leftOpen == navLeftOpen && rightOpen == navRightOpen) return;
            nav.set(copy);
            navSplit = split;
            navActiveRight = activeRight;
            navLeftOpen = leftOpen;
            navRightOpen = rightOpen;
            renderNav();
            draw();
        });
    }

    /** Làm sáng nút vừa chạm trong chốc lát để phản hồi trực quan. */
    void navPressed(int slot, int button) {
        gl.post(() -> {
            gl.removeCallbacks(navRelease);
            navPressedSlot = slot;
            navPressed = button;
            renderNav();
            draw();
            gl.postDelayed(navRelease, NAV_PRESS_MS);
        });
    }

    /** Xác định slot (0 = Trái/Toàn màn, 1 = Phải) tại tọa độ x trên thanh dưới. */
    static int navSlotAt(Rect bar, boolean split, float x) {
        if (!split || bar.isEmpty()) return 0;
        return x >= bar.left + bar.width() / 2f ? 1 : 0;
    }

    /** Xác định nút (0..4) tại tọa độ x trên thanh dưới, hoặc -1 nếu ngoài phạm vi. */
    static int navButtonAt(Rect bar, boolean split, float x) {
        if (bar.isEmpty()) return -1;
        int n = NAV_ICONS.length;
        if (!split) {
            float slotW = (float) bar.width() / n;
            if (slotW <= 0) return -1;
            int i = (int) Math.floor((x - bar.left) / slotW);
            return i < 0 || i >= n ? -1 : i;
        }
        float halfW = bar.width() / 2f;
        float localX = x - bar.left;
        if (localX >= halfW) localX -= halfW;
        float slotW = halfW / n;
        if (slotW <= 0) return -1;
        int i = (int) Math.floor(localX / slotW);
        return i < 0 || i >= n ? -1 : i;
    }

    /** Tổng số nút hiển thị trên thanh dưới (5 khi toàn màn, 10 khi chia đôi). */
    static int navCount(boolean split) {
        return split ? SPLIT_ICONS.length * 2 : NAV_ICONS.length;
    }

    /** Tọa độ X tâm của nút thứ {@code globalIndex} (0..n-1) trên thanh dưới. */
    static float navCentreX(Rect bar, boolean split, int globalIndex) {
        int n = navCount(split);
        float slotW = (float) bar.width() / n;
        return bar.left + (globalIndex + 0.5f) * slotW;
    }

    /** Chiều cao thanh điều hướng dưới cùng: 44dp, tối đa 1/8 chiều cao màn hình. */
    static int navHeight(int screenH, int dpi) {
        return Math.max(36, Math.min(Math.round(44 * dpi / 160f), screenH / 8));
    }

    private static float navPad(int dpi) {
        return 8 * dpi / 160f;
    }

    void release() {
        released = true;
        gl.post(() -> {
            dropWindow();
            dropPreviewWindow();
            if (input != null) input.release();
            if (texIn != null) texIn.release();
            if (input2 != null) input2.release();
            if (texIn2 != null) texIn2.release();
            if (dpy != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, pbuffer);
                EGL14.eglDestroyContext(dpy, ctx);
                EGL14.eglTerminate(dpy);
            }
            thread.quitSafely();
        });
    }

    @Override
    public void onFrameAvailable(SurfaceTexture st) {
        // GL thread (the listener's handler)
        if (released) return;
        makeCurrent(window != EGL14.EGL_NO_SURFACE ? window : pbuffer);
        st.updateTexImage();
        if (st == texIn2) {
            st.getTransformMatrix(texM2_split);
            haveFrame2 = true;
        } else {
            st.getTransformMatrix(texM);
            haveFrame = true;
        }
        draw();
    }

    // ------------------------------------------------------------------ GL thread

    private void setUp() {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] v = new int[2];
        EGL14.eglInitialize(dpy, v, 0, v, 1);
        config = chooseConfig(true);
        if (config == null) config = chooseConfig(false);
        ctx = EGL14.eglCreateContext(dpy, config, EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        pbuffer = EGL14.eglCreatePbufferSurface(dpy, config,
                new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
        makeCurrent(pbuffer);

        program = link(compile(GLES20.GL_VERTEX_SHADER, VERTEX), compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT));
        aPos = GLES20.glGetAttribLocation(program, "aPos");
        aTex = GLES20.glGetAttribLocation(program, "aTex");
        uTexM = GLES20.glGetUniformLocation(program, "uTexM");
        quad = ByteBuffer.allocateDirect(QUAD.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(QUAD).position(0);

        int[] t = new int[2];
        GLES20.glGenTextures(2, t, 0);
        texture = t[0];
        texture2 = t[1];
        for (int tex : t) {
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        }

        program2 = link(compile(GLES20.GL_VERTEX_SHADER, VERTEX), compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_2D));
        aPos2 = GLES20.glGetAttribLocation(program2, "aPos");
        aTex2 = GLES20.glGetAttribLocation(program2, "aTex");
        uTexM2 = GLES20.glGetUniformLocation(program2, "uTexM");
        overlayTex = texture2D();
        navTex = texture2D();
        cursorTex = texture2D();
        cursorDownTex = texture2D();
        texIn = new SurfaceTexture(texture);
        texIn.setDefaultBufferSize(1, 1);
        texIn.setOnFrameAvailableListener(this, gl);
        input = new Surface(texIn);

        texIn2 = new SurfaceTexture(texture2);
        texIn2.setDefaultBufferSize(1, 1);
        texIn2.setOnFrameAvailableListener(this, gl);
        input2 = new Surface(texIn2);
    }

    private static int texture2D() {
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return t[0];
    }

    private EGLConfig chooseConfig(boolean recordable) {
        int[] attrs = {
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                recordable ? EGL_RECORDABLE_ANDROID : EGL14.EGL_NONE, 1,
                EGL14.EGL_NONE,
        };
        EGLConfig[] out = new EGLConfig[1];
        int[] n = new int[1];
        return EGL14.eglChooseConfig(dpy, attrs, 0, out, 0, 1, n, 0) && n[0] > 0 ? out[0] : null;
    }

    private void draw() {
        if (window != EGL14.EGL_NO_SURFACE) draw(window, surfaceW, surfaceH);
        if (previewWindow != EGL14.EGL_NO_SURFACE) draw(previewWindow, previewW, previewH);
    }

    /** Draws the car coordinate space into one output, scaled to that output's dimensions. */
    private void draw(EGLSurface target, int outW, int outH) {
        if (surfaceW <= 0 || surfaceH <= 0 || outW <= 0 || outH <= 0) return;
        float sx = outW / (float) surfaceW;
        float sy = outH / (float) surfaceH;
        makeCurrent(target);
        GLES20.glViewport(0, 0, outW, outH);
        GLES20.glClearColor(0, 0, 0, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if (!content.isEmpty()) {
            if (overlayKind != NONE && overlayReady) {
                viewport(content, sx, sy, outH);
                quadWith(program2, aPos2, aTex2, uTexM2, GLES20.GL_TEXTURE_2D, overlayTex, FLIP_Y);
            } else if (splitMode) {
                int halfW = content.width() / 2;
                int h = content.height();
                viewport(content.left, content.top, halfW, h, sx, sy, outH);
                if (haveFrame) {
                    quadWith(program, aPos, aTex, uTexM, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture, texM);
                }
                viewport(content.left + halfW, content.top, halfW, h, sx, sy, outH);
                if (haveFrame2) {
                    quadWith(program, aPos, aTex, uTexM, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture2, texM2_split);
                }
                // Đường phân cách mỏng giữa 2 ứng dụng
                int divW = Math.max(2, Math.round(2 * dpi / 160f));
                int divX = Math.round((content.left + halfW - divW / 2f) * sx);
                int divY = outH - Math.round(content.bottom * sy);
                int outDivW = Math.max(1, Math.round(divW * sx));
                int outHgt = Math.max(1, Math.round(h * sy));
                GLES20.glViewport(divX, divY, outDivW, outHgt);
                GLES20.glScissor(divX, divY, outDivW, outHgt);
                GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
                GLES20.glClearColor(0.25f, 0.27f, 0.30f, 1.0f);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
                GLES20.glClearColor(0, 0, 0, 1.0f); // khôi phục màu đen mặc định
            } else if (haveFrame) {
                viewport(content, sx, sy, outH);
                quadWith(program, aPos, aTex, uTexM, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture, texM);
            }
        }
        if (!nav.isEmpty() && navReady) {
            viewport(nav, sx, sy, outH);
            quadWith(program2, aPos2, aTex2, uTexM2, GLES20.GL_TEXTURE_2D, navTex, FLIP_Y);
        }
        if (cursorShown && cursorDpi > 0) {
            // centred on the point; Android bitmaps are premultiplied
            int outCursorW = Math.max(1, Math.round(cursorSize * sx));
            int outCursorH = Math.max(1, Math.round(cursorSize * sy));
            GLES20.glViewport(Math.round(cursorX * sx) - outCursorW / 2,
                    outH - Math.round(cursorY * sy) - outCursorH / 2, outCursorW, outCursorH);
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            quadWith(program2, aPos2, aTex2, uTexM2, GLES20.GL_TEXTURE_2D, cursorDown ? cursorDownTex : cursorTex, FLIP_Y);
            GLES20.glDisable(GLES20.GL_BLEND);
        }
        EGL14.eglSwapBuffers(dpy, target);
    }

    private static void viewport(Rect r, float sx, float sy, int outH) {
        viewport(r.left, r.top, r.width(), r.height(), sx, sy, outH);
    }

    private static void viewport(int x, int y, int w, int h, float sx, float sy, int outH) {
        GLES20.glViewport(Math.round(x * sx), outH - Math.round((y + h) * sy),
                Math.max(1, Math.round(w * sx)), Math.max(1, Math.round(h * sy)));
    }

    private void quadWith(int prog, int pos, int tex, int texMatrix, int target, int textureId, float[] m) {
        GLES20.glUseProgram(prog);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(target, textureId);
        quad.position(0);
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(pos);
        quad.position(2);
        GLES20.glVertexAttribPointer(tex, 2, GLES20.GL_FLOAT, false, 16, quad);
        GLES20.glEnableVertexAttribArray(tex);
        GLES20.glUniformMatrix4fv(texMatrix, 1, false, m, 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    /**
     * The overlay as a bitmap of the content size: black, and a centred column of glyph (60 %
     * white), title (white) and hint (60 % white). Sizes are px at 160 dpi, scaled by the surface
     * dpi; smaller in a dashboard slice, and the hint only when the content is at least 60 % of the
     * surface width (it names the Apps button, which a slice doesn't show).
     */
    private void renderOverlay() {
        overlayReady = false;
        if (overlayKind == NONE || content.isEmpty()) return;
        int w = content.width(), h = content.height();
        float s = dpi / 160f;
        boolean narrow = w < 500 * s;
        int glyph = Math.round((narrow ? 64 : 96) * s);
        float gap = 16 * s, side = 24 * s;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        cv.drawColor(Color.BLACK);

        TextPaint title = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
        title.setColor(Color.WHITE);
        title.setTextSize((narrow ? 24 : 32) * s);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        int textW = Math.max(1, Math.round(w - 2 * side));
        StaticLayout tl = StaticLayout.Builder.obtain(overlayTitle == null ? "" : overlayTitle, 0,
                        overlayTitle == null ? 0 : overlayTitle.length(), title, textW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END).build();
        StaticLayout hl = null;
        boolean wide = surfaceW <= 0 || w >= 0.6f * surfaceW;
        if (overlayHint != null && wide) {
            TextPaint hint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
            hint.setColor(0x99FFFFFF);
            hint.setTextSize(24 * s);
            hl = StaticLayout.Builder.obtain(overlayHint, 0, overlayHint.length(), hint, textW)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(2).build();
        }
        float total = glyph + gap + tl.getHeight() + (hl != null ? gap + hl.getHeight() : 0);
        float y = (h - total) / 2f;

        int res = overlayKind == IDLE ? R.drawable.ic_apps
                : overlayKind == CONNECTING ? R.drawable.ic_shell : R.drawable.ic_phone_alert;
        Drawable d = context.getDrawable(res).mutate();
        d.setTint(0x99FFFFFF);
        int gx = (w - glyph) / 2;
        d.setBounds(gx, Math.round(y), gx + glyph, Math.round(y) + glyph);
        d.draw(cv);
        y += glyph + gap;
        cv.save();
        cv.translate(side, y);
        tl.draw(cv);
        cv.restore();
        if (hl != null) {
            y += tl.getHeight() + gap;
            cv.save();
            cv.translate(side, y);
            hl.draw(cv);
            cv.restore();
        }

        makeCurrent(window != EGL14.EGL_NO_SURFACE ? window : pbuffer);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTex);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0);
        b.recycle();
        overlayReady = true;
    }

    /**
     * Vẽ thanh điều hướng nằm ngang ở cạnh dưới: chế độ toàn màn hình có 1 thanh 5 nút;
     * chế độ chia đôi có 2 thanh độc lập dưới từng màn hình, kèm viền xanh nổi bật ở bên đang Focus.
     */
    private void renderNav() {
        navReady = false;
        if (nav.isEmpty()) return;
        int w = nav.width(), h = nav.height();
        if (w <= 0 || h <= 0) return;
        float s = dpi / 160f;

        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        cv.drawColor(NAV_BG);

        Paint line = new Paint();
        line.setColor(0x26FFFFFF);
        int hair = Math.max(1, Math.round(s));
        cv.drawRect(0, 0, w, hair, line);

        if (!navSplit) {
            drawNavStrip(cv, 0, w, h, s, 0, NAV_ICONS, NAV_LABELS, false, false);
        } else {
            int halfW = w / 2;
            // Nền nhẹ và đường viền sáng phía trên để nhận biết nhanh màn hình đang Focus
            Paint focusFill = new Paint();
            focusFill.setColor(FOCUS_BG);
            Paint focusBar = new Paint();
            focusBar.setColor(FOCUS_ACCENT);
            int accentH = Math.max(2, Math.round(3 * s));
            if (!navActiveRight) {
                cv.drawRect(0, 0, halfW, h, focusFill);
                cv.drawRect(0, 0, halfW, accentH, focusBar);
            } else {
                cv.drawRect(halfW, 0, w, h, focusFill);
                cv.drawRect(halfW, 0, w, accentH, focusBar);
            }

            drawNavStrip(cv, 0, halfW, h, s, 0, SPLIT_ICONS, SPLIT_LABELS, true, !navActiveRight);
            drawNavStrip(cv, halfW, w - halfW, h, s, 1, SPLIT_ICONS, SPLIT_LABELS, true, navActiveRight);

            // Đường phân cách giữa 2 thanh điều khiển Trái/Phải
            int divW = Math.max(2, Math.round(2 * s));
            Paint div = new Paint();
            div.setColor(0xFF3F434A);
            cv.drawRect(halfW - divW / 2f, 0, halfW + divW / 2f, h, div);
        }

        makeCurrent(window != EGL14.EGL_NO_SURFACE ? window : pbuffer);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, navTex);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0);
        b.recycle();
        navReady = true;
    }

    private void drawNavStrip(Canvas cv, int x0, int stripW, int h, float s, int slotIndex,
                              int[] icons, String[] labels, boolean isSplit, boolean isFocusedPane) {
        int count = icons.length;
        float btnW = (float) stripW / count;
        if (btnW <= 0) return;

        int glyph = Math.round(Math.min(22 * s, Math.min(h * 0.52f, btnW * 0.48f)));
        TextPaint label = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
        label.setTextSize(10 * s);
        label.setTextAlign(android.graphics.Paint.Align.CENTER);
        float labelGap = 2 * s;
        Paint.FontMetrics fm = label.getFontMetrics();
        float labelH = fm.descent - fm.ascent;
        boolean showLabels = h >= glyph + labelGap + labelH + 10 * s && btnW >= 46 * s;

        Paint press = new Paint(Paint.ANTI_ALIAS_FLAG);
        press.setColor(0x33FFFFFF);
        Paint focusPill = new Paint(Paint.ANTI_ALIAS_FLAG);
        focusPill.setColor(0x333B82F6);

        boolean paneOpen = isSplit ? (slotIndex == 0 ? navLeftOpen : navRightOpen) : navLeftOpen;

        for (int i = 0; i < count; i++) {
            boolean on;
            if (isSplit) {
                on = paneOpen || i == SPLIT_FOCUS || i == SPLIT_SWAP_APPS || i == SPLIT_APPS || i == SPLIT_RESET;
            } else {
                on = navLeftOpen || i == NAV_APPS || i == NAV_SPLIT || i == NAV_RESET;
            }

            float left = x0 + i * btnW;
            boolean pressed = (navPressed == i && navPressedSlot == slotIndex && on);
            if (pressed) {
                float in = 4 * s;
                cv.drawRoundRect(left + in, in, left + btnW - in, h - in, 10 * s, 10 * s, press);
            } else if (isSplit && i == SPLIT_FOCUS && isFocusedPane) {
                float in = 4 * s;
                cv.drawRoundRect(left + in, in, left + btnW - in, h - in, 10 * s, 10 * s, focusPill);
            }

            int fg;
            if (!on) {
                fg = 0x55FFFFFF;
            } else if (isSplit && i == SPLIT_FOCUS) {
                fg = isFocusedPane ? 0xFF60A5FA : 0x99FFFFFF;
            } else {
                fg = 0xFFFFFFFF;
            }

            float blockH = glyph + (showLabels ? labelGap + labelH : 0);
            float y = (h - blockH) / 2f + (isSplit ? 1.5f * s : 0);
            int gx = Math.round(left + (btnW - glyph) / 2f);
            Drawable d = context.getDrawable(icons[i]).mutate();
            d.setTint(fg);
            d.setBounds(gx, Math.round(y), gx + glyph, Math.round(y) + glyph);
            d.draw(cv);

            if (showLabels) {
                label.setColor(!on ? 0x55FFFFFF : (isSplit && i == SPLIT_FOCUS && isFocusedPane ? 0xFF93C5FD : 0xCCFFFFFF));
                cv.drawText(labels[i], left + btnW / 2f, y + glyph + labelGap - fm.ascent, label);
            }
        }
    }

    /**
     * The pointer as two bitmaps (normal, and pressed with the ring filled): a white ring with a
     * dark edge, so it shows on light and dark apps, and a dot at the point it clicks. Sizes are
     * px at 160 dpi, scaled by the surface dpi.
     */
    private void renderCursor() {
        float s = dpi / 160f;
        cursorSize = Math.max(8, Math.round(CURSOR_BOX_DP * s));
        float c = cursorSize / 2f, r = CURSOR_RING_DP * s, w = 3 * s, edge = 1.5f * s;
        for (int pass = 0; pass < 2; pass++) {
            Bitmap b = Bitmap.createBitmap(cursorSize, cursorSize, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(b);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            if (pass == 1) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(0x66FFFFFF);
                cv.drawCircle(c, c, r, p);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(w + 2 * edge);
            p.setColor(0xB3000000);
            cv.drawCircle(c, c, r, p);
            p.setStrokeWidth(w);
            p.setColor(Color.WHITE);
            cv.drawCircle(c, c, r, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xB3000000);
            cv.drawCircle(c, c, 2.5f * s + edge, p);
            p.setColor(Color.WHITE);
            cv.drawCircle(c, c, 2.5f * s, p);
            makeCurrent(window != EGL14.EGL_NO_SURFACE ? window : pbuffer);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, pass == 0 ? cursorTex : cursorDownTex);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0);
            b.recycle();
        }
        cursorDpi = dpi;
    }

    private void dropWindow() {
        if (window == EGL14.EGL_NO_SURFACE) return;
        makeCurrent(pbuffer);
        EGL14.eglDestroySurface(dpy, window);
        window = EGL14.EGL_NO_SURFACE;
    }

    private void dropPreviewWindow() {
        if (previewWindow == EGL14.EGL_NO_SURFACE) return;
        makeCurrent(pbuffer);
        EGL14.eglDestroySurface(dpy, previewWindow);
        previewWindow = EGL14.EGL_NO_SURFACE;
        previewW = previewH = 0;
    }

    private void makeCurrent(EGLSurface s) {
        EGL14.eglMakeCurrent(dpy, s, s, ctx);
    }

    private static int compile(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException("shader: " + GLES20.glGetShaderInfoLog(s));
        return s;
    }

    private static int link(int vs, int fs) {
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, vs);
        GLES20.glAttachShader(p, fs);
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException("program: " + GLES20.glGetProgramInfoLog(p));
        return p;
    }

    /** True only after the GL-thread operation actually completed. */
    private boolean runSync(Runnable r) {
        if (Thread.currentThread() == thread) {
            r.run();
            return true;
        }
        CountDownLatch done = new CountDownLatch(1);
        gl.post(() -> {
            try {
                r.run();
            } finally {
                done.countDown();
            }
        });
        try {
            return done.await(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
