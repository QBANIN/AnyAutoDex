package pl.qbanin.anyautodex;

import android.graphics.Point;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.Log;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Samsung DeX without a computer (a port of ScrcpyDex's {@code DexActivator} and
 * {@code DisplayWatch} into the shell process, where the hidden Samsung APIs are ours).
 * <p>
 * The phone's Wi-Fi Display (Miracast) stack is pointed at itself: a hidden Samsung method on
 * the display service, {@code connectWifiDisplayWithConfig}, starts the system's RemoteDisplay,
 * which listens on 127.0.0.1:7236. This class then completes the WFD RTSP handshake (OPTIONS,
 * GET_PARAMETER advertising the HIDC input capabilities, SETUP, PLAY) so that system_server
 * believes a wireless DeX sink is connected and makes a DeX display, named {@link #DISPLAY_NAME}.
 * A display listener catches the display id as it appears; if the caller asked for a size, the
 * display is resized to it.
 * <p>
 * All Samsung- and hidden-API access is by reflection: this file must compile against the plain
 * SDK, where {@code android.os.ServiceManager}, {@code DisplayManagerGlobal} and the Samsung
 * classes are absent.
 */
public final class Dex {
    private static final String TAG = "AnyAuto.shell";

    public static final String OFF = "off";
    public static final String STARTING = "starting";
    public static final String ACTIVE = "active";
    public static final String STOPPED = "stopped";

    private static final int RTSP_PORT = 7236;
    private static final String DISPLAY_NAME = "AnyAutoDeX";
    private static final String DESKTOP_NAME = "Desktop";
    private static final String DUMMY_MAC = "00:11:22:33:44:55";
    private static final int MODE_WIRELESS_DEX = 2;
    private static final long HANDSHAKE_TIMEOUT_S = 15;

    // the display service binder proxy (IDisplayManager) and its two methods
    private final Object idm;
    private final java.lang.reflect.Method disconnectWifiDisplay;
    private java.lang.reflect.Method connectWifiDisplayWithConfig;
    // DisplayManagerGlobal, for the display listener and the display's size
    // DisplayManagerGlobal, for the display listener and the display's size
    private final Object dmg;
    // IWindowManager proxy, for setForcedDisplayDensityForUser on the "Desktop" display
    private Object wm;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private CountDownLatch playDone;
    private CountDownLatch displaySeen;

    private String state = OFF;
    private int displayId = -1;
    private int uiDisplayId = -1;
    private int rtpVideoPort, rtpAudioPort;
    // the size start() was asked for: advertised to the system in the RTSP handshake, so the
    // display it creates comes up at it (0 = none requested, keep the system's default)
    private int requestedW, requestedH;
    private Socket rtspSocket;
    private DexAudio audioPipe;
    private HandlerThread watchThread;
    private Object listenerProxy;

    public Dex() throws Exception {
        IBinder binder = (IBinder) serviceManagerGet("display");
        Class<?> stub = Class.forName("android.hardware.display.IDisplayManager$Stub");
        idm = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
        disconnectWifiDisplay = idm.getClass().getMethod("disconnectWifiDisplay");
        for (java.lang.reflect.Method m : idm.getClass().getMethods()) {
            if ("connectWifiDisplayWithConfig".equals(m.getName())) {
                connectWifiDisplayWithConfig = m;
                break;
            }
        }
        if (connectWifiDisplayWithConfig == null) {
            throw new NoSuchMethodException("connectWifiDisplayWithConfig: not a samsung dex build");
        }
        Class<?> dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal");
        dmg = dmgClass.getDeclaredMethod("getInstance").invoke(null);
        // IWindowManager, for forcing the "Desktop" display's density (see setDesktopDensity).
        try {
            Object windowBinder = serviceManagerGet("window");
            wm = Class.forName("android.view.IWindowManager$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, windowBinder);
        } catch (Throwable ignored) {
            wm = null; // no window service: the WFD display keeps its assumed density
        }
    }

    /**
     * Creates the DeX display and returns its display id. The phone's WFD client will stream the
     * display's video (H.264 over RTP) to the loopback port the caller bound; the caller's
     * decoder consumes it. Throws with a readable reason on failure: not a samsung device,
     * android too old, no dex api, one ui too old, rtsp port busy, the system did not open the
     * rtsp port, handshake timeout, display not found.
     */
    public synchronized int start(int width, int height, int dpi, int videoPort) throws Exception {
        if (state.equals(ACTIVE)) {
            if (videoPort == rtpVideoPort) return displayId; // same stream: nothing to do
            // the app rebound its video socket (a session it didn't stop survived here): the
            // WFD sender still streams to the old port, so tear the session down and
            // re-establish it advertising the new one
            stop();
        }
        if (state.equals(STARTING)) throw new IllegalStateException("dex is already starting");
        verifyDevice();
        state = STARTING;
        displayId = -1;
        uiDisplayId = -1;
        playDone = new CountDownLatch(1);
        displaySeen = new CountDownLatch(1);
        running.set(true);
        try {
            releaseResources(); // leftovers from an earlier attempt, if any
            waitPortFree(RTSP_PORT, 5000);
            requestedW = width > 0 && height > 0 ? width : 0;
            requestedH = width > 0 && height > 0 ? height : 0;
            rtpVideoPort = videoPort; // the app's decoder owns the socket
            rtpAudioPort = allocatePort();
            audioPipe = new DexAudio(rtpAudioPort); // decodes and plays the audio RTP
            startWatching();
            connectWifiDisplayWithConfig.invoke(idm, buildConfig(), buildCallback());
            rtspSocket = connectRtspLoopback(6000);
            if (rtspSocket == null) {
                throw new IllegalStateException("the system did not open rtsp port " + RTSP_PORT);
            }
            Thread rtsp = new Thread(this::rtspLoop, "AnyDex-rtsp");
            rtsp.setDaemon(true);
            rtsp.start();
            if (!playDone.await(HANDSHAKE_TIMEOUT_S, TimeUnit.SECONDS)) {
                throw new IllegalStateException("rtsp handshake timeout (" + HANDSHAKE_TIMEOUT_S + "s)");
            }
            displayId = waitForDisplay(HANDSHAKE_TIMEOUT_S);
            if (displayId == -1) {
                throw new IllegalStateException("dex display not found (" + HANDSHAKE_TIMEOUT_S + "s)");
            }
            applySize(displayId, width, height, dpi);
            state = ACTIVE;
            Log.i(TAG, "dex active, display " + displayId);
            return displayId;
        } catch (Throwable t) {
            releaseResources();
            running.set(false);
            state = STOPPED;
            displayId = -1;
            throw t;
        }
    }

    /** Ends the session: closes the sockets, releases the ports, disconnects the wifi display. */
    public synchronized void stop() {
        if (state.equals(OFF)) return;
        state = STOPPED;
        running.set(false);
        releaseResources();
        displayId = -1;
        uiDisplayId = -1;
        Log.i(TAG, "dex session stopped");
    }

    public synchronized String state() {
        return state;
    }

    public synchronized int displayId() {
        return displayId;
    }

    /** The "Desktop" display id (where the DeX desktop UI lives), -1 = not found yet. */
    public synchronized int uiDisplayId() {
        return uiDisplayId;
    }

    /** The "Desktop" display's logical size (width, height) in pixels, or {-1, -1} when unknown.
     *  The DeX desktop UI is rendered there, so touch must be scaled to this space, not to the
     *  configurable WFD size (dexW/dexH), which can differ from the desktop's app space. */
    public synchronized int[] uiDisplaySize() {
        return displaySize(uiDisplayId);
    }

    /** "left,top,right,bottom,W,H" of the top window on the Desktop display, or "" (PRIV-294). */
    public synchronized String dexWindowBounds() {
        int id = uiDisplayId;
        if (id < 0) return "";
        Object atm;
        try {
            atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
        } catch (Throwable t) {
            Log.w(TAG, "dex: dexWindowBounds: " + t.getMessage());
            return "";
        }
        // Every getTasks overload is tried, and a list without a usable bounds
        // (or with no task on this display) falls through to the next overload:
        // getDeclaredField on the subclass missed bounds (declared on TaskInfo),
        // and an exception here used to abort the whole scan (PRIV-296).
        for (java.lang.reflect.Method m : allMethods(atm.getClass())) {
            if (!"getTasks".equals(m.getName())) continue;
            Object result;
            try {
                result = m.invoke(atm, taskArgs(m.getParameterTypes(), id));
            } catch (Throwable t) {
                Log.d(TAG, "dex: dexWindowBounds getTasks: " + t.getMessage());
                continue;
            }
            if (!(result instanceof java.util.List)) continue;
            Object task = TaskFields.firstOnDisplay((java.util.List<?>) result, id);
            if (task == null) continue;
            android.graphics.Rect r = taskBounds(atm, TaskFields.intValue(task, "taskId", -1));
            if (r == null) {
                Object b = TaskFields.value(task, "bounds");
                if (b instanceof android.graphics.Rect) r = (android.graphics.Rect) b;
            }
            if (r == null) continue;
            int[] sz = displaySize(id);
            Log.i(TAG, "dex: window bounds " + r + " on display " + id);
            return r.left + "," + r.top + "," + r.right + "," + r.bottom + ","
                    + (sz[0] > 0 ? sz[0] : r.width()) + "," + (sz[1] > 0 ? sz[1] : r.height());
        }
        return "";
    }

    /** {@code IActivityTaskManager.getTaskBounds(taskId)}, or null when absent/failed. */
    private static android.graphics.Rect taskBounds(Object atm, int taskId) {
        if (taskId < 0) return null;
        for (java.lang.reflect.Method m : allMethods(atm.getClass())) {
            if (!"getTaskBounds".equals(m.getName())) continue;
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length != 1 || pt[0] != int.class) continue;
            try {
                Object r = m.invoke(atm, taskId);
                if (r instanceof android.graphics.Rect) return (android.graphics.Rect) r;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** getTasks arguments: first int is the task limit, the last int the display. */
    private static Object[] taskArgs(Class<?>[] pt, int id) {
        Object[] args = new Object[pt.length];
        for (int i = 0; i < pt.length; i++) {
            if (pt[i] == int.class) args[i] = i == 0 ? 1 : (i == pt.length - 1 ? id : 0);
            else if (pt[i] == boolean.class) args[i] = false;
            else args[i] = null;
        }
        return args;
    }

    /**
     * Snaps the top Desktop window to the slot for {@code ratio} / {@code side} (0 left, 1 right).
     * Mechanism (c) first: {@code ActivityTaskManager.resizeTask} / {@code IWindowManager.setTaskBounds}
     * by reflection. Falls back to (a): a synthetic caption swipe that only moves the window.
     * Returns "ok", "move-only", "fullscreen" or "error: ...".
     */
    public synchronized String snapWindow(String ratioKey, int side) {
        int id = uiDisplayId;
        int[] sz = uiDisplaySize();
        if (id < 0 || sz[0] <= 0) return "error: no desktop";
        String boundsText = dexWindowBounds();
        if (boundsText.isEmpty()) return "error: no window";
        String[] p = boundsText.split(",");
        if (p.length != 6) return "error: bad bounds";
        int l, t, r, b, w, h;
        try {
            l = Integer.parseInt(p[0]); t = Integer.parseInt(p[1]);
            r = Integer.parseInt(p[2]); b = Integer.parseInt(p[3]);
            w = Integer.parseInt(p[4]); h = Integer.parseInt(p[5]);
        } catch (NumberFormatException e) {
            return "error: bad bounds";
        }
        if (DexSnap.isFullscreen(l, t, r, b, w, h)) return "fullscreen";
        DexSnap.Ratio ratio = DexSnap.Ratio.fromKey(ratioKey);
        DexSnap.Side s = side == 1 ? DexSnap.Side.RIGHT : DexSnap.Side.LEFT;
        int[] slot = DexSnap.slotFor(w, h, ratio, s, t, b, false, l, r - l);
        android.graphics.Rect target = new android.graphics.Rect(slot[0], slot[1], slot[2], slot[3]);
        try {
            Object atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
            Object[] tasks = getTasks(atm, id);
            if (tasks != null && tasks.length > 0) {
                int taskId = intField(tasks[0], "taskId", -1);
                if (taskId >= 0) {
                    for (java.lang.reflect.Method m : allMethods(atm.getClass())) {
                        if (!"resizeTask".equals(m.getName())) continue;
                        if (!tryInvoke(m, atm, taskId, target)) continue;
                        Log.i(TAG, "dex: snap via resizeTask -> " + target);
                        return "ok";
                    }
                }
            }
        } catch (Throwable t2) {
            Log.w(TAG, "dex: snap resizeTask: " + t2.getMessage());
        }
        if (wm != null) {
            for (java.lang.reflect.Method m : allMethods(wm.getClass())) {
                if (!m.getName().startsWith("setTaskBounds")) continue;
                try {
                    int taskId = intField(getTasksSafe(id), "taskId", -1);
                    if (taskId < 0) break;
                    m.setAccessible(true);
                    if (tryInvoke(m, wm, taskId, target)) {
                        Log.i(TAG, "dex: snap via " + m.getName() + " -> " + target);
                        return "ok";
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        // Fallback (a): move only — drag the caption to the slot edge, width unchanged.
        int[] moveSlot = DexSnap.slotBounds(w, ratio, s, t, b, true, l, r - l);
        int fromX = l + (r - l) / 2, toX = moveSlot[0] + (moveSlot[2] - moveSlot[0]) / 2;
        int captionY = t + Math.min(40, Math.max(10, (b - t) / 4));
        try {
            Process proc = Runtime.getRuntime().exec(new String[]{"input", "-d", String.valueOf(id),
                    "swipe", String.valueOf(fromX), String.valueOf(captionY),
                    String.valueOf(toX), String.valueOf(captionY), "300"});
            int code = proc.waitFor();
            Log.i(TAG, "dex: snap move-only swipe " + fromX + "->" + toX + " exit " + code);
            return code == 0 ? "move-only" : "error: swipe " + code;
        } catch (Exception e) {
            return "error: swipe " + e.getMessage();
        }
    }

    /**
     * Clamps the top window so at least 48 dp stays on the display (spec §5: independent
     * of snapping). Mechanism (c) only; returns "clamped" or "" (already inside, or resize
     * unavailable — the window may still go off-screen on a move-only device).
     */
    public synchronized String clampWindowTop(int dpi) {
        int id = uiDisplayId;
        if (id < 0) return "";
        String text = dexWindowBounds();
        if (text.isEmpty()) return "";
        String[] p = text.split(",");
        if (p.length != 6) return "";
        try {
            int[] b = new int[6];
            for (int i = 0; i < 6; i++) b[i] = Integer.parseInt(p[i]);
            int[] c = DexSnap.clampWindow(b[0], b[1], b[2], b[3], b[4], b[5], dpi);
            if (c[0] == b[0] && c[1] == b[1]) return "";
            return tryResize(new android.graphics.Rect(c[0], c[1], c[2], c[3])) ? "clamped" : "";
        } catch (NumberFormatException e) {
            return "";
        }
    }

    private boolean tryResize(android.graphics.Rect target) {
        try {
            Object atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
            Object[] tasks = getTasks(atm, uiDisplayId);
            if (tasks == null || tasks.length == 0) return false;
            int taskId = intField(tasks[0], "taskId", -1);
            if (taskId < 0) return false;
            for (java.lang.reflect.Method m : allMethods(atm.getClass())) {
                if ("resizeTask".equals(m.getName()) && tryInvoke(m, atm, taskId, target)) return true;
            }
            if (wm != null) {
                for (java.lang.reflect.Method m : allMethods(wm.getClass())) {
                    if (m.getName().startsWith("setTaskBounds") && tryInvoke(m, wm, taskId, target)) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private Object[] getTasks(Object atm, int id) throws Exception {
        for (java.lang.reflect.Method m : allMethods(atm.getClass())) {
            if (!"getTasks".equals(m.getName())) continue;
            Object result;
            try {
                result = m.invoke(atm, taskArgs(m.getParameterTypes(), id));
            } catch (Throwable t) {
                Log.d(TAG, "dex: getTasks: " + t.getMessage());
                continue;
            }
            if (!(result instanceof java.util.List)) continue;
            // Only tasks on this display: callers take tasks[0] blindly, and an
            // overload without a display argument can return the phone's tasks.
            java.util.List<Object> onDisplay = new java.util.ArrayList<>();
            for (Object task : (java.util.List<?>) result) {
                if (task != null && TaskFields.intValue(task, "displayId", -1) == id) {
                    onDisplay.add(task);
                }
            }
            if (!onDisplay.isEmpty()) return onDisplay.toArray();
        }
        return null;
    }

    private Object getTasksSafe(int id) {
        try {
            Object atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
            Object[] t = getTasks(atm, id);
            return t != null && t.length > 0 ? t[0] : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Tries a (taskId, Rect) or (taskId, Rect, int/boolean) signature; true on first success. */
    private static boolean tryInvoke(java.lang.reflect.Method m, Object target, int taskId,
                                     android.graphics.Rect bounds) {
        Class<?>[] pt = m.getParameterTypes();
        if (pt.length < 2 || pt[0] != int.class || !android.graphics.Rect.class.isAssignableFrom(pt[1])) return false;
        Object[] args = new Object[pt.length];
        args[0] = taskId;
        args[1] = bounds;
        for (int i = 2; i < pt.length; i++) {
            if (pt[i] == int.class) args[i] = 0;
            else if (pt[i] == boolean.class) args[i] = false;
            else return false;
        }
        try {
            m.setAccessible(true);
            m.invoke(target, args);
            return true;
        } catch (Throwable t) {
            Log.d(TAG, "dex: " + m.getName() + " failed: " + t.getMessage());
            return false;
        }
    }

    private static int intField(Object o, String name, int def) {
        // taskId/displayId are declared on TaskInfo, not on the RunningTaskInfo
        // the binder returns, so this walks the superclass chain (TaskFields).
        return TaskFields.intValue(o, name, def);
    }

    /** The WFD display's logical size (width, height) in pixels, or {-1, -1} when unknown.
     *  This is what the stream actually carries: on One UI 7 the WFD display can stay at
     *  its 1920x1080 default even when the stream was asked for the configurable
     *  dexW/dexH (1280x800), so the fit inside the stream must use this, not Prefs. */
    public synchronized int[] streamDisplaySize() {
        return displaySize(displayId);
    }

    private int[] displaySize(int id) {
        if (id < 0) return new int[]{-1, -1};
        try {
            Object info = dmg.getClass().getMethod("getDisplayInfo", int.class).invoke(dmg, id);
            if (info == null) return new int[]{-1, -1};
            Class<?> cls = info.getClass();
            int w = displayField(cls, info, "logicalWidth", "mLogicalWidth", "width");
            int h = displayField(cls, info, "logicalHeight", "mLogicalHeight", "height");
            if (w <= 0 || h <= 0) return new int[]{-1, -1};
            return new int[]{w, h};
        } catch (Exception e) {
            return new int[]{-1, -1};
        }
    }

    // The DisplayInfo field name for a dimension varies across Android versions; try the known ones.
    private static int displayField(Class<?> cls, Object info, String... names) {
        for (String n : names) {
            try {
                java.lang.reflect.Field f = cls.getDeclaredField(n);
                f.setAccessible(true);
                Object v = f.get(info);
                if (v instanceof Integer) {
                    int i = (Integer) v;
                    if (i > 0) return i;
                }
            } catch (Exception ignored) {
            }
        }
        return -1;
    }

    /** Samsung, Android 11+ and the DeX APIs: the rest of the class assumes all of them. */
    private static void verifyDevice() throws Exception {
        String manufacturer = Build.MANUFACTURER;
        if (manufacturer == null || manufacturer.isEmpty()) {
            manufacturer = property("ro.product.manufacturer", "unknown");
        }
        if (!"samsung".equalsIgnoreCase(manufacturer)) {
            throw new IllegalStateException("not a samsung device ('" + manufacturer + "')");
        }
        if (Build.VERSION.SDK_INT < 30) {
            throw new IllegalStateException("android " + Build.VERSION.SDK_INT + " too old, need 11+");
        }
        try {
            Class.forName("android.hardware.display.SemWifiDisplayConfig$Builder");
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("no samsung dex api (one ui: "
                    + property("ro.build.version.oneui", "unknown") + ")");
        }
        int oneUi = oneUiMajor();
        if (oneUi > 0 && oneUi < 7) {
            throw new IllegalStateException("one ui " + oneUi + " too old, need 7+");
        }
    }

    private static int oneUiMajor() {
        String v = property("ro.build.version.oneui", "");
        int n = 0;
        for (char c : v.toCharArray()) {
            if (c < '0' || c > '9') break;
            n = n * 10 + (c - '0');
        }
        return v.isEmpty() ? 0 : n;
    }

    private static String property(String key, String def) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            return (String) sp.getMethod("get", String.class, String.class).invoke(null, key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    private static Object serviceManagerGet(String name) throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder binder = (IBinder) sm.getMethod("getService", String.class).invoke(null, name);
        if (binder == null) {
            throw new IllegalStateException("service " + name + " not available");
        }
        return binder;
    }

    /** Closes everything the session holds; safe to call more than once. */
    private void releaseResources() {
        closeQuietly(rtspSocket);
        rtspSocket = null;
        closeQuietly(audioPipe);
        audioPipe = null;
        if (watchThread != null) {
            unregisterListener();
            listenerProxy = null;
            watchThread.quitSafely();
            watchThread = null;
        }
        try {
            disconnectWifiDisplay.invoke(idm);
        } catch (Throwable t) {
            Log.w(TAG, "dex: disconnectWifiDisplay: " + t.getMessage());
        }
    }

    private void closeQuietly(Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }

    // As soon as the os releases the port, return; after the timeout, say so clearly.
    private static void waitPortFree(int port, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try (ServerSocket ss = new ServerSocket(port, 1, InetAddress.getByName("127.0.0.1"))) {
                return;
            } catch (Exception e) {
                Thread.sleep(100);
            }
        }
        throw new IllegalStateException("rtsp port " + port + " still busy after " + timeoutMs + "ms");
    }

    private static int allocatePort() throws IOException {
        try (DatagramSocket ds = new DatagramSocket(0)) {
            return ds.getLocalPort();
        }
    }

    private static Object buildConfig() throws Exception {
        Class<?> builderClass = Class.forName("android.hardware.display.SemWifiDisplayConfig$Builder");
        Object builder = builderClass.getDeclaredConstructor().newInstance();
        builderClass.getMethod("setApConnection", String.class, String.class, String.class, String.class)
                .invoke(builder, "127.0.0.1", String.valueOf(RTSP_PORT), DISPLAY_NAME, DUMMY_MAC);
        builderClass.getMethod("setMode", int.class).invoke(builder, MODE_WIRELESS_DEX);
        return builderClass.getMethod("build").invoke(builder);
    }

    // The system reports the connection result through this proxy; it never crosses ipc.
    private static Object buildCallback() throws Exception {
        Class<?> iface = Class.forName("android.hardware.display.IWifiDisplayConnectionCallback");
        return Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, (proxy, method, args) -> {
            String name = method.getName();
            if ("onSuccess".equals(name)) {
                Log.i(TAG, "dex: wifi display connection accepted by system_server");
            } else if ("onFailure".equals(name)) {
                int reason = args != null && args.length > 0 ? (Integer) args[0] : -1;
                Log.e(TAG, "dex: wifi display connection failed, reason " + reason);
            }
            return null;
        });
    }

    private Socket connectRtspLoopback(int timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try {
                Socket socket = new Socket("127.0.0.1", RTSP_PORT);
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(35000); // the handshake never waits longer than this
                return socket;
            } catch (Exception e) {
                try {
                    Thread.sleep(150);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
        }
        return null;
    }

    // WFD RTSP: the phone's RemoteDisplay sends the requests (OPTIONS, GET_PARAMETER,
    // SET_PARAMETER) and answers ours (SETUP, PLAY); we answer with our capabilities, which
    // include the HIDC input list, so the DeX display accepts touch and gestures.
    private void rtspLoop() {
        try {
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(rtspSocket.getInputStream(), StandardCharsets.US_ASCII));
            OutputStream out = rtspSocket.getOutputStream();

            String presentationUrl = "rtsp://127.0.0.1/wfd1.0/streamid=0";
            String sessionId = null;
            AtomicInteger clientCSeq = new AtomicInteger(1);

            while (running.get()) {
                String firstLine = in.readLine();
                if (firstLine == null) {
                    if (running.get()) {
                        // The system tore the WFD session down (e.g. the video was never consumed
                        // and its send retries ran out). Mark it stopped so a fresh start doesn't
                        // hit the stale "active" and silently return the dead display id.
                        Log.w(TAG, "dex rtsp: host closed the session; stopped");
                        synchronized (this) {
                            running.set(false);
                            state = STOPPED;
                            displayId = -1;
                        }
                        releaseResources();
                    } else {
                        Log.w(TAG, "dex rtsp: socket closed by host");
                    }
                    break;
                }
                if (firstLine.trim().isEmpty()) continue;

                Log.d(TAG, "dex rtsp << " + firstLine);
                String cseq = "1";
                int contentLength = 0;
                String sessionHeader = null;

                String line;
                while ((line = in.readLine()) != null && !line.isEmpty()) {
                    String lower = line.toLowerCase();
                    if (lower.startsWith("cseq:")) {
                        cseq = line.substring(5).trim();
                    } else if (lower.startsWith("content-length:")) {
                        contentLength = Integer.parseInt(line.substring(15).trim());
                    } else if (lower.startsWith("session:")) {
                        sessionHeader = line.substring(8).trim();
                        if (sessionHeader.contains(";")) {
                            sessionHeader = sessionHeader.substring(0, sessionHeader.indexOf(";")).trim();
                        }
                    }
                }

                String body = "";
                if (contentLength > 0) {
                    char[] buf = new char[contentLength];
                    int read = 0;
                    while (read < contentLength) {
                        int r = in.read(buf, read, contentLength - read);
                        if (r < 0) break;
                        read += r;
                    }
                    body = new String(buf, 0, read);
                }

                if (firstLine.startsWith("OPTIONS")) {
                    sendRtsp(out, "RTSP/1.0 200 OK\r\n"
                            + "CSeq: " + cseq + "\r\n"
                            + "Public: org.wfa.wfd1.0, GET_PARAMETER, SET_PARAMETER\r\n\r\n");
                    sendRtsp(out, "OPTIONS * RTSP/1.0\r\n"
                            + "CSeq: " + clientCSeq.getAndIncrement() + "\r\n"
                            + "Require: org.wfa.wfd1.0\r\n\r\n");

                } else if (firstLine.startsWith("GET_PARAMETER")) {
                    Log.d(TAG, "dex rtsp GET_PARAMETER body: " + body);
                    if (body.contains("wfd_video_formats")) {
                        // The system creates the DeX display at the resolution it picks from
                        // the wfd_video_formats masks (CEA/VESA/HH bitmaps), not from the
                        // max-hres/max-vres tail: with all masks set it picks 1920x1080.
                        // Advertise only the requested resolution's bits, so it has no
                        // choice. No setDisplaySize exists on One UI 7, so this is how the
                        // size reaches the display; applySize() is only a fallback.
                        String res = (requestedW > 0 && requestedH > 0)
                                ? hex4(requestedW) + " " + hex4(requestedH) : "0780 0438";
                        int[] masks = (requestedW > 0 && requestedH > 0)
                                ? resolutionMasks(requestedW, requestedH) : null;
                        String cea = masks != null ? hex8(masks[0]) : "0001bdeb";
                        String vesa = masks != null ? hex8(masks[1]) : "1fffffff";
                        String hh = masks != null ? hex8(masks[2]) : "00003fff";
                        Log.d(TAG, "dex rtsp advertising " + res + " masks " + cea + " " + vesa
                                + " " + hh + " (requested " + requestedW + "x" + requestedH + ")");
                        String m3Body = "wfd_client_rtp_ports: RTP/AVP/UDP;unicast " + rtpVideoPort + " 0 mode=play\r\n"
                                + "wfd_audio_codecs: LPCM 00000003 00, AAC 0000000f 00\r\n"
                                + "wfd_video_formats: 40 00 01 10 " + cea + " " + vesa + " " + hh
                                + " 10 0000 001f 11 " + res + ", 02 10 " + cea + " " + vesa + " "
                                + (masks != null ? hex8(masks[2]) : "00000fff")
                                + " 10 0000 001f 11 " + res + "\r\n"
                                + "wfd_content_protection: none\r\n"
                                + "wfd_uibc_capability: input_category_list=HIDC;hidc_cap_list=Keyboard/USB, Mouse/USB, MultiTouch/USB, Gesture/USB, RemoteControl/USB;port=none\r\n";
                        byte[] bodyBytes = m3Body.getBytes(StandardCharsets.US_ASCII);
                        sendRtsp(out, "RTSP/1.0 200 OK\r\n"
                                + "CSeq: " + cseq + "\r\n"
                                + "Content-Type: text/parameters\r\n"
                                + "Content-Length: " + bodyBytes.length + "\r\n\r\n"
                                + m3Body);
                    } else {
                        sendRtsp(out, "RTSP/1.0 200 OK\r\n"
                                + "CSeq: " + cseq + "\r\n\r\n");
                    }

                } else if (firstLine.startsWith("SET_PARAMETER")) {
                    for (String bLine : body.split("\r?\n")) {
                        if (bLine.startsWith("wfd_presentation_URL:")) {
                            String[] parts = bLine.substring(21).trim().split("\\s+");
                            if (parts.length > 0 && parts[0].startsWith("rtsp://")) {
                                presentationUrl = parts[0];
                            }
                        }
                    }
                    sendRtsp(out, "RTSP/1.0 200 OK\r\n"
                            + "CSeq: " + cseq + "\r\n\r\n");
                    if (body.contains("wfd_trigger_method: SETUP")) {
                        sendRtsp(out, "SETUP " + presentationUrl + " RTSP/1.0\r\n"
                                + "CSeq: " + clientCSeq.getAndIncrement() + "\r\n"
                                + "Transport: RTP/AVP/UDP;unicast;client_port=" + rtpVideoPort + "-" + rtpAudioPort + "\r\n\r\n");
                    }

                } else if (firstLine.startsWith("RTSP/1.0 200 OK")) {
                    if (sessionHeader != null && sessionId == null) {
                        sessionId = sessionHeader;
                        sendRtsp(out, "PLAY " + presentationUrl + " RTSP/1.0\r\n"
                                + "CSeq: " + clientCSeq.getAndIncrement() + "\r\n"
                                + "Session: " + sessionId + "\r\n\r\n");
                    } else if (sessionId != null) {
                        Log.i(TAG, "dex rtsp: play accepted, handshake complete");
                        playDone.countDown();
                    }
                }
            }
        } catch (Exception e) {
            if (running.get()) {
                Log.e(TAG, "dex rtsp: " + e.getMessage(), e);
            }
        }
    }

    private static void sendRtsp(OutputStream out, String msg) throws IOException {
        out.write(msg.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    // The DeX display is caught as it appears (display listener) or by polling the display ids.
    private void startWatching() {
        checkExisting(); // seed the caches, but always register the listener below:
        // returning here left a session whose WFD display was already present
        // without one, so a later "Desktop" appearance was never caught (PRIV-114)
        if (watchThread != null) return;
        watchThread = new HandlerThread("AnyDex-watch");
        watchThread.start();
        Handler handler = new Handler(watchThread.getLooper());
        try {
            Class<?> listenerClass = Class.forName("android.hardware.display.DisplayManager$DisplayListener");
            listenerProxy = Proxy.newProxyInstance(listenerClass.getClassLoader(),
                    new Class<?>[]{listenerClass}, (proxy, method, args) -> {
                        if (args != null && "onDisplayRemoved".equals(method.getName())) {
                            forgetDisplay((Integer) args[0]);
                        } else if (("onDisplayAdded".equals(method.getName())
                                || "onDisplayChanged".equals(method.getName()))
                                && args != null) {
                            inspect((Integer) args[0]);
                        }
                        return null;
                    });
            Class<?> c = dmg.getClass();
            try {
                c.getMethod("registerDisplayListener", listenerClass, Handler.class, long.class, String.class)
                        .invoke(dmg, listenerProxy, handler, 7L, "pl.qbanin.anyautodex");
            } catch (NoSuchMethodException e1) {
                try {
                    c.getMethod("registerDisplayListener", listenerClass, Handler.class, long.class)
                            .invoke(dmg, listenerProxy, handler, 7L);
                } catch (NoSuchMethodException e2) {
                    c.getMethod("registerDisplayListener", listenerClass, Handler.class)
                            .invoke(dmg, listenerProxy, handler);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "dex: display listener: " + e.getMessage() + " (falling back to polling)");
        }
    }

    private void unregisterListener() {
        if (listenerProxy == null) return;
        try {
            Class<?> listenerClass = Class.forName("android.hardware.display.DisplayManager$DisplayListener");
            dmg.getClass().getMethod("unregisterDisplayListener", listenerClass).invoke(dmg, listenerProxy);
        } catch (Throwable ignored) {
        }
    }

    // Scan every display, not just up to the first match: the WFD pipe
    // (inspect() == true) may precede the "Desktop" display in getDisplayIds,
    // and returning there would leave uiDisplayId unset (touch then falls back
    // to the window-less WFD pipe and the stream size instead of 1600x900).
    private boolean checkExisting() {
        boolean found = false;
        try {
            int[] ids = (int[]) dmg.getClass().getMethod("getDisplayIds").invoke(dmg);
            if (ids != null) {
                for (int id : ids) {
                    if (inspect(id, ids)) found = true;
                }
                // A recreated "Desktop"/WFD display has a new id: drop cached
                // ids that vanished, or the stale one wins every tap (PRIV-114).
                pruneCache(ids);
            }
        } catch (Exception e) {
            Log.w(TAG, "dex: getDisplayIds: " + e.getMessage());
        }
        return found;
    }

    private synchronized void pruneCache(int[] liveIds) {
        int ui = DexDisplayCache.live(uiDisplayId, liveIds);
        if (ui != uiDisplayId) {
            Log.i(TAG, "dex: cached desktop display " + uiDisplayId + " gone, cleared");
            uiDisplayId = ui;
        }
        int stream = DexDisplayCache.live(displayId, liveIds);
        if (stream != displayId) {
            Log.i(TAG, "dex: cached WFD display " + displayId + " gone, cleared");
            displayId = stream;
        }
    }

    private synchronized void forgetDisplay(int id) {
        uiDisplayId = DexDisplayCache.onRemoved(uiDisplayId, id);
        displayId = DexDisplayCache.onRemoved(displayId, id);
    }

    /** Re-scan for the WFD and "Desktop" displays (e.g. before routing input to one). */
    public synchronized void refreshDisplays() {
        int before = uiDisplayId;
        checkExisting();
        if (uiDisplayId != before) {
            Log.i(TAG, "dex: desktop display " + before + " -> " + uiDisplayId + " on refresh");
        }
    }

    private synchronized boolean inspect(int id) {
        return inspect(id, null);
    }

    // {@code liveIds} is the scan's list: when a scan meets two "Desktop"
    // displays (old and new coexisting) the first live one wins instead of
    // the last in getDisplayIds order (PRIV-117). A single-id listener call
    // passes null and always takes the new display.
    private synchronized boolean inspect(int id, int[] liveIds) {
        try {
            Object info = dmg.getClass().getMethod("getDisplayInfo", int.class).invoke(dmg, id);
            if (info == null) return false;
            Class<?> cls = info.getClass();
            java.lang.reflect.Field name = cls.getDeclaredField("name");
            name.setAccessible(true);
            String n = (String) name.get(info);
            if (DISPLAY_NAME.equals(n)) {
                displayId = id;
                Log.i(TAG, "dex display " + id + " appeared");
                displaySeen.countDown();
                return true;
            }
            // the DeX desktop UI lives on system_server's "Desktop" display, not on the WFD
            // video pipe (DISPLAY_NAME), which hosts no windows and drops the touch events
            if (DESKTOP_NAME.equals(n) || desktopUniqueId(cls, info)) {
                int picked = DexDisplayCache.desktop(uiDisplayId, id, liveIds);
                if (picked != uiDisplayId) {
                    uiDisplayId = picked;
                    Log.i(TAG, "dex desktop display " + id + " (" + n + ")");
                }
            }
            return false;
        } catch (Exception ignored) {
            return false;
        }
    }

    // The "Desktop" display's uniqueId is "virtual:android,1000,Desktop,<n>" (locale-proof).
    private static boolean desktopUniqueId(Class<?> cls, Object info) {
        try {
            java.lang.reflect.Field f = cls.getDeclaredField("uniqueId");
            f.setAccessible(true);
            Object u = f.get(info);
            return u != null && u.toString().startsWith("virtual:android,1000,Desktop");
        } catch (Exception ignored) {
            return false;
        }
    }

    private int waitForDisplay(long seconds) throws InterruptedException {
        long deadline = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            if (displayId != -1) return displayId;
            checkExisting();
            displaySeen.await(200, TimeUnit.MILLISECONDS);
        }
        return displayId;
    }

    // Eight-digit, zero-padded, lower-case hex, as the WFD masks want it.
    private static String hex8(int v) {
        String s = Integer.toHexString(v);
        return "00000000".substring(Math.min(8, s.length())) + s;
    }

    // WFD resolution tables: {width, height, first bit, second bit} for the resolution
    // (bit -1 = no such entry; the two columns are just two mask bits belonging to it,
    // not necessarily a p30/p60 pair). The system picks a resolution from the CEA,
    // VESA and HH masks, so a requested size outside all three tables gets null and
    // the caller advertises every mask.
    private static final int[][] RES_CEA = {
            {640, 480, 0, -1}, {720, 480, -1, 1}, {720, 480, -1, 2}, {720, 576, 3, -1},
            {720, 576, -1, 4}, {1280, 720, 5, 6}, {1920, 1080, 7, 8}, {1920, 1080, -1, 9},
            {1280, 720, 10, -1}, {1280, 720, 11, -1}, {1920, 1080, 12, -1}, {1920, 1080, 13, -1},
            {1920, 1080, -1, 14}, {1280, 720, 15, -1}, {1920, 1080, 16, -1},
    };
    private static final int[][] RES_VESA = {
            {800, 600, 0, 1}, {1024, 768, 2, 3}, {1152, 864, 4, 5}, {1280, 768, 6, 7},
            {1280, 800, 8, 9}, {1360, 768, 10, 11}, {1366, 768, 12, 13}, {1280, 1024, 14, 15},
            {1440, 1050, 16, 17}, {1440, 900, 18, 19}, {1600, 900, 20, 21}, {1600, 1200, 22, 23},
            {1680, 1024, 24, 25}, {1680, 1050, 26, 27}, {1920, 1200, 28, -1},
    };
    private static final int[][] RES_HH = {
            {800, 480, 0, 1}, {854, 480, 2, 3}, {864, 480, 4, 5}, {640, 360, 6, 7},
            {960, 540, 8, 9}, {848, 480, 10, 11},
    };

    // {CEA mask, VESA mask, HH mask} with only the requested resolution's bits set, or
    // null when the size is in none of the WFD tables.
    private static int[] resolutionMasks(int w, int h) {
        for (int t = 0; t < 3; t++) {
            int[][] table = t == 0 ? RES_CEA : t == 1 ? RES_VESA : RES_HH;
            for (int[] r : table) {
                if (r[0] == w && r[1] == h) {
                    int[] masks = new int[3];
                    if (r[2] >= 0) masks[t] |= 1 << r[2];
                    if (r[3] >= 0) masks[t] |= 1 << r[3];
                    return masks;
                }
            }
        }
        return null;
    }

    // Four-digit, zero-padded, lower-case hex, as the WFD format string wants it.
    private static String hex4(int v) {
        String s = Integer.toHexString(v);
        return "0000".substring(Math.min(4, s.length())) + s;
    }

    // The DeX display comes up at its own size; put the requested one on it, if any.
    // setDisplaySize is a hidden Samsung method and its signature changed on One UI 7
    // (Android 15): the old (int, Point) lookup on DisplayManagerGlobal throws
    // NoSuchMethodException there, leaving the display at the 1920x1080 default. So probe
    // both DisplayManagerGlobal and the IDisplayManager proxy for any setDisplaySize*
    // method (public or declared) and adapt the arguments to its parameter types instead
    // of betting on one signature; first one that runs wins, best effort as before.
    private void applySize(int id, int w, int h, int d) {
        if (w > 0 && h > 0) {
            tryDisplayMethod(new Object[]{dmg, idm}, id, new int[]{w, h, d, 0}, "setDisplaySize");
            logDisplaySize(id, w, h);
        }
        if (d > 0) {
            // Older One UI: density on the WFD display itself. On One UI 7 / Android 15
            // neither setDisplaySize nor setDisplayDensity exists any more: the WFD
            // display's density is assumed from its height, and the DeX UI actually
            // renders on the "Desktop" virtual display at a fixed 160 dpi. Force the
            // requested density there, or the DPI setting changes nothing at all.
            tryDisplayMethod(new Object[]{dmg, idm}, id, new int[]{d, 0, 0, 0}, "setDisplayDensity");
            setDesktopDensity(d);
            logDensity(id, d);
        }
    }

    // Forces the "Desktop" display's density through IWindowManager, waiting briefly for
    // the display to be discovered (startWatching finds it independently of the WFD one).
    private void setDesktopDensity(int d) {
        if (wm == null) return;
        long deadline = System.currentTimeMillis() + 3000;
        while (uiDisplayId < 0 && System.currentTimeMillis() < deadline) {
            checkExisting();
            if (uiDisplayId < 0) {
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
        if (uiDisplayId < 0) {
            Log.w(TAG, "dex: desktop display not found, density " + d + " not applied");
            return;
        }
        try {
            int[] args = DexDisplayDensity.forcedDensityArgs(uiDisplayId, d);
            wm.getClass().getMethod("setForcedDisplayDensityForUser", int.class, int.class, int.class)
                    .invoke(wm, args[0], args[1], args[2]);
            Log.i(TAG, "dex: forced desktop display " + uiDisplayId + " density to " + d);
        } catch (Throwable t) {
            Log.w(TAG, "dex: setForcedDisplayDensityForUser: " + t.getMessage());
        }
    }

    // Read back what both displays actually got, so a wrong guess shows in logcat:
    // requested vs logicalDensityDpi of the WFD display and of the "Desktop" display.
    private void logDensity(int id, int d) {
        int wfd = displayDensity(id);
        if (wfd > 0) {
            Log.i(TAG, "dex: display " + id + " density " + wfd + " (requested " + d
                    + "; WFD density is assumed from height when no setDisplayDensity exists)");
        }
        if (uiDisplayId >= 0) {
            int desktop = displayDensity(uiDisplayId);
            if (desktop > 0) {
                Log.i(TAG, "dex: desktop display " + uiDisplayId + " density " + desktop
                        + " (requested " + d + ")");
            }
        }
    }

    private int displayDensity(int id) {
        try {
            Object info = dmg.getClass().getMethod("getDisplayInfo", int.class).invoke(dmg, id);
            if (info == null) return -1;
            return displayField(info.getClass(), info, "logicalDensityDpi", "densityDpi", "mDensityDpi");
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static final java.util.Map<Class<?>, java.lang.reflect.Method[]> ALL_METHODS =
            java.util.Collections.synchronizedMap(new java.util.HashMap<>());

    private static java.lang.reflect.Method[] allMethods(Class<?> cls) {
        java.lang.reflect.Method[] cached = ALL_METHODS.get(cls);
        if (cached != null) return cached;
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        java.util.List<java.lang.reflect.Method> out = new java.util.ArrayList<>();
        for (java.lang.reflect.Method m : java.util.stream.Stream.concat(
                java.util.Arrays.stream(cls.getMethods()), java.util.Arrays.stream(cls.getDeclaredMethods())).toList()) {
            if (seen.add(m.getName() + java.util.Arrays.toString(m.getParameterTypes()))) out.add(m);
        }
        java.lang.reflect.Method[] built = out.toArray(new java.lang.reflect.Method[0]);
        ALL_METHODS.put(cls, built);
        return built;
    }
    // other parameters are ints (filled in order from intValues) or a Point (filled with
    // w/h taken from intValues[0]/intValues[1]); returns true on the first successful call.
    private static boolean tryDisplayMethod(Object[] targets, int id, int[] intValues, String name) {
        Throwable last = null;
        for (Object target : targets) {
            if (target == null) continue;
            for (java.lang.reflect.Method m : allMethods(target.getClass())) {
                if (!m.getName().startsWith(name)) continue;
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 0 || pt[0] != int.class) continue;
                Object[] args = new Object[pt.length];
                args[0] = id;
                // With a Point parameter the size already travels in the Point, so any
                // ints left are density/flags, not width/height.
                boolean hasPoint = java.util.Arrays.asList(pt).contains(Point.class);
                int intSlot = hasPoint ? 2 : 0;
                boolean usable = true;
                for (int i = 1; i < pt.length; i++) {
                    if (pt[i] == int.class) {
                        args[i] = intSlot < intValues.length ? intValues[intSlot] : 0;
                        intSlot++;
                    } else if (pt[i] == Point.class) {
                        if (intValues.length < 2) { usable = false; break; }
                        args[i] = new Point(intValues[0], intValues[1]);
                    } else {
                        usable = false;
                        break;
                    }
                }
                if (!usable) continue;
                try {
                    m.setAccessible(true);
                    m.invoke(target, args);
                    return true;
                } catch (java.lang.reflect.InvocationTargetException e) {
                    last = e.getCause();
                } catch (Throwable t) {
                    last = t;
                }
            }
        }
        Log.w(TAG, "dex: " + name + ": " + (last != null ? last.getMessage() : "no matching method"));
        return false;
    }


    // Read back what the display actually got, so a wrong guess shows in logcat instead
    // of only the missing method: requested vs logical size of the display.
    private void logDisplaySize(int id, int w, int h) {
        try {
            Object info = dmg.getClass().getMethod("getDisplayInfo", int.class).invoke(dmg, id);
            if (info == null) return;
            int lw = displayField(info.getClass(), info, "logicalWidth", "mLogicalWidth", "width");
            int lh = displayField(info.getClass(), info, "logicalHeight", "mLogicalHeight", "height");
            if (lw > 0 && lh > 0) {
                Log.i(TAG, "dex: display " + id + " logical size " + lw + "x" + lh
                        + " (requested " + w + "x" + h + ")");
            }
        } catch (Throwable ignored) {
        }
    }
}
