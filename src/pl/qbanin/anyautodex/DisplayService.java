package pl.qbanin.anyautodex;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.app.UiAutomation;
import android.content.AttributionSource;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.VirtualDisplay;
import android.hardware.display.VirtualDisplayConfig;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseArray;
import android.view.Display;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Runs in the Shizuku-spawned process with the <b>shell</b> user's rights (uid 2000), the same
 * ones {@code adb shell} has and the technique scrcpy's {@code --new-display} uses:
 * <ul>
 * <li>a <b>trusted public</b> virtual display (ADD_TRUSTED_DISPLAY), so any app's activities may
 *     start on it, drawing straight into the car's surface (no copy, no encoder);</li>
 * <li>{@code ALWAYS_UNLOCKED} and its own focus (Android 13/14+), so it keeps showing while the
 *     phone is locked and does not steal the phone screen's focus. It still sleeps with the
 *     phone, so {@link PhonePower} keeps the phone awake with its screen dark;</li>
 * <li>activity starts with a launch display (an existing task moves there) and input injection
 *     (INJECT_EVENTS) with the event's display id set.</li>
 * </ul>
 * Hidden APIs are fine here: this process is not an app, so no hidden-API restrictions apply.
 * Bound by {@link Shell} with {@code Shizuku.bindUserService}; it dies with the app's process.
 */
public final class DisplayService extends IDisplayService.Stub {
    private static final String TAG = "AnyAuto.shell";
    private static final String SHELL = "com.android.shell";

    // DisplayManager.VIRTUAL_DISPLAY_FLAG_* (all but the first three are hidden)
    private static final int PUBLIC = 1;
    private static final int PRESENTATION = 1 << 1;
    private static final int OWN_CONTENT_ONLY = 1 << 3;
    private static final int SUPPORTS_TOUCH = 1 << 6;
    private static final int TRUSTED = 1 << 10;
    private static final int OWN_DISPLAY_GROUP = 1 << 11;
    private static final int ALWAYS_UNLOCKED = 1 << 12;
    private static final int TOUCH_FEEDBACK_DISABLED = 1 << 13;
    private static final int OWN_FOCUS = 1 << 14;
    private static final int BASE = PUBLIC | PRESENTATION | OWN_CONTENT_ONLY | SUPPORTS_TOUCH;

    private final Context context;
    private DisplayManager dm;
    private VirtualDisplay display;
    private volatile int displayId = -1;
    private Surface surface;
    private int width, height, dpi, flags;
    // the setting "Stretch portrait apps", read when a display is made
    private boolean stretch = true;
    // the display was made to ignore apps' orientation and size limits (Android 16+)
    private boolean stretched;
    private volatile String lastError = "";
    private volatile PhonePower phone;
    // the car's (and the headless car's) default; the preview asks for the phone's screen
    private boolean keyboardHere = true;
    // where the UI side says its events belong: -1 = decide by the session's state,
    // 0 = this service's own virtual display (the phone preview showing its content
    // while a DeX session is active)
    private int uiInput = -1;
    // last throttled re-scan of the DeX displays in inputTarget() (uptime ms)
    private long lastDexRefreshMs;
    // the setting "Keep the phone's screen on"
    private boolean keepPhoneOn;
    // the car shows AnyAuto (keepRunning)
    private boolean carOn;
    // the display has a display group of its own, so it keeps running while the phone sleeps
    // (Android 14 emulator: group 1); on Android 17 builds it shares the phone's group 0
    private boolean ownGroup;
    // keeps only the car display's group awake (PowerManager.newWakeLock(..., displayId))
    private PowerManager.WakeLock carLock;
    // the samsung dex session (Dex.java), made on the first startDeX
    private Dex dex;
    // the size startDeX asked for: the system makes the DeX display at it
    private int dexW, dexH;
    // the AOSP fallback DeX: our own virtual display hosting the launcher's home
    // (the "DeX-like" desktop); its display id, -1 when the fallback is not running
    private int aospDexDisplay = -1;

    // the headless car for tests: an ImageReader instead of the car's surface
    private static final File HEADLESS_PNG = new File("/data/local/tmp/anyauto-headless.png");
    private HandlerThread readerThread;
    private Handler readerHandler;
    private ImageReader reader;
    private Bitmap frame;
    private long frameSaved;
    private final Runnable saveFrame = this::saveFrame;

    // input injection, looked up once
    private Object inputManager;
    private Method inject, setDisplayId;

    // Shizuku tries (Context) first, then the no-arg constructor.
    public DisplayService() {
        this(null);
    }

    public DisplayService(Context base) {
        context = new ShellContext(base != null ? base : systemContext());
    }

    @Override
    public void destroy() {
        close();
        System.exit(0);
    }

    @Override
    public synchronized int show(Surface s, int w, int h, int d) {
        try {
            // a paused display is the car's syncDex in action: its events are routed
            // by the session's state, not by the phone preview's setting
            if (s == null) uiInput = -1;
            Surface old = surface;
            if (display == null) {
                display = create(w, h, d, s);
                made(w, h, d);
            } else {
                display.setSurface(s);
                if (w > 0 && h > 0 && d > 0 && (w != width || h != height || d != dpi)) {
                    display.resize(w, h, d);
                    Log.i(TAG, "display " + displayId + " resized to " + w + "x" + h + "@" + d);
                }
            }
            surface = s;
            if (w > 0 && h > 0 && d > 0) {
                width = w;
                height = h;
                dpi = d;
            }
            // this process's copy of the previous surface (the app releases its own); the
            // headless reader's surface belongs to the reader
            if (old != null && old != s && (reader == null || old != reader.getSurface())) old.release();
            return displayId;
        } catch (Throwable t) {
            lastError = "display: " + describe(t);
            Log.w(TAG, lastError, t);
            return -1;
        }
    }

    /** A new display: it stays landscape, gets its keyboard, and it (or the phone) is kept awake. */
    private void made(int w, int h, int d) {
        displayId = display.getDisplay().getDisplayId();
        Log.i(TAG, "display " + displayId + " " + w + "x" + h + "@" + d + " flags 0x" + Integer.toHexString(flags)
                + (stretched ? ", portrait apps stretched" : ""));
        keepLandscape();
        applyKeyboard();
        ownGroup = ownGroup(displayId);
        Log.i(TAG, "display " + displayId + (ownGroup
                ? " has its own display group: the phone is left alone"
                : " is in the phone's display group: the phone is kept awake while the car shows it"));
        applyPhoneMode();
    }

    @Override
    public synchronized int stretchPortrait(boolean on) {
        if (stretch == on) return displayId;
        stretch = on;
        if (display == null || on == stretched || ignoreSizeLimits() == null) return displayId;
        // Android reads the switch only when it makes a display: make a new one on the same
        // surface. The old one goes first, since a surface takes one display at a time; its apps
        // move to the phone until the caller opens the app again.
        try {
            Log.i(TAG, "display " + displayId + " remade: portrait apps " + (on ? "stretched" : "upright"));
            display.release();
            display = null;
            displayId = -1;
            dropCarLock();
            display = create(width, height, dpi, surface);
            made(width, height, dpi);
        } catch (Throwable t) {
            lastError = "display: " + describe(t);
            Log.w(TAG, lastError, t);
        }
        return displayId;
    }

