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
    static final String TAG = "AnyAuto";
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

        /** A short message for the driver (a toast). */
        void message(String text, boolean longer);
    }


    /** Directions of a nudge, for {@link #pointerStep}. */
    public static final int UP = 0, DOWN = 1, LEFT = 2, RIGHT = 3;

    /** What keeps the app off the screen: a short title and one sentence with the fix. */

     final HandlerThread thread = new HandlerThread("anyauto-io");
     final Handler io;
     final Handler main = new Handler(Looper.getMainLooper());
     final Listener listener;
    // the car: its surfaces are ours to release (a SurfaceView's are not), and the phone is kept
    // awake with its screen dark while AnyAuto is in use on the car screen (PhonePower)
     final boolean car;
     final Touch touch;
     final Compositor compositor;
     final Context context;

    // worker thread state
     Surface screen;           // the car's (or the preview's) surface, or null
     int screenW, screenH, dpi;
    private boolean owner; // this Mirror drew into the screen last (surface handoffs race)
    private android.os.IBinder screenId; // what tells the car's surfaces apart (surfaceId), or null
    private final java.util.HashSet<android.os.IBinder> olderIds = new java.util.HashSet<>(); // surfaces already let go
    // a surface that can't be drawn into yet is tried again
    private static final long ATTACH_AGAIN_MS = 500;
    private static final int ATTACH_TRIES = 20;
    private final Runnable attach = this::attach;
    private int attachTries;
    private static final long OLD_GONE_MS = 2000;
    private long replacedAt = -OLD_GONE_MS; // when the current surface took the place of another
    private final Rect stable = new Rect(), visible = new Rect();
    private Rect forced;              // the preview's simulated dashboard card
    final Rect content = new Rect();
    int virtualW, virtualH, virtualDpi; // virtual display size/dpi (supersampled when > content)
    float contentScale = 1f; // physical content -> virtual display (Touch maps via sx/sy)
     final Rect navBar = new Rect(); // the car's navigation bar, or empty
     final Rect taskBar = new Rect(); // DeX taskbar at the content's bottom, or empty
     int navSkip;                    // px at its top without buttons (under Android Auto's button)
     boolean navRight;
     volatile Nav nav;
     boolean darkTold;         // this drive was told that the phone's screen is dark on purpose
     boolean panning;          // Android Auto's pan mode: knob and touchpad move the pointer
     boolean stepping;         // pointer buttons: Android Auto's arrows move the pointer
     volatile boolean buttonsOn; // the same, for the car screen's template (main thread)
     boolean panTouched;       // a touch-screen tap came during this pan mode: no click at its end
     boolean panIdle;          // no knob for PAN_IDLE_MS: Android Auto went idle, no click at the end
     boolean knobFound;        // pan mode showed this drive that the car has a knob or touchpad
     boolean pointerTold;      // this drive explained the pointer
     float px = -1, py = -1;   // the pointer in screen-surface pixels (-1: not placed yet)
     boolean pointerShown;
     int lastDir = -1, streak;
     long lastNudge;
     float pushX, pushY;       // a touchpad finger's distance past the edge
     boolean hold;             // the car shows AnyAuto's apps grid
     ComponentName app;        // what should be on the display
     IDisplayService pushedTo; // the service the state below belongs to
     boolean pushedOn;
     int pushedW, pushedH, pushedDpi;
     boolean pushedKeep;
     Boolean pushedKeyboard;   // keyboard on the display (true) or on the phone (false)
     Boolean pushedPhoneOn;    // "Keep the phone's screen on"
     Boolean pushedStretch;    // "Stretch portrait apps"
     int displayId = -1;
    // DeX mode: the DeX session (its own display) feeds the compositor through its WFD stream
     DexStream dexStream;
     Surface dexSurface;
    boolean dexActive;
    // snap (PRIV-294): hysteresis tracker + last bounds query, on the io thread
    private final DexSnap.ArmTracker snapTracker = new DexSnap.ArmTracker();
    private long snapLastQuery;
    private DexSnap.Side snapArmed = DexSnap.Side.NONE;
    private int[] snapBounds; // left, top, right, bottom, W, H
    boolean dexNavManual; // the user showed/hid the bar during this DeX session: the auto-hide stops winning
     int dexAttachedW, dexAttachedH; // size the DeX decoder was attached for; 0 = none attached
     int dexRetries; // review M1: retries while the phone preview holds the video socket
     boolean vdPaused; // the virtual display is paused, its surface given to the decoder
     volatile ComponentName launched;
     volatile MirrorProblem problem;
    final MirrorPointer pointer;
    final MirrorSync syncMirror;
    private final Runnable applyContent = this::applyContent;
    // the DeX session moved (started, stopped): re-sync on the worker thread
    private Runnable dexChanged;
    // a car Mirror has the display right now; the phone preview stays out of its way
    static volatile Mirror carShowing;
    // the newest Mirror (the preview's when no car shows AnyAuto), for Headless's test gestures
    private static volatile Mirror newest;
    private static final CopyOnWriteArrayList<Runnable> carListeners = new CopyOnWriteArrayList<>();

    public Mirror(Context context, Listener listener, boolean car) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        this.car = car;
        compositor = new Compositor(this.context);
        thread.start();
        io = new Handler(thread.getLooper());
        pointer = new MirrorPointer(this);
        syncMirror = new MirrorSync(this);
        dexChanged = () -> io.post(syncMirror::sync);
        touch = new Touch(io, this);
        touch.setDragListener(new Touch.DragListener() {
            @Override public void onDragMove(float x, float y) { Mirror.this.onSnapDragMove(); }
            @Override public void onDragEnd(boolean pastSlop) { Mirror.this.onSnapDragEnd(pastSlop); }
        });
        Shell.addListener(this);
        DexSession.get().addListener(dexChanged);
        newest = this;
    }

    /** A new or changed screen surface (size or dpi), from the main thread. */
    public void surface(Surface s, int w, int h, int d) {
        io.post(() -> {
            android.os.IBinder id = car ? surfaceId(s) : null;
            if (id != null && olderIds.contains(id)) return; // a surface already let go
            if (screen != s) letGo();
            if (id != screenId) {
                if (screenId != null) olderIds.add(screenId);
                if (id != null) olderIds.remove(id); // the car may give an earlier one again
            }
            if (screen != null && (id == null || id != screenId)) replacedAt = SystemClock.uptimeMillis();
            screen = s;
            screenId = id;
            screenW = w;
            screenH = h;
            dpi = d;
            attachTries = 0;
            attach();
            io.removeCallbacks(applyContent);
            applyContent();
            if (stepping) pointer.showPointer(true);
        });
    }

    /** Draws into the screen surface; tried again for a while when that isn't possible yet. */
    private void attach() {
        io.removeCallbacks(attach);
        if (screen == null || compositor.attach(screen, screenW, screenH)) {
            if (screen != null) owner = true;
            return;
        }
        if (++attachTries < ATTACH_TRIES) io.postDelayed(attach, ATTACH_AGAIN_MS);
        else Log.w(TAG, "the screen surface can't be drawn into: given up");
    }

    /**
     * The buffer queue behind a surface: the same object for every copy of one surface that the
     * car sends (Surface itself has no public identity). Null when it can't be read; the layout is
     * Surface.writeToParcel's: name, single-buffered flag, a marker, the queue's binder.
     */
    static android.os.IBinder surfaceId(Surface s) {
        if (s == null || !s.isValid()) return null;
        android.os.Parcel p = android.os.Parcel.obtain();
        try {
            s.writeToParcel(p, 0);
            p.setDataPosition(0);
            p.readString();
            p.readInt();
            p.readInt();
            return p.readStrongBinder();
        } catch (RuntimeException e) {
            return null;
        } finally {
            p.recycle();
        }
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
        surfaceGone(null);
    }

    /** As {@link #surfaceGone()}, for the surface that is going away (null: any). */
    public void surfaceGone(Surface gone) {
        touch.cancel();
        CountDownLatch done = new CountDownLatch(1);
        io.post(() -> {
            if (replaced(gone)) {
                done.countDown(); // an older surface is gone: the new one stays
                return;
            }
            letGo();
            screen = null;
            screenId = null;
            // the template is gone, and pan mode with it: no tap at the pointer
            panning = false;
            io.removeCallbacks(pointer.pointerClickTask);
            io.removeCallbacks(pointer.panIdleTask);
            pointer.showPointer(false);
            syncMirror.sync();
            done.countDown();
        });
        try {
            done.await(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * True when the surface reported gone is not the one in use but one from before it. A surface
     * that can't be told (none given, or an unknown id) counts as the one in use, unless that one
     * has only just taken the place of another. Wrongly ignoring the car here would leave the
     * display running, and the phone dark, for nobody.
     */
    private boolean replaced(Surface gone) {
        if (!car || screen == null) return false;
        android.os.IBinder id = surfaceId(gone);
        if (id != null && id == screenId) return false;
        boolean justReplaced = SystemClock.uptimeMillis() - replacedAt < OLD_GONE_MS;
        replacedAt = -OLD_GONE_MS;
        return id != null && olderIds.contains(id) || justReplaced;
    }

    /** Lets go of the screen surface (if this Mirror drew into it) and releases it. */
    private void letGo() {
        io.removeCallbacks(attach);
        boolean detached = compositor.detach();
        // a stuck drawing thread is handled the same way: remember the surface we
        // dropped so a returning one is not taken for a new surface
        owner = false;
        if (screenId != null) olderIds.add(screenId);
        if (detached) drop(screen);
    }

    /** The car shows AnyAuto's apps grid: AnyAuto is still in use, keep the phone dark. */
    public void hold(boolean on) {
        io.post(() -> {
            hold = on;
            syncMirror.sync();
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
        io.post(() -> {
            // In DeX the bar is auto-hidden while the pref still says shown: flip the
            // effective state (not the raw pref), so one tap shows it, not two.
            boolean effective = dexActive && !dexNavManual ? false : Prefs.navBar(context);
            Prefs.setNavBar(context, !effective);
            if (dexActive) dexNavManual = true; // a manual show/hide in DeX beats the auto-hide
            applyContent();
        });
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
    void tap(float x, float y) {
        if (taskBar.contains((int) x, (int) y)) syncMirror.taskTap(x, taskBar);
        else if (navBar.contains((int) x, (int) y)) syncMirror.navTap(Compositor.navButton(navBar, navSkip, dpi, y));
        else if (content.contains((int) x, (int) y) && compositor.overlayIsIdle()
                && dexActive && Prefs.last(context) != null) syncMirror.resumeLast(); // IDLE: Resume only, never Close
        else if (content.contains((int) x, (int) y)) touch.click(x - content.left, y - content.top);
    }

    /**
     * A long-press at a point of the screen surface (screen-surface coordinates, like
     * {@link #click}): the app's long-press ({@link Touch#longClick}), so an icon's context
     * menu opens and a window's title bar can then be dragged from there. Only the app's
     * content: the navigation bar's buttons are actions, not DeX icons. Android Auto's
     * {@code SurfaceCallback} has no duration (a car finger's hold reaches us only as a
     * click), so on the car this is reached through the pointer, not the finger.
     */
    public void longClick(float x, float y) {
        io.post(() -> {
            if (content.contains((int) x, (int) y)) touch.longClick(x - content.left, y - content.top);
        });
    }

    /**
     * Android Auto's pan mode came on or went off (main thread). Only cars without a touch screen
     * show the pan button, so this is the knob's or touchpad's way in: on, the pointer shows; off,
     * which is how a press of the knob arrives, it taps where the pointer is.
     */
    public void panMode(boolean on) {
        pointer.panMode(on);
    }

    /**
     * The pointer buttons came on (Android Auto's Pointer) or went off (Done), from the main
     * thread. On, the pointer shows where it was (in the middle the first time) and stays.
     */
    public void pointerButtons(boolean on) {
        pointer.pointerButtons(on);
    }

    /** True while the pointer buttons are on (any thread). */
    public boolean pointerButtons() {
        return pointer.buttonsOn();
    }

    /** An arrow of the pointer buttons: a knob's nudge that way ({@link #UP} and so on). */
    public void pointerStep(int dir) {
        pointer.pointerStep(dir);
    }

    /** Tap of the pointer buttons: a tap where the pointer is. */
    public void pointerTap() {
        pointer.pointerTap();
    }

    /**
     * A press of one of Android Auto's buttons, like a finger on the app: wakes the phone again if
     * it went to sleep (worker thread). A knob car has no other way to do it.
     */


    /** The knob was used in pan mode: the pointer is live (again) for PAN_IDLE_MS. */

    /** Android Auto went idle: its pan mode is dead until the pan button is pressed again. */

    /** The end of pan mode: a tap where the pointer is, unless the screen went away meanwhile. */


    /** Shows or hides the pointer, placing it first: in the middle the first time, else where it was. */

    /** The pointer goes over the app and the navigation bar, a little inside the screen's edges. */


    /**
     * Pan mode's scroll (worker thread). The distances point the way the knob was pushed (the
     * opposite of a finger drag's). A knob's nudge moves the pointer by a step; quick nudges the
     * same way take bigger steps. A touchpad's finger distances move it as they are. Pushing on
     * against an edge scrolls the app instead.
     */

    /**
     * A knob's nudge where the navigation bar is (worker thread): on the bar the pointer sits on a
     * button, up and down go to the next one, towards the app leaves the bar (towards the screen's
     * edge does nothing); a nudge that would end on the bar lands on the button at that height.
     * False when the bar has nothing to do with this nudge.
     */

    /** The bar's button at this height, or the nearest one above or below the buttons. */

    /**
     * Scrolls the app by about half a screen with the mouse wheel: up or down at the pointer's x and
     * the app's middle height (so a bar at the very top or bottom doesn't catch it), left or right
     * at the pointer's y and the middle width.
     */


    /** The first few drives with the pointer: how it works, once per drive. */

    /** A tap on the navigation bar (worker thread). All but Apps need an open app. */

    /**
     * Closes the app on the display (its tasks are removed, as a swipe in Recents does) and
     * leaves the display empty; the next drive starts at the apps grid.
     */

    void say(String text, boolean longer) {
        if (text == null) return;
        main.post(() -> {
            Nav n = nav;
            if (n != null) n.message(text, longer);
        });
    }

    /** Snap (PRIV-294): re-query the top DeX window at most every 120 ms during a drag. */
    private void onSnapDragMove() {
        if (!dexActive) return;
        long now = SystemClock.uptimeMillis();
        if (now - snapLastQuery < 120) return;
        snapLastQuery = now;
        if (!Prefs.dexSnapEnabled(context)) {
            // §5 clamp is snap-independent: keep 48 dp of the window on the display.
            String c = callString(s -> s.clampDexWindow(Prefs.dexDpi(context)));
            if ("clamped".equals(c)) Log.i("AnyAuto", "dex: clamped window to display");
            return;
        }
        // clamp before reading bounds, so the snap decision uses the clamped window
        callString(s -> s.clampDexWindow(Prefs.dexDpi(context)));
        String text = callString(s -> s.dexWindowBounds());
        snapBounds = parseSnapBounds(text);
        if (snapBounds == null) return;
        snapArmed = snapTracker.update(snapBounds[0], snapBounds[2], snapBounds[4], Prefs.dexDpi(context));
        showSnapGhost();
    }

    private void onSnapDragEnd(boolean pastSlop) {
        if (!dexActive || !Prefs.dexSnapEnabled(context)) {
            compositor.snapGhost(new Rect(), "");
            snapTracker.reset();
            snapArmed = DexSnap.Side.NONE;
            return;
        }
        String text = callString(s -> s.dexWindowBounds());
        snapBounds = parseSnapBounds(text);
        if (snapBounds == null) {
            snapTracker.reset();
            snapArmed = DexSnap.Side.NONE;
            compositor.snapGhost(new Rect(), "");
            return;
        }
        DexSnap.Side side = snapTracker.update(snapBounds[0], snapBounds[2], snapBounds[4], Prefs.dexDpi(context));
        snapArmed = side;
        if (!DexSnap.shouldSnap(true, DexSnap.isFullscreen(snapBounds[0], snapBounds[1], snapBounds[2],
                snapBounds[3], snapBounds[4], snapBounds[5]), pastSlop, side)) {
            snapTracker.reset();
            snapArmed = DexSnap.Side.NONE;
            compositor.snapGhost(new Rect(), "");
            return;
        }
        String ratio = Prefs.dexSnapRatio(context);
        String result = callString(s -> s.snapDexWindow(ratio, side == DexSnap.Side.RIGHT ? 1 : 0));
        if (result != null && !result.startsWith("error")) {
            Prefs.setDexSnapResizeProven(context, "ok".equals(result));
            Log.i("AnyAuto", "dex: snap " + ratio + " " + side + " -> " + result);
        }
        // committed ghost: animate from the window's rect to the slot, dashed, 150 ms ease-out
        int[] slot = DexSnap.slotFor(snapBounds[4], snapBounds[5], DexSnap.Ratio.fromKey(ratio), side, snapBounds[1],
                snapBounds[3], "move-only".equals(result), snapBounds[0], snapBounds[2] - snapBounds[0]);
        if (!content.isEmpty() && snapBounds[4] > 0 && snapBounds[5] > 0) {
            compositor.snapGhostAnim(
                    displayToContent(snapBounds[0], snapBounds[1], snapBounds[2], snapBounds[3]),
                    displayToContent(slot[0], slot[1], slot[2], slot[3]),
                    ratio + " " + DexSnap.Ratio.fromKey(ratio).slotLabel(side));
        } else {
            showSnapGhost();
        }
        io.postDelayed(() -> {
            snapTracker.reset();
            snapArmed = DexSnap.Side.NONE;
            compositor.snapGhost(new Rect(), "");
        }, DexSnap.CONFIRM_TIMEOUT_MS);
    }

    /** Display px -> content px (the stream fills the content rect). */
    private Rect displayToContent(int l, int t, int r, int b) {
        return new Rect(
                content.left + Math.round(l * content.width() / (float) snapBounds[4]),
                content.top + Math.round(t * content.height() / (float) snapBounds[5]),
                content.left + Math.round(r * content.width() / (float) snapBounds[4]),
                content.top + Math.round(b * content.height() / (float) snapBounds[5]));
    }

    private void showSnapGhost() {
        if (snapBounds == null || snapArmed == DexSnap.Side.NONE) {
            compositor.snapGhost(new Rect(), "");
            return;
        }
        DexSnap.Ratio ratio = DexSnap.Ratio.fromKey(Prefs.dexSnapRatio(context));
        int[] slot = DexSnap.slotBounds(snapBounds[4], ratio, snapArmed, snapBounds[1], snapBounds[3],
                false, snapBounds[0], snapBounds[2] - snapBounds[0]);
        if (content.isEmpty() || snapBounds[4] <= 0 || snapBounds[5] <= 0) {
            compositor.snapGhost(new Rect(), "");
            return;
        }
        compositor.snapGhost(displayToContent(slot[0], slot[1], slot[2], slot[3]),
                ratio.key + " " + ratio.slotLabel(snapArmed));
    }

    private static int[] parseSnapBounds(String text) {
        if (text == null || text.isEmpty()) return null;
        String[] p = text.split(",");
        if (p.length != 6) return null;
        try {
            int[] out = new int[6];
            for (int i = 0; i < 6; i++) out[i] = Integer.parseInt(p[i]);
            return out;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** A drag's distances; in pan mode, the knob's or touchpad's (they move the pointer). */
    public void scroll(float dx, float dy) {
        scroll(dx, dy, false, 0, 0);
    }

    /** A scroll whose press point is known (the preview's {@code e1}); a new drag starts there. */
    public void scroll(float dx, float dy, float ox, float oy) {
        scroll(dx, dy, true, ox, oy);
    }

     void scroll(float dx, float dy, boolean hasOrigin, float ox, float oy) {
        io.post(() -> {
            if (panning) pointer.movePointer(dx, dy);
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

     void fling(float vx, float vy, boolean hasOrigin, float ox, float oy) {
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
            if (contentScale != 1f) {
                android.graphics.Matrix m = new android.graphics.Matrix();
                m.setScale(contentScale, contentScale);
                m.postTranslate(-content.left * contentScale, -content.top * contentScale);
                copy.transform(m);
            } else {
                copy.offsetLocation(-content.left, -content.top);
            }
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

    /** The Mirror a headless gesture goes to: the car, or the preview if none is showing. */
    static Mirror forTests() {
        return carShowing != null ? carShowing : newest;
    }

    /**
     * A finger distance on the phone's touchpad, as fractions of the pad's size (main thread):
     * the pointer crosses the same fraction of the screen's content, times the sensitivity
     * setting. Continuous, no nudge steps; clamped to the pointer area like the knob's pointer.
     */
    public void touchpadMove(float fx, float fy) {
        pointer.touchpadMove(fx, fy);
    }

    /** A tap of the phone's touchpad: a click where the pointer is (main thread). */
    public void touchpadClick() {
        pointer.touchpadClick();
    }

    /** A held touch of the phone's touchpad: the app's long-press at the pointer (main thread). */
    public void touchpadLongClick() {
        pointer.touchpadLongClick();
    }

    /** Three fingers on the phone's touchpad: the cursor goes to the middle of the screen (main thread). */
    public void touchpadCenter() {
        pointer.touchpadCenter();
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
                syncMirror.lost(s);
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
                syncMirror.lost(s);
            }
        });
    }

    /** Closes the display and stops the worker. */
    public void release() {
        Shell.removeListener(this);
        DexSession.get().removeListener(dexChanged);
        if (carShowing == this) setCarShowing(null);
        if (newest == this) newest = null;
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
        if (newest == this) newest = null;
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

    static void setCarShowing(Mirror m) {
        if (carShowing == m) return;
        carShowing = m;
        new Handler(Looper.getMainLooper()).post(() -> {
            for (Runnable r : carListeners) r.run();
        });
    }

    /** What keeps the app off the screen; null when it is shown. */
    public MirrorProblem problem() {
        return problem;
    }

    /** The app on the display now, or null. */
    public ComponentName currentApp() {
        return launched;
    }

    @Override
    public void onShellChanged() {
        io.post(syncMirror::sync);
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
            syncMirror.lost(s);
        } finally {
            e.recycle();
        }
    }

    // ------------------------------------------------------------------ worker thread

    /** The navigation bar may come or go: lay out again, or just sync before the first surface. */
     void relayout() {
        if (screenW > 0 && screenH > 0) applyContent();
        else syncMirror.sync();
    }

     void contentChanged() {
        io.removeCallbacks(applyContent);
        io.postDelayed(applyContent, CONTENT_SETTLE_MS);
    }
    /** The app's display label (not its package), falling back to the package. */
    private String appLabel(ComponentName cn) {
        try {
            CharSequence l = context.getPackageManager().getApplicationLabel(
                    context.getPackageManager().getApplicationInfo(cn.getPackageName(), 0));
            if (l != null && !l.toString().isEmpty()) return l.toString();
        } catch (PackageManager.NameNotFoundException ignored) {}
        return cn.getPackageName();
    }

    /** Stable area, else visible area, else the whole surface (an area must fit the surface). */
     void applyContent() {
        Rect full = new Rect(0, 0, screenW, screenH);
        Rect r;
        // the preview's simulated card, laid out the way the car's card would be
        if (forced != null && full.contains(forced) && !forced.isEmpty())
            r = Prefs.fullScreen(context) ? MirrorGeometry.cardScreen(forced, screenW, screenH, dpi) : forced;
        else if (!stable.isEmpty() && full.contains(stable)) r = car && Prefs.fullScreen(context) ? MirrorGeometry.fullScreen(stable, screenW, screenH, dpi) : stable;
        else if (!visible.isEmpty() && full.contains(visible)) r = visible;
        else r = full;
        if (r.isEmpty()) return;
        Rect bar = new Rect();
        int skip = 0;
        boolean right = Prefs.navRight(context);
        // full-width view only; with no app open there is nothing to cover, so the bar stays
        // (outside DeX: in DeX only the pref counts, so Hide can hide it with app == null).
        // In DeX the bar auto-hides once on entry (full width for the stream); a manual
        // toggle/Hide during the session wins until the session ends. The auto-hide never
        // writes the navBar pref, so leaving DeX restores the user's pref as it was.
        if (car && (Prefs.navBar(context) || (app == null && !dexActive)) && !(dexActive && !dexNavManual) && r.width() >= screenW * 0.8f) {
            int bw = Compositor.navWidth(screenW, dpi);
            // the bar itself goes to the top; its buttons start below Android Auto's button
            skip = MirrorGeometry.navSkip(r, right, stable, dpi);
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
        compositor.navMode(dexActive, Prefs.sunContrast(context));
        ComponentName last = dexActive && launched != null ? Prefs.last(context) : null;
        Rect tb = new Rect();
        if (last != null && !content.isEmpty()) {
            int th = NavGeometry.dp(dpi, 48);
            tb.set(content.left, Math.max(content.top, content.bottom - th), content.right, content.bottom);
        }
        taskBar.set(tb);
        compositor.taskbar(tb, last == null ? "" : appLabel(last), dexActive && launched != null);
        // The virtual display (the "Display resolution" setting): the content rect is
        // physical car pixels, the display may be supersampled. Touch's input->display
        // map (srcW/srcH = the physical content) scales taps, scrolls, flings and pinch
        // by contentScale; only raw MotionEvents and the Compositor's texture need it here.
        int[] virtual = TouchMath.virtualSize(r.width(), r.height(), dpi, Prefs.virtualHeight(context));
        if (!r.equals(content) || virtual[0] != virtualW || virtual[1] != virtualH || virtual[2] != virtualDpi) {
            content.set(r);
            contentScale = TouchMath.virtualScale(r.height(), Prefs.virtualHeight(context));
            virtualW = virtual[0];
            virtualH = virtual[1];
            virtualDpi = virtual[2];
            Log.i(TAG, "content " + content.toShortString() + " of " + screenW + "x" + screenH
                    + (contentScale != 1f ? " (virtual " + virtualW + "x" + virtualH + "@" + virtualDpi + ")" : ""));
            compositor.content(content, virtualW, virtualH, dpi);
            touch.area(virtualW, virtualH, virtualDpi, null, content.width(), content.height());
        }
        pointer.restorePointer(); // still inside the app and the bar
        syncMirror.sync();
    }




    /**
     * The flicker guard's memory (PhonePower): a phone that would not stay dark keeps its screen
     * on in later drives too, by turning on "Keep the phone's screen on" (the user can turn it off
     * again in the menu). Asked every FIGHT_CHECK_MS while the car shows AnyAuto.
     */



    /**
     * DeX mode: the car shows the DeX desktop, which lives on the display the activator made
     * (issue A). That display is not ours, so its video arrives the WFD way: the phone's own
     * Wi-Fi Display client encodes it and streams it over RTP to the loopback port we advertise;
     * {@link DexStream} decodes it into the compositor, the way the virtual display does in
     * normal mode. Touch and keys reach the DeX display (DisplayService routes them there).
     */

    /**
     * The size touch is scaled to in DeX mode: the display the input actually lands on
     * ({@link DisplayService#inputSize()} — the DeX "Desktop" display), not the WFD size the
     * video stream was made for. The compositor stretches that stream to fill {@code content},
     * and {@link Touch#areaFit} undoes the fit of the input display inside the stream, so
     * touch lands where the car shows it. Falls back to the WFD size when the service has
     * no input display yet ({@code -1}) or cannot be asked.
     */

    /** Ends the DeX session; the virtual display wakes in {@link #sync()} through vdPaused. */

    /**
     * The first few drives: the car says that the phone's dark screen is on purpose, once per
     * drive, when this phone's screen does go dark (it shares the car display's group, and no
     * setting keeps it on). New users otherwise take the black phone for a crash.
     */


    interface Call {
        void call(IDisplayService s) throws RemoteException;
    }

    void call(Call c) {
        IDisplayService s = pushedTo;
        if (s == null || (displayId < 0 && !dexActive)) return; // in DeX no virtual display exists; DisplayService routes to the DeX display
        try {
            c.call(s);
        } catch (RemoteException e) {
            syncMirror.lost(s);
        }
    }

    /** A service call that returns a String, or null when there is no service. */
    private interface StringCall {
        String call(IDisplayService s) throws RemoteException;
    }

    private String callString(StringCall f) {
        IDisplayService s = pushedTo;
        if (s == null || (displayId < 0 && !dexActive)) return null;
        try {
            return f.call(s);
        } catch (RemoteException e) {
            syncMirror.lost(s);
            return null;
        }
    }


     void drop(Surface s) {
        if (s != null && car) s.release();
    }


    /** What the surface shows when there is no app frame. */

    /** The car's and the phone's wording for a Shizuku state (no problem while connecting). */
    /** DeX mode but the session isn't active: the state's label as title, one sentence with the fix. */
}
