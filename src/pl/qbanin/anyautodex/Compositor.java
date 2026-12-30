package pl.qbanin.anyautodex;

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

    // the navigation bar's buttons, top to bottom
    static final int NAV_BACK = 0, NAV_APPS = 1, NAV_KEYBOARD = 2, NAV_CLOSE = 3, NAV_HIDE = 4;
    private static final int[] NAV_ICONS = {R.drawable.ic_back, R.drawable.ic_apps, R.drawable.ic_keyboard,
            R.drawable.ic_close, R.drawable.ic_chevron_left};
    // Hide points to the screen edge the bar goes to
    private static final int NAV_HIDE_RIGHT = R.drawable.ic_chevron_right;
    private static final String[] NAV_LABELS = {"Back", "Apps", "Keyboard", "Close", "Hide"};
    private static final String[] NAV_LABELS_DEX = {"Back", "DeX home", "Keyboard", "Exit DeX", "Hide"};
    private static final int NAV_BG = 0xFF16171A;
    private static final int NAV_BG_SUN = 0xFFF2F2F2;
    private static final long NAV_PRESS_MS = 180;
    private static final long NAV_PRESS_MS_SUN = 250;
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
    private boolean swapFailed; // said once per screen surface
    private final Rect content = new Rect();
    private int program, aPos, aTex, uTexM, texture;
    private int program2, aPos2, aTex2, uTexM2, overlayTex, navTex, taskTex;
    private final Rect taskBar = new Rect(); // DeX taskbar strip at the content's bottom; empty: hidden
    private boolean taskReady, taskActive;
    private String taskLast = "";
    private final Rect nav = new Rect();
    private boolean navAppOpen, navReady, navRight, navDex, sunMode;
    private int navSkip;
    private int navPressed = -1;
    private final Runnable navRelease = () -> {
        navPressed = -1;
        renderNav();
        draw();
    };
    private int dpi = 160;
    private int cursorTex, cursorDownTex, cursorSize, cursorDpi;
    private int ghostTex;
    private final Rect ghost = new Rect();
    private final Rect ghostFrom = new Rect();
    private final Rect ghostTo = new Rect();
    private String ghostLabel = "";
    private boolean ghostReady;
    private boolean ghostAnim;
    private boolean ghostCommitted;
    private long ghostStart;
    private final Runnable[] ghostTick = new Runnable[1];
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
    private volatile Surface input; // null until setUp is done
    private final float[] texM = new float[16];
    private boolean haveFrame;
    private volatile boolean released;

    Compositor(Context context) {
        this.context = context;
        thread.start();
        gl = new Handler(thread.getLooper());
        ghostTick[0] = () -> {
            if (ghostAnim) {
                draw();
                if (ghostAnim) gl.postDelayed(ghostTick[0], 16);
            }
        };
        runSync(this::setUp);
    }

    /**
     * The surface the virtual display draws into; its buffers are the content size. Null while the
     * GL thread is still setting up (the constructor waits only a second for it).
     */
    Surface input() {
        return input;
    }

    /** A fresh surface on the input SurfaceTexture, for a producer that is not the virtual display (the DeX stream). */
    Surface attachInput(int w, int h) {
        runSync(() -> texIn.setDefaultBufferSize(Math.max(1, w), Math.max(1, h)));
        return new Surface(texIn);
    }

    /** Draws into this screen surface from now on (waits until done); false if no EGL surface came up. */
    boolean attach(Surface s, int w, int h) {
        boolean[] ok = {false};
        boolean done = runSync(() -> {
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
            ok[0] = true;
            surfaceW = w;
            surfaceH = h;
            swapFailed = false;
            renderOverlay();
            ok[0] = draw();
        });
        return !done || ok[0];
    }

    /** Stops drawing into the screen surface and lets go of it (waits until done). */
    boolean detach() {
        return runSync(this::dropWindow);
    }

    /** Where in the screen surface the display goes, and so the size of {@link #input()}'s buffers. */
    void content(Rect r, int dpi) {
        content(r, r.width(), r.height(), dpi);
    }

    /**
     * Where in the screen surface the display goes ({@code r}, physical car pixels) and the
     * {@link #input()} buffer size ({@code texW} x {@code texH}, which may be supersampled
     * for the display-resolution setting). The GL viewport and the cursor stay at the
     * physical size; only the texture buffer is the virtual size.
     */
    void content(Rect r, int texW, int texH, int dpi) {
        Rect copy = new Rect(r);
        int w = Math.max(1, texW), h = Math.max(1, texH);
        gl.post(() -> {
            content.set(copy);
            this.dpi = Math.max(1, dpi);
            texIn.setDefaultBufferSize(w, h);
            renderOverlay();
            if (cursorDpi != this.dpi) renderCursor();
            draw();
        });
    }

    /** The snap ghost (PRIV-293): a dashed outline + label over {@code r} in screen-surface px. */
    void snapGhost(Rect r, String label) {
        Rect copy = new Rect(r);
        gl.post(() -> {
            if (copy.isEmpty()) {
                ghost.setEmpty();
                ghostAnim = false;
                ghostReady = false;
                draw();
                return;
            }
            if (ghost.equals(copy) && label.equals(ghostLabel) && !ghostAnim) return;
            ghostAnim = false;
            ghostCommitted = false;
            ghost.set(copy);
            ghostLabel = label;
            renderGhost();
            draw();
        });
    }

    /** The snap ghost animates {@code from} -> {@code to} over 150 ms (ease-out), dashed when committed. */
    void snapGhostAnim(Rect from, Rect to, String label) {
        Rect f = new Rect(from), t = new Rect(to);
        gl.post(() -> {
            if (t.isEmpty()) {
                ghost.setEmpty();
                ghostAnim = false;
                ghostReady = false;
                draw();
                return;
            }
            ghostFrom.set(f);
            ghostTo.set(t);
            ghostLabel = label;
            ghostAnim = true;
            ghostCommitted = true;
            ghostStart = android.os.SystemClock.uptimeMillis();
            gl.removeCallbacks(ghostTick[0]);
            gl.post(ghostTick[0]);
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
    /** Whether the IDLE overlay is up (a tap on it resumes the last DeX app). */
    boolean overlayIsIdle() { return overlayKind == IDLE; }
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
     * The navigation bar goes into this rect of the screen surface (empty: no bar), at the right
     * edge or the left; its buttons start {@code skipTop} px below the rect's top (on the right,
     * below Android Auto's own button). All buttons but Apps are dimmed while no app is open.
     */
    void nav(Rect r, int skipTop, boolean right, boolean appOpen) {
        Rect copy = new Rect(r);
        gl.post(() -> {
            if (copy.equals(nav) && skipTop == navSkip && right == navRight && appOpen == navAppOpen) return;
            nav.set(copy);
            navSkip = skipTop;
            navRight = right;
            navAppOpen = appOpen;
            renderNav();
            draw();
        });
    }

    /** Lights up a navigation button for a moment, so a tap on it shows. */
    void navPressed(int button) {
        gl.post(() -> {
            gl.removeCallbacks(navRelease);
            navPressed = button;
            renderNav();
            draw();
            gl.postDelayed(navRelease, sunMode ? NAV_PRESS_MS_SUN : NAV_PRESS_MS);
        });
    }

    /** DeX vs Apps label set and sun/high-contrast bar. Re-renders only on change. */
    void navMode(boolean dex, boolean sun) {
        gl.post(() -> {
            if (dex == navDex && sun == sunMode) return;
            navDex = dex;
            sunMode = sun;
            if (!nav.isEmpty()) renderNav();
            draw();
        });
    }

    /** DeX taskbar: 48 dp strip at the content's bottom, only while DeX is ACTIVE
     *  and a last app is known (resume it, or Close it). Empty label: hidden. */
    void taskbar(Rect r, String lastLabel, boolean active) {
        Rect copy = new Rect(r);
        String lbl = lastLabel == null ? "" : lastLabel;
        gl.post(() -> {
            if (copy.equals(taskBar) && lbl.equals(taskLast) && active == taskActive) return;
            taskBar.set(copy);
            taskLast = lbl;
            taskActive = active;
            renderTaskbar();
            draw();
        });
    }

    /** Whether a tap x is in the taskbar's Close zone (right quarter). */
    static boolean taskbarClose(Rect r, float x) { return NavGeometry.inCloseZone(x, r.right, r.width()); }

    private void renderTaskbar() {
        taskReady = false;
        if (taskBar.isEmpty() || !taskActive || taskLast.isEmpty()) return;
        int w = taskBar.width(), h = taskBar.height();
        float s = dpi / 160f;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        cv.drawColor(0xCC101418);
        int thumb = Math.round(48 * s);
        Paint thumbPaint = new Paint(); thumbPaint.setColor(0xFF2A4A6B); cv.drawRect(0, 0, thumb, h, thumbPaint);
        Paint t = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        t.setColor(0xFFFFFFFF);
        t.setTextSize(16 * s);
        t.setTextAlign(Paint.Align.CENTER);
        cv.drawText(taskLast.substring(0, 1).toUpperCase(), thumb / 2f, h / 2f - t.getFontMetrics().ascent / 2f - t.getFontMetrics().descent / 2f, t);
        TextPaint lab = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        lab.setColor(0xFFFFFFFF);
        lab.setTextSize(13 * s);
        Paint close = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        close.setColor(0x99FFFFFF);
        close.setTextSize(13 * s);
        close.setTextAlign(Paint.Align.RIGHT);
        // Ellipsis: clip the label to w - thumb - 2*closeWidth, never under Close.
        int closeW = Math.round(close.measureText("Close"));
        int maxW = Math.max(0, w - thumb - Math.round(24 * s) - 2 * closeW);
        StaticLayout sl = StaticLayout.Builder.obtain(taskLast, 0, taskLast.length(), lab, maxW)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setMaxLines(1)
                .setEllipsize(TextUtils.TruncateAt.END).build();
        cv.save();
        cv.translate(thumb + 12 * s, h / 2f - sl.getHeight() / 2f);
        sl.draw(cv);
        cv.restore();
        cv.drawText("Close", w - 12 * s, h / 2f - close.getFontMetrics().ascent / 2f - close.getFontMetrics().descent / 2f, close);
        makeCurrent(window != EGL14.EGL_NO_SURFACE ? window : pbuffer);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, taskTex);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0);
        b.recycle();
        taskReady = true;
    }

    /** The button under y in a bar of this rect, top to bottom, or -1. Same layout as renderNav. */
    /** The button under y in a bar of this rect, top to bottom, or -1. Same layout as renderNav. */
    static int navButton(Rect bar, int skipTop, int dpi, float y) {
        return NavGeometry.buttonAt(bar.top, bar.height(), skipTop, dpi, NAV_ICONS.length, y);
    }

    /** How many buttons the bar has. */
    static int navCount() { return NAV_ICONS.length; }

    /** The middle of button {@code i} in a bar of this rect, as y in the screen surface. */
    static float navCentreY(Rect bar, int skipTop, int dpi, int i) {
        return NavGeometry.centreY(bar.top, bar.height(), skipTop, dpi, NAV_ICONS.length, i);
    }

    /** The bar's width for a screen: 92 dp, at most a sixth of the screen's width. */
    static int navWidth(int screenW, int dpi) { return NavGeometry.widthPx(screenW, dpi); }

    private static float navPad(int dpi) {
        return 8 * dpi / 160f;
    }

    void release() {
        released = true;
        gl.post(() -> {
            dropWindow();
            if (input != null) input.release();
            if (texIn != null) texIn.release();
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
        st.updateTexImage(); // always: frees the display's buffer even with no screen surface
        st.getTransformMatrix(texM);
        haveFrame = true;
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

        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        texture = t[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        program2 = link(compile(GLES20.GL_VERTEX_SHADER, VERTEX), compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_2D));
        aPos2 = GLES20.glGetAttribLocation(program2, "aPos");
        aTex2 = GLES20.glGetAttribLocation(program2, "aTex");
        uTexM2 = GLES20.glGetUniformLocation(program2, "uTexM");
        overlayTex = texture2D();
        navTex = texture2D();
        taskTex = texture2D();
        cursorTex = texture2D();
        cursorDownTex = texture2D();
        ghostTex = texture2D();

        texIn = new SurfaceTexture(texture);
        texIn.setDefaultBufferSize(1, 1);
        texIn.setOnFrameAvailableListener(this, gl);
        input = new Surface(texIn);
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

    /** Draws one frame; false if the first swap failed (the surface is not ready yet). */
    private boolean draw() {
        if (window == EGL14.EGL_NO_SURFACE) return false;
        makeCurrent(window);
        GLES20.glViewport(0, 0, surfaceW, surfaceH);
        GLES20.glClearColor(0, 0, 0, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if (!content.isEmpty()) {
            // GL's origin is bottom-left
            GLES20.glViewport(content.left, surfaceH - content.bottom, content.width(), content.height());
            if (overlayKind != NONE && overlayReady) {
                quadWith(program2, aPos2, aTex2, uTexM2, GLES20.GL_TEXTURE_2D, overlayTex, FLIP_Y);
            } else if (haveFrame) {
                quadWith(program, aPos, aTex, uTexM, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture, texM);
            }
        }
        if (!taskBar.isEmpty() && taskReady) {
            GLES20.glViewport(taskBar.left, surfaceH - taskBar.bottom, taskBar.width(), taskBar.height());
            quadWith(program2, aPos2, aTex2, uTexM2, GLES20.GL_TEXTURE_2D, taskTex, FLIP_Y);
        }
        if (!nav.isEmpty() && navReady) {
            GLES20.glViewport(nav.left, surfaceH - nav.bottom, nav.width(), nav.height());
            quadWith(program2, aPos2, aTex2, uTexM2, GLES20.GL_TEXTURE_2D, navTex, FLIP_Y);
        }
        if (!ghost.isEmpty() && ghostReady) {
            if (ghostAnim) {
                int elapsed = (int) (android.os.SystemClock.uptimeMillis() - ghostStart);
                if (elapsed >= DexSnap.ANIM_MS) {
                    ghostAnim = false;
                    if (!ghost.equals(ghostTo)) {
                        ghost.set(ghostTo);
                        renderGhost();
                    }
                } else if (!ghost.equals(interpolatedGhost(elapsed))) {
                    ghost.set(interpolatedGhost(elapsed));
                    renderGhost();
                }
            }
            GLES20.glViewport(ghost.left, surfaceH - ghost.bottom, ghost.width(), ghost.height());
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            quadWith(program2, aPos2, aTex2, uTexM2, GLES20.GL_TEXTURE_2D, ghostTex, FLIP_Y);
            GLES20.glDisable(GLES20.GL_BLEND);
        }
        if (cursorShown && cursorDpi > 0) {
            // centred on the point; Android bitmaps are premultiplied
            int half = cursorSize / 2;
            GLES20.glViewport(Math.round(cursorX) - half, surfaceH - Math.round(cursorY) - half, cursorSize, cursorSize);
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
            quadWith(program2, aPos2, aTex2, uTexM2, GLES20.GL_TEXTURE_2D, cursorDown ? cursorDownTex : cursorTex, FLIP_Y);
            GLES20.glDisable(GLES20.GL_BLEND);
        }
        boolean ok = EGL14.eglSwapBuffers(dpy, window);
        if (!ok && !swapFailed) {
            swapFailed = true;
            int e = EGL14.eglGetError();
            if (e != EGL14.EGL_SUCCESS) {
                // The surface is not ready yet (or is going away): let go of it, the
                // caller re-attaches when the next surface arrives.
                Log.w(TAG, "compositor: swap failed (0x" + Integer.toHexString(e) + ")");
                dropWindow();
            }
        }
        return ok;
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
     * The navigation bar as a bitmap of its rect: a dark column with a hairline on the app's side,
     * and five equal slots of glyph + label below the skipped top (the label only where a slot is
     * tall enough). Sizes are px at 160 dpi, scaled by the surface dpi.
     */
    private void renderNav() {
        navReady = false;
        if (nav.isEmpty()) return;
        int w = nav.width(), h = nav.height();
        float s = dpi / 160f, pad = navPad(dpi);
        float slot = NavGeometry.slotHeight(h, navSkip, dpi, NAV_ICONS.length);
        if (slot <= 0) return;
        int glyph = Math.round(Math.min(28 * s, slot * 0.45f));
        TextPaint label = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
        label.setTextSize((sunMode ? 14 : 12) * s);
        label.setTextAlign(android.graphics.Paint.Align.CENTER);
        float labelGap = 4 * s;
        Paint.FontMetrics fm = label.getFontMetrics();
        float labelH = fm.descent - fm.ascent;
        String[] labelsForMode = navDex ? NAV_LABELS_DEX : NAV_LABELS;
        // Guard on the longest label of THIS mode (not just "Keyboard"):
        // hide labels when even the longest one would overflow the bar width.
        String longest = "";
        for (String l : labelsForMode) if (l.length() > longest.length()) longest = l;
        boolean labels = label.measureText(longest) <= w - 4 * s
                && slot >= glyph + labelGap + labelH + 12 * s;

        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        cv.drawColor(sunMode ? NAV_BG_SUN : NAV_BG);
        Paint line = new Paint();
        line.setColor(sunMode ? 0x26000000 : 0x26FFFFFF);
        int hair = Math.max(1, Math.round(s));
        if (navRight) cv.drawRect(0, 0, hair, h, line);
        else cv.drawRect(w - hair, 0, w, h, line);
        Paint press = new Paint(Paint.ANTI_ALIAS_FLAG);
        press.setColor(sunMode ? 0x33000000 : 0x33FFFFFF);
        for (int i = 0; i < NAV_ICONS.length; i++) {
            boolean on = navAppOpen || i == NAV_APPS;
            if (navDex && i == NAV_KEYBOARD) on = false; // Keyboard is a no-op in DeX
            int fg = sunMode ? (on ? 0xFF000000 : 0xFF333333) : (on ? 0xFFFFFFFF : 0x99FFFFFF); // 0x99 dim: ~6.3:1 on NAV_BG
            float top = navSkip + pad + i * slot;
            if (i == navPressed && (on || (navDex && i == NAV_KEYBOARD))) {
                // Press highlight: stronger (0x99) for Keyboard in DeX, where it is
                // the only live button besides Back/Apps.
                Paint hl = (navDex && i == NAV_KEYBOARD)
                        ? new Paint(Paint.ANTI_ALIAS_FLAG) : press;
                if (hl != press) hl.setColor(sunMode ? 0x66000000 : 0x99FFFFFF);
                float in = 6 * s;
                cv.drawRoundRect(in, top + in / 2, w - in, top + slot - in / 2, 12 * s, 12 * s, hl);
            }
            float block = glyph + (labels ? labelGap + labelH : 0);
            float y = top + (slot - block) / 2f;
            Drawable d = context.getDrawable(i == NAV_HIDE && navRight ? NAV_HIDE_RIGHT : NAV_ICONS[i]).mutate();
            d.setTint(fg);
            int gx = (w - glyph) / 2;
            d.setBounds(gx, Math.round(y), gx + glyph, Math.round(y) + glyph);
            d.draw(cv);
            if (labels) {
                label.setColor(sunMode ? (on ? 0xFF000000 : 0xFF333333) : (on ? 0xCCFFFFFF : 0x99FFFFFF));
                cv.drawText(labelsForMode[i], w / 2f, y + glyph + labelGap - fm.ascent, label);
            }
        }

        makeCurrent(window != EGL14.EGL_NO_SURFACE ? window : pbuffer);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, navTex);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0);
        b.recycle();
        navReady = true;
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

    private Rect interpolatedGhost(int elapsedMs) {
        double e = DexSnap.easeOut(elapsedMs);
        return new Rect(
                (int) Math.round(ghostFrom.left + (ghostTo.left - ghostFrom.left) * e),
                (int) Math.round(ghostFrom.top + (ghostTo.top - ghostFrom.top) * e),
                (int) Math.round(ghostFrom.right + (ghostTo.right - ghostFrom.right) * e),
                (int) Math.round(ghostFrom.bottom + (ghostTo.bottom - ghostFrom.bottom) * e));
    }

    private void renderGhost() {
        ghostReady = false;
        if (ghost.isEmpty()) return;
        int w = ghost.width(), h = ghost.height();
        float s = dpi / 160f;
        Bitmap b = Bitmap.createBitmap(Math.max(1, w), Math.max(1, h), Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Paint fill = new Paint();
        fill.setColor(0x2EFFFFFF);
        cv.drawRect(0, 0, w, h, fill);
        Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(Math.max(2f, 3 * s));
        edge.setColor(0xFFFFFFFF);
        float inset = edge.getStrokeWidth();
        if (ghostCommitted) {
            // dashed outline: the snap committed, waiting for the confirming frame
            float dash = 12 * s, gap = 8 * s, x = inset;
            while (x < w - inset) {
                float x2 = Math.min(x + dash, w - inset);
                cv.drawLine(x, inset, x2, inset, edge);
                cv.drawLine(x, h - inset, x2, h - inset, edge);
                x += dash + gap;
            }
            float y = inset;
            while (y < h - inset) {
                float y2 = Math.min(y + dash, h - inset);
                cv.drawLine(inset, y, inset, y2, edge);
                cv.drawLine(w - inset, y, w - inset, y2, edge);
                y += dash + gap;
            }
        } else {
            cv.drawRect(inset, inset, w - inset, h - inset, edge);
        }
        if (!ghostLabel.isEmpty()) {
            TextPaint t = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
            t.setColor(Color.WHITE);
            t.setTextSize(16 * s);
            t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            float tw = t.measureText(ghostLabel) + 16 * s;
            Paint pill = new Paint();
            pill.setColor(0xCC16171A);
            cv.drawRoundRect(8 * s, 8 * s, 8 * s + tw, 8 * s + 28 * s, 10 * s, 10 * s, pill);
            cv.drawText(ghostLabel, 8 * s + 8 * s, 8 * s + 21 * s, t);
        }
        makeCurrent(window != EGL14.EGL_NO_SURFACE ? window : pbuffer);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ghostTex);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0);
        b.recycle();
        ghostReady = true;
    }

    /** Drops the window surface; true when there was one (so a caller knows it changed). */
    private boolean dropWindow() {
        if (window == EGL14.EGL_NO_SURFACE) return false;
        makeCurrent(pbuffer);
        EGL14.eglDestroySurface(dpy, window);
        window = EGL14.EGL_NO_SURFACE;
        return true;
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

    /** Runs it on the GL thread and waits, up to a second; true when it is done. */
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