    // ActivityInfo.OVERRIDE_ANY_ORIENTATION_TO_USER (Android 15+, @Overridable)
    private static final long ANY_ORIENTATION_TO_USER = 310816437L;

    /**
     * Android 15 can't make a display ignore apps' orientation (createDisplay), but it has a
     * per-app compatibility override for it: with OVERRIDE_ANY_ORIENTATION_TO_USER, on a display
     * that ignores orientation requests (keepLandscape: the car's; the phone's own screen doesn't)
     * the app's fixed orientation counts as "user", so it fills the display. Android reads it when
     * an activity is created and keeps it across reboots. The shell user holds
     * OVERRIDE_COMPAT_CHANGE_CONFIG_ON_RELEASE_BUILD; IPlatformCompat.putOverridesOnReleaseBuilds
     * doesn't kill the app (`am compat enable` does). Android 14 doesn't know the change id and
     * skips it.
     */
    @Override
    public String stretchApps(String[] put, String[] remove) {
        try {
            Object binder = Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "platform_compat");
            Object pc = Class.forName("com.android.internal.compat.IPlatformCompat$Stub")
                    .getMethod("asInterface", android.os.IBinder.class).invoke(null, binder);
            if (put != null && put.length > 0) {
                Object b = Class.forName("android.app.compat.PackageOverride$Builder").getConstructor().newInstance();
                b.getClass().getMethod("setEnabled", boolean.class).invoke(b, true);
                java.util.Map<Long, Object> m = new java.util.HashMap<>();
                m.put(ANY_ORIENTATION_TO_USER, b.getClass().getMethod("build").invoke(b));
                Class<?> cc = Class.forName("com.android.internal.compat.CompatibilityOverrideConfig");
                Object config = cc.getConstructor(java.util.Map.class).newInstance(m);
                Method putIt = pc.getClass().getMethod("putOverridesOnReleaseBuilds", cc, String.class);
                for (String p : put) putIt.invoke(pc, config, p);
                Log.i(TAG, "portrait apps stretched by app: " + String.join(", ", put));
            }
            if (remove != null && remove.length > 0) {
                Class<?> rc = Class.forName("com.android.internal.compat.CompatibilityOverridesToRemoveConfig");
                Object config = rc.getConstructor(java.util.Set.class)
                        .newInstance(new java.util.HashSet<>(java.util.Collections.singleton(ANY_ORIENTATION_TO_USER)));
                Method removeIt = pc.getClass().getMethod("removeOverridesOnReleaseBuilds", rc, String.class);
                for (String p : remove) removeIt.invoke(pc, config, p);
                Log.i(TAG, "portrait apps no longer stretched: " + String.join(", ", remove));
            }
            return "ok";
        } catch (Throwable t) {
            lastError = "stretch apps: " + describe(t);
            Log.w(TAG, lastError, t);
            return lastError;
        }
    }

    /** VirtualDisplayConfig.Builder.setIgnoreActivitySizeRestrictions (Android 16+), or null. */
    private static Method ignoreSizeLimits() {
        if (Build.VERSION.SDK_INT < 34) return null;
        try {
            return VirtualDisplayConfig.Builder.class.getMethod("setIgnoreActivitySizeRestrictions", boolean.class);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    /** Tries the full flag set first and drops the newer, permission-gated flags one step at a time. */
    private VirtualDisplay create(int w, int h, int d, Surface s) throws Exception {
        DisplayManager dm = dm();
        int sdk = Build.VERSION.SDK_INT;
        // no DEVICE_DISPLAY_GROUP (it belongs to virtual devices; we have none)
        int[] tries = {
                sdk >= 34 ? BASE | TRUSTED | OWN_DISPLAY_GROUP | ALWAYS_UNLOCKED | TOUCH_FEEDBACK_DISABLED
                        | OWN_FOCUS : -1,
                sdk >= 33 ? BASE | TRUSTED | OWN_DISPLAY_GROUP | ALWAYS_UNLOCKED | TOUCH_FEEDBACK_DISABLED : -1,
                BASE | TRUSTED,
                BASE,
        };
        Exception last = null;
        for (int f : tries) {
            if (f < 0) continue;
            try {
                VirtualDisplay vd = createDisplay(dm, w, h, d, s, f);
                if (vd != null) {
                    flags = f;
                    return vd;
                }
            } catch (SecurityException | IllegalArgumentException e) {
                Log.i(TAG, "flags 0x" + Integer.toHexString(f) + " refused: " + e);
                last = e;
            }
        }
        throw last != null ? last : new IllegalStateException("createVirtualDisplay returned null");
    }

    /**
     * Android 16+, with "Stretch portrait apps" on: a display that ignores every app's fixed
     * orientation, aspect ratio and resizability, so a portrait-only app (Amap, Bilibili) fills
     * the car's landscape screen instead of standing in a column in the middle. The system API
     * VirtualDisplayConfig.Builder.setIgnoreActivitySizeRestrictions only needs a trusted display
     * (DisplayManagerService). Before Android 16 the method is missing and apps stay upright.
     */
    private VirtualDisplay createDisplay(DisplayManager dm, int w, int h, int d, Surface s, int f) throws Exception {
        stretched = false;
        Method ignore = ignoreSizeLimits();
        if (stretch && ignore != null && (f & TRUSTED) != 0) {
            VirtualDisplayConfig.Builder b = new VirtualDisplayConfig.Builder("AnyAuto", w, h, d)
                    .setFlags(f).setSurface(s);
            ignore.invoke(b, true);
            VirtualDisplay vd = dm.createVirtualDisplay(b.build());
            stretched = vd != null;
            return vd;
        }
        return dm.createVirtualDisplay("AnyAuto", w, h, d, s, f);
    }

    @Override
    public synchronized void keyboardHere(boolean here) {
        if (keyboardHere == here) return;
        keyboardHere = here;
        if (display != null) applyKeyboard();
        // a keyboard on the phone needs the phone's screen on
        applyPhoneMode();
    }

    @Override
    public boolean phoneScreenFights() {
        PhonePower p = phone;
        return p != null && p.fights();
    }

    @Override
    public synchronized void phoneScreenOn(boolean on) {
        if (keepPhoneOn == on) return;
        keepPhoneOn = on;
        applyPhoneMode();
    }

    /**
     * Where the display's keyboard opens (IME policy, like scrcpy's {@code --display-ime-policy}):
     * LOCAL puts it on the display itself; FALLBACK_DISPLAY (Android's default for a virtual
     * display) on the phone's screen, which is dark while the car uses the display. A keyboard on
     * the display only stays open while that display has the focus, and a finger on the phone's
     * screen takes the focus, so the preview keeps the keyboard on the phone. Needs a trusted
     * display and INTERNAL_SYSTEM_WINDOW (the shell user has it). Best effort: if it is refused,
     * the display still works and the keyboard stays on the phone.
     */
    /** IWindowManager, straight from ServiceManager: WindowManagerGlobal.getWindowManagerService()
     *  needs ApplicationSharedMemory on Android 17, which this process never sets up. */
    private static Object windowManager() throws Exception {
        Object binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, Context.WINDOW_SERVICE);
        return Class.forName("android.view.IWindowManager$Stub")
                .getMethod("asInterface", android.os.IBinder.class).invoke(null, binder);
    }

    /**
     * The display never turns for an app. A virtual display follows an app's requested
     * orientation like a phone: on Android 14 a portrait-only app turned it to portrait (rotation
     * 270, 392x696), and the car's landscape surface then showed the whole display shrunk into a
     * narrow column, with the car's taps landing in the wrong places. Android 17 letterboxes such
     * apps by itself. Here every Android gets that: the app stays upright at full height in a
     * column in the middle (on Android 16+ {@link #createDisplay} can make it fill the display
     * instead: the setting "Stretch portrait apps"). Rotation 0 is the display's own shape, so a portrait-shaped dashboard
     * card stays portrait. Any one of the three settings was enough on Android 14; each is best
     * effort (all need SET_ORIENTATION, which the shell user has).
     */
    private void keepLandscape() {
        int id = displayId;
        Object wm;
        try {
            wm = windowManager();
        } catch (Throwable t) {
            Log.w(TAG, "orientation: no window manager: " + describe(t));
            return;
        }
        StringBuilder done = new StringBuilder();
        for (Method m : wm.getClass().getMethods()) {
            Class<?>[] p = m.getParameterTypes();
            try {
                switch (m.getName()) {
                    case "setIgnoreOrientationRequest": // Android 12+: (displayId, ignore)
                        if (p.length == 2 && p[0] == int.class && p[1] == boolean.class) {
                            m.invoke(wm, id, true);
                            done.append(" ignore-requests");
                        }
                        break;
                    case "setFixedToUserRotation": // Android 10+: (displayId, FIXED_TO_USER_ROTATION_ENABLED = 2)
                        if (p.length == 2 && p[0] == int.class && p[1] == int.class) {
                            m.invoke(wm, id, 2);
                            done.append(" fixed-to-user");
                        }
                        break;
                    case "freezeDisplayRotation": // (displayId, rotation), (displayId, rotation, caller) on 14+
                        if (p.length == 2 && p[0] == int.class && p[1] == int.class) {
                            m.invoke(wm, id, 0);
                            done.append(" rotation-0");
                        } else if (p.length == 3 && p[0] == int.class && p[1] == int.class && p[2] == String.class) {
                            m.invoke(wm, id, 0, "AnyAuto");
                            done.append(" rotation-0");
                        }
                        break;
                }
            } catch (Throwable t) {
                Log.w(TAG, "orientation: " + m.getName() + ": " + describe(t));
            }
        }
        Log.i(TAG, "display " + id + " stays as it is:" + (done.length() == 0 ? " nothing applied" : done));
    }

    private void applyKeyboard() {
        int id = displayId;
        boolean here = keyboardHere;
        if ((flags & TRUSTED) == 0) {
            if (here) Log.i(TAG, "display not trusted: the keyboard stays on the phone");
            return;
        }
        try {
            Object wm = windowManager();
            if (Build.VERSION.SDK_INT >= 31) {
                // WindowManager.DISPLAY_IME_POLICY_LOCAL = 0, DISPLAY_IME_POLICY_FALLBACK_DISPLAY = 1
                wm.getClass().getMethod("setDisplayImePolicy", int.class, int.class)
                        .invoke(wm, id, here ? 0 : 1);
            } else {
                wm.getClass().getMethod("setShouldShowIme", int.class, boolean.class).invoke(wm, id, here);
            }
            Log.i(TAG, "keyboard for display " + id + " opens " + (here ? "on it" : "on the phone"));
        } catch (Throwable t) {
            // not lastError: that one explains failures, and the display itself is fine
            Log.w(TAG, "keyboard stays on the phone: " + describe(t), t);
        }
    }

    // ------------------------------------------------------------------ the keyboard button

    private final Object a11yLock = new Object();
    private HandlerThread a11yThread;

    /**
     * Reads the keyboard state through accessibility (a UiAutomation, like {@code uiautomator}
     * uses; the shell user may connect one), connected only for this press so accessibility is not
     * left on while driving. Then: keyboard open (on the display, or on the phone with the setting
     * "On the phone") → Back closes it; a focused text field → a tap on it opens the keyboard, the
     * same as a finger would.
     */
    @Override
    public String toggleKeyboard() {
        int id;
        boolean here;
        synchronized (this) {
            id = displayId;
            here = keyboardHere;
        }
        if (id < 0) return "error: no display";
        if (Build.VERSION.SDK_INT < 30) return "old android"; // getWindowsOnAllDisplays
        synchronized (a11yLock) {
            UiAutomation ua = null;
            try {
                ua = connectA11y();
                Object[] state = keyboardState(ua, id, here);
                AccessibilityNodeInfo field = (AccessibilityNodeInfo) state[1];
                if ((Boolean) state[0]) {
                    key(KeyEvent.KEYCODE_BACK);
                    return "hidden";
                }
                if (field == null) return "no field";
                Rect r = new Rect();
                field.getBoundsInScreen(r);
                tap(id, r.centerX(), r.centerY());
                return "shown";
            } catch (Throwable t) {
                Log.w(TAG, "keyboard button: " + describe(t), t);
                return "error: " + describe(t);
            } finally {
                disconnectA11y(ua);
            }
        }
    }

    /** {keyboard open (Boolean), focused text field or null}. */
    private static Object[] keyboardState(UiAutomation ua, int id, boolean here) {
        boolean shown = false;
        AccessibilityNodeInfo field = null;
        // web pages build their accessibility tree on demand: look again briefly
        for (int i = 0; i < 4 && !shown && field == null; i++) {
            if (i > 0) SystemClock.sleep(200);
            SparseArray<List<AccessibilityWindowInfo>> all = ua.getWindowsOnAllDisplays();
            shown = hasKeyboard(all.get(id)) || (!here && hasKeyboard(all.get(Display.DEFAULT_DISPLAY)));
            if (!shown) field = focusedField(all.get(id));
        }
        return new Object[]{shown, field};
    }

    private static boolean hasKeyboard(List<AccessibilityWindowInfo> windows) {
        if (windows == null) return false;
        for (AccessibilityWindowInfo w : windows) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) return true;
        }
        return false;
    }

    /** The text field with the input focus in the display's windows, top window first. */
    private static AccessibilityNodeInfo focusedField(List<AccessibilityWindowInfo> windows) {
        if (windows == null) return null;
        for (AccessibilityWindowInfo w : windows) {
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null) continue;
            AccessibilityNodeInfo f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (f != null && f.isEditable()) return f;
        }
        return null;
    }

    private UiAutomation connectA11y() throws Exception {
        if (a11yThread == null) {
            a11yThread = new HandlerThread("anyauto-a11y");
            a11yThread.start();
        }
        Class<?> iconn = Class.forName("android.app.IUiAutomationConnection");
        Object conn = Class.forName("android.app.UiAutomationConnection").getDeclaredConstructor().newInstance();
        UiAutomation ua;
        try {
            // (Looper, connection): Android 7 to 17, on our own thread
            Constructor<UiAutomation> k = UiAutomation.class.getDeclaredConstructor(Looper.class, iconn);
            k.setAccessible(true);
            ua = k.newInstance(a11yThread.getLooper(), conn);
        } catch (NoSuchMethodException e) {
            Constructor<UiAutomation> k = UiAutomation.class.getDeclaredConstructor(Context.class, iconn);
            k.setAccessible(true);
            ua = k.newInstance(context, conn);
        }
        Method connect = UiAutomation.class.getDeclaredMethod("connect", int.class);
        connect.setAccessible(true);
        connect.invoke(ua, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        AccessibilityServiceInfo info = ua.getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        ua.setServiceInfo(info);
        return ua;
    }

    private static void disconnectA11y(UiAutomation ua) {
        if (ua == null) return;
        try {
            Method m = UiAutomation.class.getDeclaredMethod("disconnect");
            m.setAccessible(true);
            m.invoke(ua);
        } catch (Throwable t) {
            Log.w(TAG, "accessibility disconnect: " + describe(t));
        }
    }

    /** A finger tap at display pixels (x, y). */
    private void tap(int id, int x, int y) {
        MotionEvent.PointerProperties[] props = {new MotionEvent.PointerProperties()};
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
        coords[0].x = Math.max(0, Math.min(width - 1, x));
        coords[0].y = Math.max(0, Math.min(height - 1, y));
        coords[0].pressure = 1f;
        coords[0].size = 1f;
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, props, coords,
                    0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
            inject(e, id);
            e.recycle();
            if (action == MotionEvent.ACTION_DOWN) SystemClock.sleep(60);
        }
    }

    /** DisplayManager(Context) is hidden; the shell context makes its calls come from com.android.shell. */
    private synchronized DisplayManager dm() throws Exception {
        if (dm == null) {
            Constructor<DisplayManager> c = DisplayManager.class.getDeclaredConstructor(Context.class);
            c.setAccessible(true);
            dm = c.newInstance(context);
        }
        return dm;
    }

    @Override
    public synchronized void keepRunning(boolean on) {
        carOn = on;
        applyPhoneMode();
    }

    /**
     * What happens to the phone while the car shows AnyAuto:
     * <ul>
     * <li>the display has its own display group (it runs while the phone sleeps): the phone is
     *     left alone, it sleeps, locks and can be used as usual; a wake lock for the car display
     *     alone keeps that one awake;</li>
     * <li>it shares the phone's group (Android 17 builds with desktop mode): the phone must stay
     *     awake, so {@link PhonePower} keeps it awake with its screen dark;</li>
     * <li>"Keep the phone's screen on", or the keyboard on the phone: the phone stays awake with
     *     its screen on, in both cases.</li>
     * </ul>
     */
    private synchronized void applyPhoneMode() {
        try {
            boolean lit = keepPhoneOn || !keyboardHere;
            if (ownGroup && !lit) {
                if (phone != null) phone.releaseNow();
            } else {
                if (phone == null) {
                    if (!carOn) return;
                    phone = new PhonePower(context, dm(), !lit);
                }
                phone.setDark(!lit);
                phone.keep(carOn);
            }
            carLock(carOn && ownGroup);
        } catch (Throwable t) {
            lastError = "phone power: " + describe(t);
            Log.w(TAG, lastError, t);
        }
    }

    /** The car display's wake lock belongs to its display id: a new display needs a new one. */
    private void dropCarLock() {
        if (carLock != null && carLock.isHeld()) carLock.release();
        carLock = null;
    }

    /** A screen wake lock for the car display's group only (hidden API, Android 13+); best effort. */
    private void carLock(boolean on) {
        try {
            if (on && carLock == null) {
                PowerManager pm = context.createPackageContext(SHELL, 0).getSystemService(PowerManager.class);
                Method m = PowerManager.class.getMethod("newWakeLock", int.class, String.class, int.class);
                carLock = (PowerManager.WakeLock) m.invoke(pm,
                        PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "AnyAuto:car-display", displayId);
                carLock.setReferenceCounted(false);
            }
            if (carLock == null) return;
            if (on && !carLock.isHeld()) {
                carLock.acquire();
                Log.i(TAG, "car display kept awake on its own; the phone is untouched");
            } else if (!on && carLock.isHeld()) {
                carLock.release();
            }
        } catch (Throwable t) {
            Log.i(TAG, "no wake lock for the car display alone: " + describe(t));
        }
    }

    /** True when the display's group is not the phone's (DisplayInfo.displayGroupId, Android 12+). */
    private static boolean ownGroup(int id) {
        if (Build.VERSION.SDK_INT < 31) return false;
        try {
            Object g = Class.forName("android.hardware.display.DisplayManagerGlobal").getMethod("getInstance").invoke(null);
            Method info = g.getClass().getMethod("getDisplayInfo", int.class);
            Object car = info.invoke(g, id), phone = info.invoke(g, Display.DEFAULT_DISPLAY);
            if (car == null || phone == null) return false;
            java.lang.reflect.Field f = car.getClass().getField("displayGroupId");
            return f.getInt(car) != f.getInt(phone);
        } catch (Throwable t) {
            Log.i(TAG, "display group unknown: " + describe(t));
            return false;
        }
    }

    @Override
    public synchronized String launch(ComponentName component) {
        if (display == null) return "no display";
        Intent intent = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        // an existing task of the app moves to the launch display (checked on Android 17)
        Bundle options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle();
        try {
            Object atm = Build.VERSION.SDK_INT >= 29
                    ? Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
                    : ActivityManager.class.getMethod("getService").invoke(null);
            for (Method m : atm.getClass().getMethods()) {
                if (!m.getName().equals("startActivity")) continue;
                Class<?>[] p = m.getParameterTypes();
                Object[] args;
                if (p.length == 11 && p[3] == Intent.class) {
                    // API 30+: (caller, callingPackage, callingFeatureId, intent, resolvedType,
                    //           resultTo, resultWho, requestCode, flags, profilerInfo, options)
                    args = new Object[]{null, SHELL, null, intent, null, null, null, 0, 0, null, options};
                } else if (p.length == 10 && p[2] == Intent.class) {
                    // API 29: the same without callingFeatureId
                    args = new Object[]{null, SHELL, intent, null, null, null, 0, 0, null, options};
                } else {
                    continue;
                }
                int res = (Integer) m.invoke(atm, args);
                // 0 started, 1/2/3 brought to front / delivered to the top instance
                if (res >= 0) return "ok";
                lastError = "start " + component.flattenToShortString() + ": " + res;
                return lastError;
            }
            lastError = "no usable startActivity on " + atm.getClass().getName();
        } catch (Throwable t) {
            lastError = "start " + component.flattenToShortString() + ": " + describe(t);
            Log.w(TAG, lastError, t);
        }
        return lastError;
    }

    /**
     * Removes every task on the display (IActivityTaskManager.removeTask, as a swipe in Recents
     * does; the shell user has REMOVE_TASKS). The tasks are found with getTasks, whose parameters
     * changed over the versions: (max) on 10, (max, filterOnlyVisibleRecents, keepIntentExtra) on
     * 12, plus displayId on 13+. Each task's display is its TaskInfo.displayId (hidden field).
     */
    @Override
    public synchronized String closeApp() {
        if (display == null) return "no display";
        try {
            Object atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
            List<?> tasks = null;
            for (Method m : atm.getClass().getMethods()) {
                if (!m.getName().equals("getTasks")) continue;
                Class<?>[] p = m.getParameterTypes();
                Object[] a = new Object[p.length];
                for (int i = 0; i < p.length; i++) {
                    if (p[i] == int.class) a[i] = i == 0 ? 100 : displayId;
                    else if (p[i] == boolean.class) a[i] = false;
                }
                tasks = (List<?>) m.invoke(atm, a);
                break;
            }
            if (tasks == null) {
                lastError = "no usable getTasks on " + atm.getClass().getName();
                return lastError;
            }
            Method remove = atm.getClass().getMethod("removeTask", int.class);
            java.lang.reflect.Field onDisplay = android.app.TaskInfo.class.getField("displayId");
            int removed = 0;
            for (Object t : tasks) {
                android.app.TaskInfo info = (android.app.TaskInfo) t;
                if (onDisplay.getInt(info) != displayId) continue;
                boolean ok = (Boolean) remove.invoke(atm, info.taskId);
                Log.i(TAG, "close: task " + info.taskId + " (" + (info.baseActivity == null ? "?"
                        : info.baseActivity.flattenToShortString()) + ") " + (ok ? "removed" : "not removed"));
                if (ok) removed++;
            }
            return removed > 0 ? "ok" : "none";
        } catch (Throwable t) {
            lastError = "close: " + describe(t);
            Log.w(TAG, lastError, t);
            return lastError;
        }
    }

    @Override
    public synchronized int phoneGroup() {
        return display == null ? -1 : ownGroup ? 0 : 1;
    }

    @Override
    public void touch(MotionEvent event) {
        int id = inputTarget();
        if (id >= 0) inject(event, id);
        event.recycle();
    }

    @Override
    public void key(int keyCode) {
        int id = inputTarget();
        if (id < 0) return;
        long now = SystemClock.uptimeMillis();
        for (int action : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            KeyEvent e = new KeyEvent(now, now, action, keyCode, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD,
                    0, 0, InputDevice.SOURCE_KEYBOARD);
            inject(e, id);
        }
    }

    /** A character from the phone's on-screen keyboard: one event carries it. */
    @Override
    public void keyChar(int unicodeChar) {
        int id = inputTarget();
        if (id < 0) return;
        long now = SystemClock.uptimeMillis();
        // metaState must be 0: in this slot VIRTUAL_KEYBOARD (=1) reads as META_SHIFT_LEFT
        KeyEvent e = new KeyEvent(now, String.valueOf((char) unicodeChar), 0, 0);
        inject(e, id);
    }

    @Override
    public void keyEvent(KeyEvent e) {
        int id = inputTarget();
        if (id >= 0) inject(e, id);
    }

    @Override
    public synchronized int[] inputSize() {
        int id = inputTarget();
        if (id < 0) return new int[]{-1, -1};
        if (dex != null && Dex.ACTIVE.equals(dex.state())) {
            // The "Desktop" display and the WFD pipe are different displays:
            // each takes its real logical size, never the configured dexW/dexH
            // (the stream's requested size, matching neither reliably).
            // {-1, -1} when not known yet: MirrorGeometry falls back to the
            // effective size instead of a stale Prefs value.
            int[] ui = dex.uiDisplaySize();
            int[] stream = dex.streamDisplaySize();
            int[] picked = DexInputSize.pick(id, dex.uiDisplayId(), dex.displayId(),
                    ui, stream, width, height);
            Log.i(TAG, "inputSize: target " + id + " desktop " + dex.uiDisplayId()
                    + " " + ui[0] + "x" + ui[1] + " stream " + dex.displayId()
                    + " " + stream[0] + "x" + stream[1] + " -> " + picked[0] + "x" + picked[1]);
            return picked;
        }
        return new int[]{width, height};
    }

    @Override
    public synchronized int[] streamSize() {
        if (dex == null || !Dex.ACTIVE.equals(dex.state())) return new int[]{-1, -1};
        int[] sz = dex.streamDisplaySize();
        if (sz != null && sz[0] > 0 && sz[1] > 0) return sz;
        if (dexW > 0 && dexH > 0) return new int[]{dexW, dexH};
        return new int[]{-1, -1};
    }

    /** Where input goes: the display the UI side says its events belong to, else the
     * DeX display while its session is active, else our own. */
    private int inputTarget() {
        // the phone preview told us it shows the virtual display's own content
        // ("Apps" mode): its events are in the virtual display's coordinates and
        // stay on it even while a DeX session is active
        if (uiInput == 0 && displayId >= 0) return displayId;
        if (dex != null && Dex.ACTIVE.equals(dex.state())) {
            // touch lands on the "Desktop" display (where the DeX UI lives), not on the WFD
            // video pipe (dex.displayId()), which hosts no windows and drops the events
            int ui = dex.uiDisplayId();
            long now = SystemClock.uptimeMillis();
            if (ui < 0 || DexDisplayCache.due(now, lastDexRefreshMs, 500)) {
                // The cached "Desktop" id can be stale after a session restart
                // (recreated display, new id): re-scan at most every 500 ms,
                // not only when the cache is empty, and re-read it (PRIV-114).
                dex.refreshDisplays();
                lastDexRefreshMs = now;
                ui = dex.uiDisplayId();
            }
            if (ui >= 0) return ui;
            if (dex.displayId() >= 0) return dex.displayId();
        }
        if (aospDexDisplay >= 0) return aospDexDisplay;
        return displayId;
    }

    @Override
    public synchronized void inputDisplay(int displayId) {
        uiInput = displayId == 0 ? 0 : -1;
    }
    private void inject(InputEvent e, int id) {
        try {
            if (inject == null) {
                // InputManagerGlobal holds injectInputEvent from Android 14 on, InputManager before
                Class<?> c;
                try {
                    c = Class.forName("android.hardware.input.InputManagerGlobal");
                } catch (ClassNotFoundException old) {
                    c = Class.forName("android.hardware.input.InputManager");
                }
                inputManager = c.getMethod("getInstance").invoke(null);
                inject = c.getMethod("injectInputEvent", InputEvent.class, int.class);
                setDisplayId = InputEvent.class.getMethod("setDisplayId", int.class);
            }
            setDisplayId.invoke(e, id);
            inject.invoke(inputManager, e, 0); // INJECT_INPUT_EVENT_MODE_ASYNC
            // which display the event lands on (mis-routing to the window-less WFD pipe was the
            // #1 dex touch bug); log down/up and keys, skip the flood of move events
            int act = e instanceof MotionEvent ? ((MotionEvent) e).getAction() : -1;
            if (act != MotionEvent.ACTION_MOVE) Log.i(TAG, "input -> display " + id + " action " + act);
        } catch (Throwable t) {
            lastError = "input: " + describe(t);
            Log.w(TAG, lastError, t);
        }
    }

    @Override
    public synchronized void close() {
        if (dex != null) {
            try {
                dex.stop();
            } catch (Throwable ignored) {
            }
        }
        aospDexDisplay = -1;
        if (phone != null) phone.releaseNow();
        dropCarLock();
        if (display != null) {
            Log.i(TAG, "display " + displayId + " released");
            display.release();
            display = null;
        }
        displayId = -1;
        if (surface != null && (reader == null || surface != reader.getSurface())) surface.release();
        surface = null;
        if (reader != null) {
            reader.close();
            reader = null;
        }
    }

    @Override
    public synchronized int startDeX(int w, int h, int d, int videoPort) {
        try {
            if (dex == null) dex = new Dex();
            int id = dex.start(w, h, d, videoPort);
            dexW = w;
            dexH = h;
            // A new DeX session owns the input: drop a stale uiInput=0 left by an
            // "Apps" preview, or every touch keeps going to the virtual display
            // (paused in DeX) instead of the Desktop. PreviewActivity re-asserts
            // its own mode on surfaceChanged, so an Apps preview opened after
            // this still wins.
            uiInput = -1;
            lastDexRefreshMs = 0; // a new session re-scans on its first inputTarget() anyway (Dex.start() resets uiDisplayId to -1); reset for clarity
            Log.i(TAG, "startDeX: display " + id);
            return id;
        } catch (Throwable t) {
            lastError = "dex: " + describe(t);
            Log.w(TAG, lastError, t);
            // on a samsung device its own error stands (one ui too old, rtsp timeout);
            // anywhere else the samsung pipeline is absent for good: fall back
            if (samsungManufacturer()) return -1;
            return aospDex(w, h, d);
        }
    }

    /** True when the device is a samsung one (Build.MANUFACTURER, or the property). */
    private static boolean samsungManufacturer() {
        String m = Build.MANUFACTURER;
        if (m == null || m.isEmpty()) m = sysProperty("ro.product.manufacturer", "");
        return "samsung".equalsIgnoreCase(m);
    }

    private static String sysProperty(String key, String def) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            return (String) sp.getMethod("get", String.class, String.class).invoke(null, key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    /**
     * The AOSP fallback: with no samsung dex api, the "dex display" is our own virtual
     * display, and its desktop is the system launcher's home on it. It reuses the car
     * display machinery (the same surface, the same input path), so the phone's preview
     * shows the desktop the way it shows the apps' display. Returns the display id, or -1.
     */
    private int aospDex(int w, int h, int d) {
        if (aospDexDisplay >= 0) return aospDexDisplay; // already running
        int id = show(surface, w, h, d); // created or reused (and resized)
        if (id < 0) return -1;
        String home = homeComponent();
        if (home == null) {
            lastError = "dex: no launcher home found";
            return -1;
        }
        try {
            // an explicit component: a HOME-category start sticks to the phone's home task
            // (display 0) and draws nothing on the virtual display
            java.lang.Process p = Runtime.getRuntime().exec(
                    new String[]{"am", "start", "-n", home, "--display", String.valueOf(id)});
            p.waitFor();
            if (p.exitValue() != 0) {
                lastError = "dex: home start failed";
                return -1;
            }
        } catch (Exception e) {
            lastError = "dex: home start: " + e;
            return -1;
        }
        aospDexDisplay = id;
        dexW = w;
        dexH = h;
        Log.i(TAG, "aosp dex: display " + id + " home " + home);
        return id;
    }

    /** The default launcher's home component ("pkg/.act"), or null. */
    private String homeComponent() {
        try {
            android.content.pm.ResolveInfo r = context.getPackageManager()
                    .resolveActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0);
            if (r != null && r.activityInfo != null)
                return r.activityInfo.packageName + "/" + r.activityInfo.name;
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** The display the DeX session runs on (samsung's, or the AOSP fallback's), -1 = none. */
    private int dexDisplayId() {
        if (dex != null && Dex.ACTIVE.equals(dex.state()) && dex.displayId() >= 0) return dex.displayId();
        return aospDexDisplay;
    }

    @Override
    public synchronized void stopDeX() {
        if (dex != null) {
            try {
                dex.stop();
            } catch (Throwable t) {
                lastError = "dex stop: " + describe(t);
                Log.w(TAG, lastError, t);
            }
        }
        if (aospDexDisplay >= 0) {
            // the fallback desktop was our own display: take it down, its tasks move
            // back to the phone, like the dex display going away on samsung
            aospDexDisplay = -1;
            Log.i(TAG, "aosp dex display " + displayId + " released");
            if (display != null) display.release();
            display = null;
            displayId = -1;
            if (surface != null && (reader == null || surface != reader.getSurface())) surface.release();
            surface = null;
            if (reader != null) {
                reader.close();
                reader = null;
            }
        }
    }

    @Override
    public synchronized String dexState() {
        if (aospDexDisplay >= 0) return Dex.ACTIVE;
        return dex != null ? dex.state() : Dex.OFF;
    }

    @Override
    public synchronized String dexWindowBounds() {
        return dex != null ? dex.dexWindowBounds() : "";
    }

    @Override
    public synchronized String snapDexWindow(String ratio, int side) {
        return dex != null ? dex.snapWindow(ratio, side) : "error: no DeX";
    }

    @Override
    public synchronized String clampDexWindow(int dpi) {
        return dex != null ? dex.clampWindowTop(dpi) : "";
    }

    // ---- PRIV-298 voice ----
    private static String shell(String... cmd) {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
            java.lang.Process p = pb.start();
            StringBuilder sb = new StringBuilder();
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            p.waitFor();
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    private static boolean shellOk(String... cmd) {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
            java.lang.Process p = pb.start();
            p.getInputStream().transferTo(new java.io.ByteArrayOutputStream());
            p.waitFor();
            return p.exitValue() == 0;
        } catch (Exception e) { return false; }
    }

    /** Only lines inside "Display #<dexId>:" sections count. */
    private static String dexSection(String dump, int dexId) {
        int i = dump.indexOf("Display #" + dexId + ":");
        if (i < 0) return "";
        String section = dump.substring(i);
        int j = section.indexOf("Display #", 8);
        return j > 0 ? section.substring(0, j) : section;
    }

    @Override
    public synchronized String dexTasks() {
        int id = dexDisplayId();
        if (id < 0) return "";
        String dump = dexSection(shell("dumpsys", "activity", "activities"), id);
        StringBuilder out = new StringBuilder();
        String[] lines = dump.split("\n");
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].contains("Task{") || !lines[i].contains("mode=freeform")) continue;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(":(\\S+) U=").matcher(lines[i]);
            if (!m.find()) continue;
            int tid = DexSpike.parseTaskId(lines[i]);
            for (int j = i + 1; j < Math.min(lines.length, i + 7); j++) {
                java.util.regex.Matcher b = java.util.regex.Pattern.compile("mBounds=Rect\\(([^)]+)\\)").matcher(lines[j]);
                if (b.find()) {
                    if (out.length() > 0) out.append(';');
                    out.append(m.group(1)).append('|').append(tid).append('|').append(b.group(1));
                    break;
                }
            }
        }
        return out.toString();
    }

    @Override
    public synchronized String dexLaunch(String component) {
        return launchDexApp(component);
    }

    @Override
    public synchronized String dexTap(int x, int y) {
        int id = dexDisplayId();
        if (id < 0) return "no DeX display";
        return shellOk("input", "-d", String.valueOf(id), "tap", String.valueOf(x), String.valueOf(y)) ? "ok" : "tap failed";
    }

    @Override
    public synchronized String dexSwipe(int x1, int y1, int x2, int y2, int durationMs) {
        int id = dexDisplayId();
        if (id < 0) return "no DeX display";
        return shellOk("input", "-d", String.valueOf(id), "swipe", String.valueOf(x1), String.valueOf(y1),
                String.valueOf(x2), String.valueOf(y2), String.valueOf(durationMs)) ? "ok" : "swipe failed";
    }

    @Override
    public synchronized String dexTypeText(String text) {
        int id = dexDisplayId();
        if (id < 0) return "no DeX display";
        if (DexSpike.isAsciiOnly(text)) {
            String escaped = DexSpike.escapeInputText(text);
            if (escaped == null) return "bad text";
            return shellOk("input", "-d", String.valueOf(id), "text", escaped) ? "ok" : "text failed";
        }
        // Polish: Accessibility ACTION_SET_TEXT via the spike receiver (foreground explicit).
        return shellOk("am", "broadcast", "--receiver-foreground", "-n", "pl.qbanin.anyautodex/.DexSpikeReceiver",
                "-a", "pl.qbanin.anyautodex.DEX_SPIKE_SET_TEXT", "--es", "text", text) ? "ok" : "broadcast failed";
    }

    @Override
    public synchronized String dexCloseApp(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "no package";
        if (pkg.equals("*")) {
            String tasks = dexTasks();
            if (tasks.isEmpty()) return "none";
            for (String t : tasks.split(";")) {
                int bar = t.indexOf('|');
                if (bar > 0) shell("am", "force-stop", t.substring(0, bar));
            }
            return "ok";
        }
        shell("am", "force-stop", pkg);
        return "ok";
    }

    @Override
    public synchronized String dexForeground() {
        return dexTopApp();
    }

    @Override
    public synchronized String dexResizeWindow(int left, int top, int right, int bottom) {
        int id = dexDisplayId();
        if (id < 0) return "no DeX display";
        String dump = dexSection(shell("dumpsys", "activity", "activities"), id);
        for (String line : dump.split("\n")) {
            if (line.contains("Task{") && line.contains("mode=freeform")) {
                int tid = DexSpike.parseTaskId(line);
                if (tid >= 0) {
                    shell("cmd", "activity", "task", "resize", String.valueOf(tid),
                            String.valueOf(left), String.valueOf(top), String.valueOf(right), String.valueOf(bottom));
                    return "ok";
                }
            }
        }
        return "no window";
    }

    @Override
    public String dexTopApp() { // not synchronized: dumpsys runs outside the state lock
        int id = dexDisplayId();
        if (id < 0) return "";
        // the activity resumed on the DeX display, as "pkg/.act", from dumpsys
        try {
            java.lang.Process p = Runtime.getRuntime().exec("dumpsys activity activities");
            StringBuilder sb = new StringBuilder();
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream()));
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            r.close();
            String text = sb.toString();
            int i = text.indexOf("Display #" + id + ":");
            if (i < 0) i = text.indexOf("Display #" + id + " ");
            if (i < 0) return "";
            String section = text.substring(i);
            int j = section.indexOf("Display #", 8);
            if (j > 0 && j < section.length()) section = section.substring(0, j);
            int k = section.indexOf("mResumedActivity: ActivityRecord{");
            if (k < 0) return "";
            int a = section.indexOf(" u0 ", k);
            if (a < 0) return "";
            int b = section.indexOf(' ', a + 4);
            return b > a ? section.substring(a + 4, b) : "";
        } catch (Exception e) {
            return "";
        }
    }

    @Override
    public synchronized String launchDexApp(String component) {
        int id = dexDisplayId();
        if (id < 0) return "no DeX display";
        try {
            java.lang.Process p = Runtime.getRuntime().exec(
                    new String[]{"am", "start", "-n", component, "--display", String.valueOf(id)});
            p.waitFor();
            return p.exitValue() == 0 ? "ok" : "start failed";
        } catch (Exception e) {
            return e.toString();
        }
    }

    @Override
    public synchronized int showHeadless(int w, int h, int d) {
        if (reader == null || reader.getWidth() != w || reader.getHeight() != h) {
            if (readerThread == null) {
                readerThread = new HandlerThread("anyauto-headless");
                readerThread.start();
                readerHandler = new Handler(readerThread.getLooper());
            }
            ImageReader old = reader;
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
            reader.setOnImageAvailableListener(this::onFrame, readerHandler);
            int id = show(reader.getSurface(), w, h, d);
            if (old != null) old.close();
            return id;
        }
        return show(reader.getSurface(), w, h, d);
    }

    /** Reader thread: keeps the newest frame; saves it when the screen settles, or each second. */
    private void onFrame(ImageReader r) {
        Image img;
        try {
            img = r.acquireLatestImage();
        } catch (IllegalStateException closed) {
            return;
        }
        if (img == null) return;
        try {
            Image.Plane p = img.getPlanes()[0];
            int w = img.getWidth(), h = img.getHeight();
            int stride = p.getRowStride() / p.getPixelStride();
            if (frame == null || frame.getWidth() != stride || frame.getHeight() != h) {
                frame = Bitmap.createBitmap(stride, h, Bitmap.Config.ARGB_8888);
            }
            frame.copyPixelsFromBuffer(p.getBuffer());
            frame.setHasAlpha(false);
            if (stride != w) frame = Bitmap.createBitmap(frame, 0, 0, w, h);
        } finally {
            img.close();
        }
        readerHandler.removeCallbacks(saveFrame);
        if (SystemClock.uptimeMillis() - frameSaved > 1000) saveFrame();
        else readerHandler.postDelayed(saveFrame, 250);
    }

    private void saveFrame() {
        frameSaved = SystemClock.uptimeMillis();
        File tmp = new File(HEADLESS_PNG.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            frame.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (Exception e) {
            Log.w(TAG, "headless frame not saved", e);
            return;
        }
        tmp.renameTo(HEADLESS_PNG);
    }

    @Override
    public String lastError() {
        return lastError;
    }

    /**
     * Installs the APK at {@code path} the King Installer way: hands it to the system
     * installer ({@code com.google.android.packageinstaller}) as a {@code VIEW} intent
     * launched from this shell process, with {@code com.android.vending} as installer.
     * The installer app then creates its own {@link PackageInstaller} session, so dumpsys
     * records {@code packageSource=3}, {@code originatingPackageName=com.android.shell}
     * (the launching uid) and {@code initiatingPackageName=com.google.android.packageinstaller}
     * (the session owner) — a session created by this process directly would record
     * {@code initiatingPackageName=com.android.shell} and {@code originatingPackageName=null},
     * because {@code originatingUid == callingUid} is dropped by PackageInstallerService.
     * The user taps Install in the installer dialog; this returns as soon as the dialog
     * opens, so the app process is not killed by an uninstall first.
     */
    @Override
    public synchronized String installApk(String path) {
        File apk = new File(path);
        if (!apk.isFile()) {
            lastError = "install: no file " + path;
            return lastError;
        }
        try {
            android.content.pm.PackageInfo piInfo =
                    context.getPackageManager().getPackageArchiveInfo(path, 0);
            if (piInfo == null || piInfo.packageName == null) {
                lastError = "install: bad APK " + path;
                return lastError;
            }
            // Pia only accepts content:// URIs, and the shell source uid needs a grant
            // it can read: put the APK in Download and use its MediaStore entry.
            // Literal path: Environment.getExternalStorageDirectory() throws
            // "callingPackage does not match UID" in the Shizuku server context.
            File dest = new File("/sdcard/Download/anyautodex.apk");
            java.lang.Process cp = Runtime.getRuntime().exec(
                    new String[]{"cp", path, dest.getAbsolutePath()});
            if (cp.waitFor() != 0) {
                lastError = "install: cp to " + dest + " failed";
                return lastError;
            }
            long mediaId = mediaIdFor(dest);
            if (mediaId < 0) {
                lastError = "install: no MediaStore entry for " + dest;
                return lastError;
            }
            java.lang.Process start = Runtime.getRuntime().exec(new String[]{
                    "am", "start", "--grant-read-uri-permission",
                    "-a", "android.intent.action.VIEW",
                    "-d", "content://media/external/file/" + mediaId,
                    "-t", "application/vnd.android.package-archive",
                    "--es", "android.intent.extra.INSTALLER_PACKAGE_NAME", "com.android.vending",
                    "-n", "com.google.android.packageinstaller/com.android.packageinstaller.InstallStart"});
            String out = readAll(start.getInputStream());
            String err = readAll(start.getErrorStream());
            if (start.waitFor() != 0 || out.contains("Error") || out.contains("Exception")
                    || err.contains("Error") || err.contains("Exception")) {
                lastError = "install: am start: " + (out + err).trim();
                return lastError;
            }
            Log.i(TAG, "install: installer dialog opened for " + piInfo.packageName);
            return "ok: installer dialog opened, tap Install";
        } catch (Throwable t) {
            lastError = "install " + path + ": " + describe(t);
            Log.w(TAG, lastError, t);
            return lastError;
        }
    }

    private long mediaIdFor(File dest) {
        // MediaScanner usually indexes Download at once; poll briefly, then insert.
        for (int attempt = 0; attempt < 10; attempt++) {
            long id = queryMediaId(dest);
            if (id >= 0) return id;
            if (attempt == 5) insertMediaId(dest);
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return queryMediaId(dest);
    }

    private long queryMediaId(File dest) {
        // Through the shell: the Shizuku server context's calling package does not
        // match uid 2000, so ContentResolver queries throw SecurityException there.
        try {
            java.lang.Process p = Runtime.getRuntime().exec(new String[]{
                    "content", "query", "--uri", "content://media/external/file",
                    "--projection", "_id:_display_name",
                    "--where", "_display_name='" + dest.getName() + "'"});
            String out = readAll(p.getInputStream());
            p.waitFor();
            int idx = out.indexOf("_id=");
            if (idx >= 0) {
                int end = out.indexOf(',', idx);
                return Long.parseLong(out.substring(idx + 4, end < 0 ? out.length() : end).trim());
            }
        } catch (Throwable t) {
            Log.w(TAG, "install: MediaStore query: " + describe(t));
        }
        return -1;
    }

    private void insertMediaId(File dest) {
        try {
            // Same calling-package mismatch as the query: insert through the shell.
            java.lang.Process p = Runtime.getRuntime().exec(new String[]{
                    "content", "insert", "--uri", "content://media/external/file",
                    "--bind", "_data:" + dest.getAbsolutePath(),
                    "--bind", "_display_name:" + dest.getName(),
                    "--bind", "mime_type:application/vnd.android.package-archive"});
            readAll(p.getInputStream());
            p.waitFor();
        } catch (Throwable ignored) {
            // the poll after this retries the query anyway
        }
    }

    private static String readAll(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
        return sb.toString();
    }

    @Override
    public synchronized String info() {
        return "display " + displayId + (display == null ? "" : " " + width + "x" + height + "@" + dpi
                + " flags 0x" + Integer.toHexString(flags) + (stretched ? ", stretched" : "")) + ", Android " + Build.VERSION.SDK_INT
                + ", uid " + Process.myUid() + (phone == null ? "" : ", " + phone.describe());
    }

    private static String describe(Throwable t) {
        if (t instanceof InvocationTargetException && t.getCause() != null) t = t.getCause();
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }

    private static Context systemContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            if (thread == null) thread = at.getMethod("systemMain").invoke(null);
            return (Context) at.getMethod("getSystemContext").invoke(thread);
        } catch (Throwable t) {
            throw new IllegalStateException("no context for the shell service", t);
        }
    }

    /** Makes system-service calls name com.android.shell, the package of uid 2000. */
    private static final class ShellContext extends ContextWrapper {
        ShellContext(Context base) {
            super(base);
        }

        @Override
        public String getPackageName() {
            return SHELL;
        }

        @Override
        public String getOpPackageName() {
            return SHELL;
        }

        @Override
        public AttributionSource getAttributionSource() {
            return new AttributionSource.Builder(Process.myUid()).setPackageName(SHELL).build();
        }

        @Override
        public Context getApplicationContext() {
            return this;
        }
    }
}
