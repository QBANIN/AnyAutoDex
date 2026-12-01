package com.mag.anyauto;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The Samsung DeX session as seen from this process. The service says off/starting/active
 * (IDisplayService.dexState); this adds what only a process can observe: the 20 s start timeout
 * and the spec's error states (docs/ui-dex-mode.md §5). Ephemeral: a restarted process re-reads
 * the service and doesn't apply its own timeout to a session it didn't start.
 */
public final class DexSession {
    public static final int OFF = 0, STARTING = 1, ACTIVE = 2, ERROR = 3;

    // ERROR reasons
    public static final int ERR_NO_SHIZUKU = 1, ERR_SHIZUKU_NOT_ALLOWED = 2, ERR_DEX_UNSUPPORTED = 3,
            ERR_TIMEOUT = 4, ERR_STREAM_FAILED = 5;

    private static final long START_TIMEOUT_MS = 20_000;
    private static final DexSession INSTANCE = new DexSession();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();

    private int state = OFF;
    private int errorReason;
    private long startedAt; // 0 = not started from this process: no timeout of its own
    // the socket the DeX display's video (WFD stream) flows to; the car's decoder takes it once
    private DatagramSocket videoSocket;

    private DexSession() {
    }

    public static DexSession get() {
        return INSTANCE;
    }

