package pl.qbanin.anyautodex;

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

import java.net.DatagramSocket;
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
 * area, else the whole surface; with "Full screen in the car" the stable area grows out to the
 * screen's edges and under the action strip ({@link #fullScreen(Rect)}). The display is sized to
 * the content rect, and car coordinates are moved into it before they reach {@link Touch}.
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
 * <p>Some cars with a knob reach Android Auto as a touch screen (wireless boxes that put Android
 * Auto on the car's own screen), so the pan button never shows and the knob only reaches Android
 * Auto's buttons. With the setting "Pointer buttons" those get Pointer, which swaps them for
 * arrows, Tap and Done ({@link #pointerButtons(boolean)}): a press of an arrow is a nudge, Tap
 * taps at the pointer, and the pointer stays until Done.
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
    // a gap between the stable area and the screen's edge this small is only the margin (12 px
    // on the desktop head unit), not room for Android Auto's button (a column of 100 px, a band of
    // 88 px) or the other card (far wider); in a card, a gap this small at the top is that band
    private static final int MARGIN_DP = 32, CARD_BAND_DP = 128;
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

        /** A short message for the driver (a toast). */
        void message(String text, boolean longer);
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
    /** Directions of a nudge, for {@link #pointerStep}. */
    public static final int UP = 0, DOWN = 1, LEFT = 2, RIGHT = 3;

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
    private final Touch touch;
    private final Compositor compositor;
    private final Context context;

    // worker thread state
    private Surface screen;           // the car's (or the preview's) surface, or null
    private int screenW, screenH, dpi;
    private final Rect stable = new Rect(), visible = new Rect();
    private Rect forced;              // the preview's simulated dashboard card
    private final Rect content = new Rect();
    private final Rect navBar = new Rect(); // the car's navigation bar, or empty
    private int navSkip;                    // px at its top without buttons (under Android Auto's button)
    private boolean navRight;
    private volatile Nav nav;
    private boolean darkTold;         // this drive was told that the phone's screen is dark on purpose
    private boolean panning;          // Android Auto's pan mode: knob and touchpad move the pointer
    private boolean stepping;         // pointer buttons: Android Auto's arrows move the pointer
    private volatile boolean buttonsOn; // the same, for the car screen's template (main thread)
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
    private IDisplayService pushedTo; // the service the state below belongs to
    private boolean pushedOn;
    private int pushedW, pushedH, pushedDpi;
    private boolean pushedKeep;
    private Boolean pushedKeyboard;   // keyboard on the display (true) or on the phone (false)
    private Boolean pushedPhoneOn;    // "Keep the phone's screen on"
    private Boolean pushedStretch;    // "Stretch portrait apps"
    private int displayId = -1;
    // DeX mode: the DeX session (its own display) feeds the compositor through its WFD stream
    private DexStream dexStream;
    private Surface dexSurface;
    private boolean dexActive;
    private int dexAttachedW, dexAttachedH; // size the DeX decoder was attached for; 0 = none attached
    private int dexRetries; // review M1: retries while the phone preview holds the video socket
    private boolean vdPaused; // the virtual display is paused, its surface given to the decoder
    private volatile ComponentName launched;
    private volatile Problem problem;
    private final Runnable applyContent = this::applyContent;
    // the DeX session moved (started, stopped): re-sync on the worker thread
    private Runnable dexChanged;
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
        dexChanged = () -> io.post(this::sync);
        touch = new Touch(io, this);
        Shell.addListener(this);
        DexSession.get().addListener(dexChanged);
    }

    /** A new or changed screen surface (size or dpi), from the main thread. */
    public void surface(Surface s, int w, int h, int d) {
        io.post(() -> {
            if (screen != s) {
                compositor.detach();
                drop(screen);
            }
            screen = s;
            screenW = w;
            screenH = h;
            dpi = d;
            compositor.attach(s, w, h);
            io.removeCallbacks(applyContent);
            applyContent();
            // back from the apps grid with the pointer buttons still on: the ring comes back too
            if (stepping) showPointer(true);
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
    public void surfaceGone() {
        touch.cancel();
        CountDownLatch done = new CountDownLatch(1);
        io.post(() -> {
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
            relayout(); // a hidden navigation bar goes once an app is open
        });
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
        if (navBar.contains((int) x, (int) y)) navTap(Compositor.navButton(navBar, navSkip, dpi, y));
        else if (content.contains((int) x, (int) y)) touch.click(x - content.left, y - content.top);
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
                tellPointer(context.getString(R.string.car_pointer_pan));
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

    /**
     * The pointer buttons came on (Android Auto's Pointer) or went off (Done), from the main
     * thread. On, the pointer shows where it was (in the middle the first time) and stays.
     */
    public void pointerButtons(boolean on) {
        buttonsOn = on;
        io.post(() -> {
            if (on == stepping) return;
            stepping = on;
            io.removeCallbacks(hidePointer);
            if (on) {
                lastDir = -1;
                wake();
                showPointer(true);
                tellPointer(context.getString(R.string.car_pointer_buttons));
            } else if (!panning) {
                showPointer(false);
            }
        });
    }

    /** True while the pointer buttons are on (any thread). */
    public boolean pointerButtons() {
        return buttonsOn;
    }

    /** An arrow of the pointer buttons: a knob's nudge that way ({@link #UP} and so on). */
    public void pointerStep(int dir) {
        io.post(() -> {
            if (!stepping || screen == null) return;
            wake();
            float d = 2 * NUDGE_MIN_DP * dpi / 160f;
            movePointer(dir == RIGHT ? d : dir == LEFT ? -d : 0, dir == DOWN ? d : dir == UP ? -d : 0);
        });
    }

    /** Tap of the pointer buttons: a tap where the pointer is. */
    public void pointerTap() {
        io.post(() -> {
            if (stepping) pointerClick();
        });
    }

    /**
     * A press of one of Android Auto's buttons, like a finger on the app: wakes the phone again if
     * it went to sleep (worker thread). A knob car has no other way to do it.
     */
    private void wake() {
        if (car && pushedKeep) call(s -> s.keepRunning(true));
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
        if (!stepping) showPointer(false);
    }

    /** The end of pan mode: a tap where the pointer is, unless the screen went away meanwhile. */
    private void pointerClick() {
        if (screen == null || px < 0) return;
        Log.d(TAG, "pointer click " + Math.round(px) + "," + Math.round(py));
        compositor.cursorPressed();
        tap(px, py);
    }

    private void hidePointer() {
        if (!panning && !stepping) showPointer(false);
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
        if (panning) panActive();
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
     * A knob's nudge where the navigation bar is (worker thread): on the bar the pointer sits on a
     * button, up and down go to the next one, towards the app leaves the bar (towards the screen's
     * edge does nothing); a nudge that would end on the bar lands on the button at that height.
     * False when the bar has nothing to do with this nudge.
     */
    private boolean navNudge(int dir, float step, Rect a) {
        int n = Compositor.navCount();
        boolean onBar = navBar.contains((int) px, (int) py);
        if (onBar) {
            int i = navButtonNear(py);
            if (dir == UP || dir == DOWN) {
                i = Math.max(0, Math.min(n - 1, i + (dir == DOWN ? 1 : -1)));
                py = Compositor.navCentreY(navBar, navSkip, dpi, i);
            } else if (navRight ? dir == LEFT : dir == RIGHT) {
                px = clamp(navRight ? navBar.left - step : navBar.right + step, a.left, a.right - 1);
            }
            return true;
        }
        if (dir != (navRight ? RIGHT : LEFT)) return false;
        float nx = px + (navRight ? step : -step);
        if (navRight ? nx < navBar.left : nx >= navBar.right) return false;
        px = navBar.exactCenterX();
        py = Compositor.navCentreY(navBar, navSkip, dpi, navButtonNear(py));
        return true;
    }

    /** The bar's button at this height, or the nearest one above or below the buttons. */
    private int navButtonNear(float y) {
        int i = Compositor.navButton(navBar, navSkip, dpi, y);
        if (i >= 0) return i;
        return y < Compositor.navCentreY(navBar, navSkip, dpi, 0) ? 0 : Compositor.navCount() - 1;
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
        float sx = touch.scaleX(), sy = touch.scaleY();
        Log.d(TAG, "pointer scroll " + (vertical ? "v " + v : "h " + h));
        inject(Touch.wheel((x - content.left) * sx, (y - content.top) * sy, v * sy, h * sx));
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** The first few drives with the pointer: how it works, once per drive. */
    private void tellPointer(String how) {
        if (pointerTold || Prefs.pointerTold(context) >= POINTER_TELL_TIMES) return;
        pointerTold = true;
        Prefs.addPointerTold(context);
        say(how, true);
    }

    /** A tap on the navigation bar (worker thread). All but Apps need an open app. */
    private void navTap(int button) {
        if (button < 0) return;
        boolean open = dexActive || launched != null;
        if (!open && button != Compositor.NAV_APPS) return;
        compositor.navPressed(button);
        // like a finger on the app: wakes the phone again if the user had put it to sleep
        if (car && pushedKeep) call(s -> s.keepRunning(true));
        switch (button) {
            case Compositor.NAV_BACK:
                call(s -> s.key(KeyEvent.KEYCODE_BACK));
                break;
            case Compositor.NAV_APPS:
                if (dexActive) {
                    call(s -> s.key(KeyEvent.KEYCODE_HOME)); // the DeX launcher
                } else {
                    main.post(() -> {
                        Nav n = nav;
                        if (n != null) n.apps();
                    });
                }
                break;
            case Compositor.NAV_KEYBOARD:
                if (!dexActive) toggleKeyboard(r -> say(keyboardMessage(context, r), false));
                break;
            case Compositor.NAV_CLOSE:
                if (dexActive) {
                    Prefs.setDisplayMode(context, "apps");
                    DexSession.get().stop();
                    applyContent();
                    main.post(listener::onMirrorChanged);
                } else {
                    closeApp();
                }
                break;
            case Compositor.NAV_HIDE:
                Prefs.setNavBar(context, false);
                applyContent();
                main.post(listener::onMirrorChanged);
                break;
        }
    }

    /**
     * Closes the app on the display (its tasks are removed, as a swipe in Recents does) and
     * leaves the display empty; the next drive starts at the apps grid.
     */
    public void closeApp() {
        io.post(() -> {
            ComponentName was = launched;
            String[] r = {null};
            call(s -> r[0] = s.closeApp());
            Log.i(TAG, "close " + (was == null ? "-" : was.flattenToShortString()) + ": " + r[0]);
            if (r[0] == null) return; // no service: nothing is shown anyway
            if (!"ok".equals(r[0]) && !"none".equals(r[0])) {
                say(context.getString(R.string.car_cant_close_fmt, r[0].startsWith("close: ") ? r[0].substring(7) : r[0]), false);
                return;
            }
            app = null;
            launched = null;
            Prefs.clearLast(context);
            relayout();
            main.post(listener::onMirrorChanged);
        });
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
        scroll(dx, dy, false, 0, 0);
    }

    /** A scroll whose press point is known (the preview's {@code e1}); a new drag starts there. */
    public void scroll(float dx, float dy, float ox, float oy) {
        scroll(dx, dy, true, ox, oy);
    }

    private void scroll(float dx, float dy, boolean hasOrigin, float ox, float oy) {
        io.post(() -> {
            if (panning) movePointer(dx, dy);
            else if (hasOrigin && content.contains((int) ox, (int) oy))
                touch.scroll(dx, dy, ox - content.left, oy - content.top);
            else touch.scroll(dx, dy);
        });
    }

    public void fling(float vx, float vy) {
        fling(vx, vy, false, 0, 0);
    }

    /** A fling whose press point is known (the preview's {@code e1}); a new drag starts there. */
    public void fling(float vx, float vy, float ox, float oy) {
        fling(vx, vy, true, ox, oy);
    }

    private void fling(float vx, float vy, boolean hasOrigin, float ox, float oy) {
        io.post(() -> {
            if (panning) return;
            if (hasOrigin && content.contains((int) ox, (int) oy))
                touch.fling(vx, vy, ox - content.left, oy - content.top);
            else touch.fling(vx, vy);
        });
    }

    public void scale(float fx, float fy, float factor) {
        io.post(() -> {
            float x = fx, y = fy;
            if (x < 0 || y < 0) {
                // no focal point (the car has no touch screen): the pointer's, or the app's middle
                if ((panning || stepping) && px >= 0) {
                    x = px;
                    y = py;
                } else {
                    x = content.exactCenterX();
                    y = content.exactCenterY();
                }
            }
            touch.scale(x - content.left, y - content.top, factor);
        });
    }

    /** A real touch, passed through as it is (the preview's "Direct" mode). */
    void raw(MotionEvent e) {
        MotionEvent copy = MotionEvent.obtain(e);
        copy.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        io.post(() -> {
            copy.offsetLocation(-content.left, -content.top);
            inject(copy);
        });
    }

    /**
     * The keyboard button (car action strip, preview rail). {@code done} gets the service's
     * answer on the main thread; {@link #keyboardMessage} turns it into a short message.
     */
    public void toggleKeyboard(java.util.function.Consumer<String> done) {
        io.post(() -> {
            String[] r = {"error: no display"};
            call(s -> r[0] = s.toggleKeyboard());
            main.post(() -> done.accept(r[0]));
        });
    }

    /** A short message for the keyboard button's answer, or null when the screen says enough. */
    public static String keyboardMessage(Context context, String r) {
        if (r == null) return null;
        switch (r) {
            case "shown":
            case "hidden":
                return null;
            case "no field":
                return context.getString(R.string.car_keyboard_first_field);
            case "old android":
                return context.getString(R.string.car_keyboard_needs_android11);
            default:
                return context.getString(R.string.car_keyboard_fmt, r.startsWith("error: ") ? r.substring(7) : r);
        }
    }

    /** A setting changed (keyboard, full screen, phone screen, pointer buttons, stretch): the car's Mirror applies it now. */
    public static void settingsChanged() {
        Mirror m = carShowing;
        if (m == null) return;
        if (m.buttonsOn && !Prefs.pointerButtons(m.context)) m.pointerButtons(false);
        m.io.post(m::applyContent);
        m.main.post(m.listener::onMirrorChanged); // Android Auto's buttons (Pointer)
    }

    /** The app's Back (the car's Back button, the preview's rail). */
    public void back() {
        io.post(() -> {
            // like a finger on the app: wakes the phone again if the user had put it to sleep
            if (car && pushedKeep) call(s -> s.keepRunning(true));
            call(s -> s.key(KeyEvent.KEYCODE_BACK));
        });
    }

    // ---- the phone's control surface (ControlModeActivity)

    /** The Mirror that owns the car display right now, or null (any thread). */
    public static Mirror carMirror() {
        return carShowing;
    }

    /**
     * A finger distance on the phone's touchpad, as fractions of the pad's size (main thread):
     * the pointer crosses the same fraction of the screen's content, times the sensitivity
     * setting. Continuous, no nudge steps; clamped to the pointer area like the knob's pointer.
     */
    public void touchpadMove(float fx, float fy) {
        io.post(() -> {
            if (screen == null || content.isEmpty()) return;
            float sens = Prefs.touchpadSensitivity(context);
            placePointer();
            Rect a = pointerArea();
            px = clamp(px + fx * content.width() * sens, a.left, a.right - 1);
            py = clamp(py + fy * content.height() * sens, a.top, a.bottom - 1);
            compositor.cursor(px, py, true);
        });
    }

    /** A tap of the phone's touchpad: a click where the pointer is (main thread). */
    public void touchpadClick() {
        io.post(() -> {
            if (screen == null) return;
            if (px < 0) placePointer();
            if (px < 0) return;
            compositor.cursorPressed();
            tap(px, py);
        });
    }

    /** A held touch of the phone's touchpad: the app's long-press at the pointer (main thread). */
    public void touchpadLongClick() {
        io.post(() -> {
            if (screen == null || content.isEmpty()) return;
            if (px < 0) placePointer();
            if (px < 0) return;
            touch.longClick(px - content.left, py - content.top);
        });
    }

    /** Three fingers on the phone's touchpad: the cursor goes to the middle of the screen (main thread). */
    public void touchpadCenter() {
        io.post(() -> {
            if (screen == null || content.isEmpty()) return;
            px = content.exactCenterX();
            py = content.exactCenterY();
            placePointer();
            compositor.cursor(px, py, true);
        });
    }

    /** A two-finger drag on the phone's touchpad: a scroll of the app (main thread). */
    public void touchpadScroll(float dx, float dy) {
        io.post(() -> touch.scroll(dx, dy));
    }

    /** The pointer as fractions of the content (0..1 each), or null when not placed yet. */
    public float[] pointerFrac() {
        if (px < 0 || content.width() <= 0 || content.height() <= 0) return null;
        return new float[]{(px - content.left) / content.width(), (py - content.top) / content.height()};
    }

    /** A character typed on the phone's keyboard (main thread). */
    public void typeChar(int ch) {
        io.post(() -> {
            IDisplayService s = pushedTo;
            if (s == null) return;
            try {
                s.keyChar(ch);
            } catch (RemoteException e) {
                lost(s);
            }
        });
    }

    /** A key of the phone's keyboard (space, delete, enter) (main thread). */
    public void typeKey(int keyCode) {
        io.post(() -> {
            IDisplayService s = pushedTo;
            if (s == null) return;
            try {
                s.key(keyCode);
            } catch (RemoteException e) {
                lost(s);
            }
        });
    }

    /** Closes the display and stops the worker. */
    public void release() {
        Shell.removeListener(this);
        DexSession.get().removeListener(dexChanged);
        if (carShowing == this) setCarShowing(null);
        io.post(() -> {
            touch.cancel();
            IDisplayService s = pushedTo;
            if (dexStream != null) {
                // the session still streams on the phone: the socket goes back to it
                DexSession.get().putBackVideoSocket(dexStream.stopKeepingSocket());
                dexStream = null;
            }
            if (dexSurface != null) {
                dexSurface.release();
                dexSurface = null;
            }
            dexActive = false;
            dexAttachedW = 0;
            dexAttachedH = 0;
            if (s != null) {
                try {
                    s.close();
                } catch (RemoteException ignore) {
                    // the service is gone, and the display with it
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
        DexSession.get().removeListener(dexChanged);
        thread.quitSafely();
    }

    /** True while AnyAuto is on the car screen: the one display is the car's then. */
    public static boolean carShowing() {
        return carShowing != null;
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
        IDisplayService s = pushedTo;
        if (s == null || (displayId < 0 && !dexActive)) {
            e.recycle();
            return;
        }
        try {
            // a finger on the car screen wakes the phone again if the user had put it to sleep
            if (car && e.getActionMasked() == MotionEvent.ACTION_DOWN) s.keepRunning(true);
            s.touch(e);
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
        // the preview's simulated card, laid out the way the car's card would be
        if (forced != null && full.contains(forced) && !forced.isEmpty())
            r = Prefs.fullScreen(context) ? cardScreen(forced) : forced;
        else if (!stable.isEmpty() && full.contains(stable)) r = car && Prefs.fullScreen(context) ? fullScreen(stable) : stable;
        else if (!visible.isEmpty() && full.contains(visible)) r = visible;
        else r = full;
        if (r.isEmpty()) return;
        Rect bar = new Rect();
        int skip = 0;
        boolean right = Prefs.navRight(context);
        // full-width view only; with no app open there is nothing to cover, so the bar stays
        if (car && (Prefs.navBar(context) || app == null) && r.width() >= screenW * 0.8f) {
            int bw = Compositor.navWidth(screenW, dpi);
            // the bar itself goes to the top; its buttons start below Android Auto's button
            skip = navSkip(r, right);
            if (right) {
                bar.set(r.right - bw, r.top, r.right, r.bottom);
                r = new Rect(r.left, r.top, r.right - bw, r.bottom);
            } else {
                bar.set(r.left, r.top, r.left + bw, r.bottom);
                r = new Rect(r.left + bw, r.top, r.right, r.bottom);
            }
        }
        if (!bar.equals(navBar) || skip != navSkip || right != navRight) {
            navBar.set(bar);
            navSkip = skip;
            navRight = right;
            Log.i(TAG, "navigation bar " + (bar.isEmpty() ? "hidden" : bar.toShortString()
                    + (right ? " (right" : " (left") + ", buttons from +" + skip + ")"));
        }
        compositor.nav(navBar, navSkip, navRight, launched != null);
        if (!r.equals(content)) {
            content.set(r);
            Log.i(TAG, "content " + content.toShortString() + " of " + screenW + "x" + screenH);
            compositor.content(content, dpi);
            touch.area(content.width(), content.height(), dpi, null, content.width(), content.height());
        }
        if (px >= 0) showPointer(pointerShown); // still inside the app and the bar
        sync();
    }

    /**
     * How far below the top of the view the navigation bar's buttons start, so that Android Auto's
     * own button (it floats over the full-width view) doesn't cover one. The stable area leaves room
     * for it: a column down one side with the button at its top (Android Auto 18.1: the left), or a
     * band across the top with the button at the right (18.0). The buttons start below a column on
     * the bar's side (the button is round: as tall as the column is wide), and on the right below
     * the band. Without full screen the view is the stable area, which the button stays out of.
     */
    private int navSkip(Rect r, boolean right) {
        if (stable.isEmpty()) return right ? Math.round(80 * dpi / 160f) : 0;
        int margin = Math.round(MARGIN_DP * dpi / 160f);
        int column = right ? r.right - stable.right : stable.left - r.left;
        if (column > margin) return column;
        int band = stable.top - r.top;
        return right && band > margin ? band : 0;
    }

    /**
     * The setting "Full screen in the car": the app gets the whole surface, edge to edge, the way
     * Google Maps draws its map. The stable area leaves a margin all round (12 px on the desktop
     * head unit, plus the band Android Auto keeps for Apps and Back), which showed as a black frame.
     * The buttons float over the app while shown and hide by themselves, and Android Auto rounds the
     * surface's corners. Fixed, so the app never jumps when the buttons show and hide. In a
     * dashboard or launcher card see {@link #cardScreen(Rect)}.
     */
    private Rect fullScreen(Rect s) {
        if (s.width() < screenW * 0.8f) return cardScreen(s);
        return new Rect(0, 0, screenW, screenH);
    }

    /**
     * Full screen in a card (Android Auto's split screen, the app beside a media card): the card's
     * stable area leaves out the band at the top where Android Auto's button floats, which showed
     * as a black band above the app (issue #13). The app goes up through that band and out to the
     * screen's edges, like the full-width view: a side goes out where the gap is just the margin,
     * the top where it is just the button's band. Toward the other card the card reaches as far
     * past its stable area as it does at the screen's edge (12 px on the desktop head unit, where
     * Google Maps' card ends too).
     */
    private Rect cardScreen(Rect s) {
        int margin = Math.round(MARGIN_DP * dpi / 160f);
        int left = s.left, right = screenW - s.right;
        Rect r = new Rect(s);
        if (left <= margin) {
            r.left = 0;
            if (right > margin) r.right = s.right + left;
        }
        if (right <= margin) {
            r.right = screenW;
            if (left > margin) r.left = s.left - right;
        }
        if (screenH - s.bottom <= margin) r.bottom = screenH;
        if (s.top <= Math.round(CARD_BAND_DP * dpi / 160f)) r.top = 0;
        return r;
    }

    /**
     * The flicker guard's memory (PhonePower): a phone that would not stay dark keeps its screen
     * on in later drives too, by turning on "Keep the phone's screen on" (the user can turn it off
     * again in the menu). Asked every FIGHT_CHECK_MS while the car shows AnyAuto.
     */
    private final Runnable checkFights = this::checkFights;

    private void checkFights() {
        IDisplayService s = pushedTo;
        if (s == null || !car || !pushedKeep) return;
        try {
            if (s.phoneScreenFights()) {
                if (!Prefs.keepPhoneOn(context)) {
                    Prefs.setKeepPhoneOn(context, true);
                    Log.i(TAG, "the phone does not stay dark: Keep the phone's screen on is now on");
                    applyContent(); // pushes the setting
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
        IDisplayService s = Shell.service();
        if (s == null) {
            pushedTo = null;
            displayId = -1;
            setProblem(shellProblem(context, Shell.state()));
            return;
        }
        if (s != pushedTo) {
            // a new service process: nothing of ours is on it yet
            pushedTo = s;
            pushedOn = false;
            pushedKeep = false;
            pushedKeyboard = null;
            pushedPhoneOn = null;
            pushedStretch = null;
            displayId = -1;
            launched = null;
        }
        try {
            if (content.isEmpty()) {
                setProblem(null); // no surface yet
                return;
            }
            if (car && DexSession.get().state() == DexSession.ACTIVE) { // car only: the preview keeps the virtual display
                syncDex(s);
                return;
            }
            if (car && Prefs.displayModeIsDex(context)) {
                // A restart (Auto refit or Settings) made a new video socket: drop the old
                // decoder now, so the next ACTIVE builds a DexStream on the new port instead
                // of syncDex()'s early return keeping the stale frame. null: no stopDeX() —
                // the new start owns the service.
                if (dexActive) stopDex(null);
                // DeX mode but the session isn't active yet (or failed): say why, instead of
                // showing the launcher with no explanation
                DexSession ds = DexSession.get();
                setProblem(dexProblem(context, ds.state(), ds.errorReason()));
                return;
            }
            if (dexActive) stopDex(s); // the DeX session ended: the virtual display takes back the screen
            // before the display is made: Android reads it only then. A change while the display
            // is up makes a new one, and the app moved to the phone with the old one: open it again
            Boolean stretch = Prefs.stretchPortrait(context);
            if (!stretch.equals(pushedStretch)) {
                int id = s.stretchPortrait(stretch);
                pushedStretch = stretch;
                if (displayId >= 0 && id != displayId) {
                    Log.i(TAG, "display " + displayId + " remade as " + id + " (stretch portrait apps " + stretch + ")");
                    displayId = id;
                    launched = null;
                    pushedKeyboard = null;
                }
            }
            boolean on = screen != null;
            int w = content.width(), h = content.height();
            if (displayId < 0 || on != pushedOn || w != pushedW || h != pushedH || dpi != pushedDpi || vdPaused) {
                // without a screen the display gets no surface: it pauses instead of drawing for nobody
                displayId = s.show(on ? compositor.input() : null, w, h, dpi);
                pushedOn = on;
                pushedW = w;
                pushedH = h;
                pushedDpi = dpi;
                vdPaused = false;
                if (displayId < 0) {
                    setProblem(Shell.rootOnOldAndroid()
                            ? new Problem(context.getString(R.string.car_shizuku_root),
                                    context.getString(R.string.car_shizuku_root_body))
                            : new Problem(context.getString(R.string.car_cant_make_display), s.lastError()));
                    return;
                }
                pushedKeyboard = null; // a new display, or a new size: say it again
                Log.i(TAG, s.info());
                // for the phone's Home screen: does this phone's screen go dark in the car?
                Prefs.setPhoneGroup(context, s.phoneGroup());
            }
            // the car: where the setting says; the preview: on the phone, since a finger on the
            // phone takes the focus and would close a keyboard on the display (DisplayService)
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
                String r = s.launch(app);
                if (!"ok".equals(r)) {
                    setProblem(new Problem(context.getString(R.string.car_cant_open_fmt, label(app)), r + context.getString(R.string.car_try_again_apps)));
                    return;
                }
                launched = app;
                Log.i(TAG, "opened " + app.flattenToShortString() + " on display " + displayId);
                compositor.nav(navBar, navSkip, navRight, true);
            }
            if (launched == null && !dexActive) compositor.nav(navBar, navSkip, navRight, false);
            setProblem(null);
        } catch (DeadObjectException e) {
            lost(s);
        } catch (RemoteException e) {
            setProblem(new Problem(context.getString(R.string.car_cant_reach_service), String.valueOf(e)));
        }
    }

    /**
     * DeX mode: the car shows the DeX desktop, which lives on the display the activator made
     * (issue A). That display is not ours, so its video arrives the WFD way: the phone's own
     * Wi-Fi Display client encodes it and streams it over RTP to the loopback port we advertise;
     * {@link DexStream} decodes it into the compositor, the way the virtual display does in
     * normal mode. Touch and keys reach the DeX display (DisplayService routes them there).
     */
    private void syncDex(IDisplayService s) {
        int dw = Prefs.dexW(context), dh = Prefs.dexH(context); // the display the stream was made for; decoder only, not the touch target
        // the car shows DeX from here on: the phone preview gives its decoder the video socket
        // back (its onCarShowingChanged stops the preview stream), the retry below picks it up
        setCarShowing(this);
        if (dexActive) {
            if (dexAttachedW == dw && dexAttachedH == dh) {
                compositor.nav(navBar, navSkip, navRight, true);
                int[] touchSize = dexTouchSize(s, dw, dh);
                touch.areaFit(touchSize[0], touchSize[1], dw, dh, Prefs.dexDpi(context), content.width(), content.height());
                setProblem(null);
                return;
            }
            // the session refit to a new size: the decoder still holds the old socket and
            // display, and the new socket is only taken below. Release the decoder only —
            // stopDex(s) would stopDeX() the new display, which is already running
            stopDex(null);
        }
        DatagramSocket sock = DexSession.get().takeVideoSocket();
        if (sock == null) {
            // the session is active, but there is no stream to decode (taken already, or it died)
            setProblem(new Problem(context.getString(R.string.car_dex_video_unavailable), context.getString(R.string.car_dex_video_unavailable_body)));
            // the phone preview may hold the socket briefly: retry a couple of times before
            // keeping the problem card for the whole drive (review M1)
            if (dexRetries < 2) {
                dexRetries++;
                io.postDelayed(this::sync, 500);
            }
            return;
        }
        try {
            if (displayId >= 0) {
                // the compositor input is the decoder's now: the virtual display pauses
                s.show(null, 0, 0, 0);
                vdPaused = true;
            }
            dexSurface = compositor.attachInput(dw, dh);
            dexStream = new DexStream(sock, dexSurface, dw, dh, (ok, detail) -> io.post(() -> setProblem(
                    ok ? null : new Problem(context.getString(R.string.car_dex_video_stream_failed), detail))));
            dexStream.start();
            dexActive = true;
            dexAttachedW = dw;
            dexAttachedH = dh;
            dexRetries = 0;
            Log.i(TAG, "dex mode: video stream on port " + sock.getLocalPort());
        } catch (Exception e) {
            Log.e(TAG, "dex mode: " + e, e);
            sock.close();
            stopDex(null);
            setProblem(new Problem(context.getString(R.string.car_cant_start_dex_video), String.valueOf(e)));
            return;
        }
        compositor.nav(navBar, navSkip, navRight, true);
        int[] touchSize = dexTouchSize(s, dw, dh);
        touch.areaFit(touchSize[0], touchSize[1], dw, dh, Prefs.dexDpi(context), content.width(), content.height());
        setProblem(null);
    }

    /**
     * The size touch is scaled to in DeX mode: the display the input actually lands on
     * ({@link DisplayService#inputSize()} — the DeX "Desktop" display), not the WFD size the
     * video stream was made for. The compositor stretches that stream to fill {@code content},
     * and {@link Touch#areaFit} undoes the fit of the input display inside the stream, so
     * touch lands where the car shows it. Falls back to the WFD size when the service has
     * no input display yet ({@code -1}) or cannot be asked.
     */
    private static int[] dexTouchSize(IDisplayService s, int fallbackW, int fallbackH) {
        try {
            int[] sz = s.inputSize();
            if (sz != null && sz.length >= 2 && sz[0] > 0 && sz[1] > 0) return sz;
        } catch (RemoteException ignored) {
            // fall through to the WFD size
        }
        return new int[]{fallbackW, fallbackH};
    }

    /** Ends the DeX session; the virtual display wakes in {@link #sync()} through vdPaused. */
    private void stopDex(IDisplayService s) {
        if (dexStream != null) {
            dexStream.release();
            dexStream = null;
        }
        if (dexSurface != null) {
            dexSurface.release();
            dexSurface = null;
        }
        if (dexActive && s != null) {
            try {
                s.stopDeX();
            } catch (RemoteException ignored) {
            }
        }
        dexActive = false;
        dexAttachedW = 0;
        dexAttachedH = 0;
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
        say(context.getString(R.string.car_phone_screen_off), true);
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
        if (dexStream != null) {
            dexStream.release();
            dexStream = null;
        }
        if (dexSurface != null) {
            dexSurface.release();
            dexSurface = null;
        }
        dexActive = false;
        dexAttachedW = 0;
        dexAttachedH = 0;
        vdPaused = false;
        Shell.lost(s);
        setProblem(shellProblem(context, Shell.state()));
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
            compositor.overlay(Compositor.CONNECTING, context.getString(R.string.car_connecting), null);
        } else if (app == null && DexSession.get().state() != DexSession.ACTIVE) {
            // while the DeX session is active the display hosts the desktop itself (the
            // launcher, on the AOSP fallback), not one chosen app
            compositor.overlay(Compositor.IDLE, context.getString(R.string.car_no_app_open), car ? context.getString(R.string.car_choose_apps_hint) : null);
        } else {
            compositor.overlay(Compositor.NONE, null, null);
        }
    }

    /** The car's and the phone's wording for a Shizuku state (no problem while connecting). */
    static Problem shellProblem(Context context, Shell.State st) {
        switch (st) {
            case NO_SHIZUKU:
                return new Problem(context.getString(R.string.car_shell_not_installed), context.getString(R.string.car_shell_not_installed_body));
            case NOT_RUNNING: {
                String name = Shell.managerLabel();
                return new Problem(context.getString(R.string.car_shell_not_running_fmt, name), context.getString(R.string.car_shell_not_running_body_fmt, name));
            }
            case OLD_SHIZUKU:
                return new Problem(context.getString(R.string.car_shell_too_old), context.getString(R.string.car_shell_too_old_body));
            case NO_PERMISSION:
                return new Problem(context.getString(R.string.car_shell_not_allowed_fmt, Shell.managerLabel()), context.getString(R.string.car_shell_not_allowed_body));
            default:
                return null;
        }
    }
    /** DeX mode but the session isn't active: the state's label as title, one sentence with the fix. */
    private static Problem dexProblem(Context context, int state, int reason) {
        String title = DexSession.label(context, state, reason);
        String text;
        if (state == DexSession.ERROR) {
            switch (reason) {
                case DexSession.ERR_DEX_UNSUPPORTED:
                    text = context.getString(R.string.dex_enable_hint);
                    break;
                case DexSession.ERR_NO_SHIZUKU:
                    text = context.getString(R.string.car_dex_start_shizuku);
                    break;
                case DexSession.ERR_SHIZUKU_NOT_ALLOWED:
                    text = context.getString(R.string.car_dex_open_allow);
                    break;
                default:
                    text = context.getString(R.string.car_dex_retry_phone);
            }
        } else if (state == DexSession.STARTING) {
            text = context.getString(R.string.car_dex_up_to_minute);
        } else {
            text = context.getString(R.string.car_dex_start_from_phone);
        }
        return new Problem(title, text);
    }
}