    /** Samsung, Android 11+ and the DeX display APIs; the service re-checks One UI at start. */
    public static boolean dexSupported() {
        if (!"samsung".equalsIgnoreCase(Build.MANUFACTURER) || Build.VERSION.SDK_INT < 30) return false;
        try {
            Class.forName("android.hardware.display.SemWifiDisplayConfig$Builder");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** "Enable DeX" opens Samsung's settings; false when it can't be opened (the action is hidden). */
    public static boolean dexSettingsOpenable(Context c) {
        return c.getPackageManager().getLaunchIntentForPackage("com.sec.android.app.settings") != null;
    }

    /** The session card's status text (spec §5). */
    public static String label(int state, int reason) {
        switch (state) {
            case OFF:
                return "DeX off";
            case STARTING:
                return "Starting DeX…";
            case ACTIVE:
                return "DeX running";
            default:
                switch (reason) {
                    case ERR_NO_SHIZUKU:
                        return "Shizuku isn't running";
                    case ERR_SHIZUKU_NOT_ALLOWED:
                        return "Allow AnyAuto in Shizuku";
                    case ERR_DEX_UNSUPPORTED:
                        return "This phone has no Samsung DeX";
                    case ERR_TIMEOUT:
                        return "DeX didn't start (20 s)";
                    default:
                        return "DeX video stream failed";
                }
        }
    }

    /** The session card's fixing action, or null (none: OFF/STARTING/ACTIVE, unsupported without settings). */
    public static String actionLabel(int state, int reason) {
        if (state != ERROR) return null;
        switch (reason) {
            case ERR_NO_SHIZUKU:
            case ERR_SHIZUKU_NOT_ALLOWED:
                return "Open Shizuku";
            case ERR_DEX_UNSUPPORTED:
                return "Enable DeX";
            default:
                return "Retry";
        }
    }

    public void addListener(Runnable r) {
        if (!listeners.contains(r)) listeners.add(r);
    }

    public void removeListener(Runnable r) {
        listeners.remove(r);
    }

    public synchronized int state() {
        return state;
    }

    public synchronized int errorReason() {
        return errorReason;
    }

    /** The segments are disabled while the session is moving (STARTING). */
    public synchronized boolean busy() {
        return state == STARTING;
    }

    /**
     * Starts (or restarts) the session with the saved options, on a background thread. The result
     * lands in state(): STARTING first, then ACTIVE, or an ERROR with a reason.
     */
    public void start(Context c) {
        new Thread(() -> startNow(c), "anyauto-dex").start();
    }

    /** Restarts the session so new resolution/dpi take effect (the service reads them at start). */
    public void restart(Context c) {
        new Thread(() -> {
            IDisplayService s = Shell.service();
            if (s != null) {
                try {
                    s.stopDeX();
                } catch (Exception ignored) {
                }
            }
            startNow(c);
        }, "anyauto-dex-restart").start();
    }

    /** One start attempt. Runs on a background thread. */
    private void startNow(Context c) {
        Shell.State st = Shell.state();
        if (st == Shell.State.NO_PERMISSION) {
            set(ERROR, ERR_SHIZUKU_NOT_ALLOWED);
            return;
        }
        if (st != Shell.State.READY) {
            set(ERROR, ERR_NO_SHIZUKU);
            return;
        }
        IDisplayService s = Shell.service();
        if (s == null) {
            set(ERROR, ERR_NO_SHIZUKU);
            return;
        }
        try {
            if (videoSocket != null) videoSocket.close();
            videoSocket = new DatagramSocket(0, InetAddress.getLoopbackAddress());
            videoSocket.setReceiveBufferSize(1 << 20);
            int id = s.startDeX(Prefs.dexW(c), Prefs.dexH(c), Prefs.dexDpi(c), videoSocket.getLocalPort());
            if (id < 0) {
                videoSocket.close();
                videoSocket = null;
                set(ERROR, mapError(s.lastError()));
            } else {
                startedAt = System.currentTimeMillis();
                set(STARTING, 0);
                poll();
            }
        } catch (Exception e) {
            set(ERROR, ERR_STREAM_FAILED);
        }
    }

    /** Stops the session and reports OFF. Called when the mode goes back to apps. */
    public void stop() {
        new Thread(() -> {
            IDisplayService s = Shell.service();
            if (s != null) {
                try {
                    s.stopDeX();
                } catch (Exception ignored) {
                }
            }
            if (videoSocket != null) {
                videoSocket.close();
                videoSocket = null;
            }
            startedAt = 0;
            main.removeCallbacks(pollTask);
            set(OFF, 0);
        }, "anyauto-dex-stop").start();
    }


    /** The socket the DeX display's video flows to; the car's decoder takes it once (or null). */
    public synchronized DatagramSocket takeVideoSocket() {
        DatagramSocket s = videoSocket;
        videoSocket = null;
        return s;
    }
    /**
     * Re-reads the service (the state is ephemeral, and the car process may have started the
     * session). Safe from any thread; the service call runs on one.
     */
    public void sync() {
        new Thread(() -> {
            if (state == ERROR) return;
            IDisplayService s = Shell.service();
            if (s == null) return;
            String st;
            try {
                st = s.dexState();
            } catch (Exception e) {
                return;
            }
            switch (st == null ? "" : st) {
                case "active":
                    set(ACTIVE, 0);
                    break;
                case "starting":
                    if (state != STARTING) set(STARTING, 0);
                    if (startedAt > 0 && System.currentTimeMillis() - startedAt > START_TIMEOUT_MS) {
                        startedAt = 0;
                        set(ERROR, ERR_TIMEOUT);
                    }
                    break;
                default: // off, stopped
                    if (state == STARTING && startedAt > 0) set(ERROR, ERR_STREAM_FAILED);
                    else if (state != OFF) set(OFF, 0);
            }
        }, "anyauto-dex-sync").start();
    }

    private void poll() {
        main.removeCallbacks(pollTask);
        main.postDelayed(pollTask, 1000);
    }

    private final Runnable pollTask = () -> {
        if (state == STARTING) {
            sync();
            poll();
        }
    };

    private synchronized void set(int newState, int reason) {
        if (state == newState && errorReason == reason) return;
        state = newState;
        errorReason = reason;
        if (newState != STARTING) main.removeCallbacks(pollTask);
        for (Runnable l : listeners) main.post(l::run);
    }

    private static int mapError(String e) {
        if (e == null) return ERR_STREAM_FAILED;
        String s = e.toLowerCase(java.util.Locale.ROOT);
        if (s.contains("samsung") || s.contains("dex api") || s.contains("one ui")) return ERR_DEX_UNSUPPORTED;
        if (s.contains("shizuku")) return ERR_NO_SHIZUKU;
        if (s.contains("timeout") || s.contains("handshake")) return ERR_TIMEOUT;
        return ERR_STREAM_FAILED;
    }
}
