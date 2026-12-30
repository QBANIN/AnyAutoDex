package pl.qbanin.anyautodex;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Looper;
import android.util.Log;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The Samsung DeX session as seen from this process. The service says off/starting/active
 * (IDisplayService.dexState); this adds what only a process can observe: the 60 s start timeout
 * and the spec's error states (docs/ui-dex-mode.md §5). Ephemeral: a restarted process re-reads
 * the service and doesn't apply its own timeout to a session it didn't start.
 *
 * <p>All service calls run on one single-threaded executor, so a start from the car (auto-start)
 * and a stop from the settings can't race; a second start while STARTING is a no-op.
 */
public final class DexSession {
    // States and ERROR reasons: the values live in DexLabels (pure, tested); re-exported here
    // so callers keep using DexSession.OFF etc.
    public static final int OFF = DexLabels.OFF, STARTING = DexLabels.STARTING,
            ACTIVE = DexLabels.ACTIVE, ERROR = DexLabels.ERROR;
    public static final int ERR_NO_SHIZUKU = DexLabels.ERR_NO_SHIZUKU,
            ERR_SHIZUKU_NOT_ALLOWED = DexLabels.ERR_SHIZUKU_NOT_ALLOWED,
            ERR_DEX_UNSUPPORTED = DexLabels.ERR_DEX_UNSUPPORTED, ERR_TIMEOUT = DexLabels.ERR_TIMEOUT,
            ERR_STREAM_FAILED = DexLabels.ERR_STREAM_FAILED,
            ERR_WFD_PORT_BUSY = DexLabels.ERR_WFD_PORT_BUSY;
    private static final String TAG = "AnyAuto.dex";

    // The service side can take up to ~41 s to start (5 s port-free wait + 6 s RTSP loopback
    // + 15 s RTSP handshake + 15 s display wait). The app timeout must outlive that, or the app
    // declares ERROR while the service is still starting: retries then hit "dex is already
    // starting", and a late "active" is never re-read (syncNow bails on ERROR).
    private static final long START_TIMEOUT_MS = 60_000;
    private static final DexSession INSTANCE = new DexSession();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "anyauto-dex");
        t.setDaemon(true);
        return t;
    });

    private int state = OFF;
    private int errorReason;
    private long startedAt; // 0 = not started from this process: no timeout of its own
    private boolean streamOurs; // this process started the session: the video socket is alive (or the decoder holds it)
    private volatile boolean stopping; // a stop is queued or running (spec §3: transition)
    private volatile boolean carSurfaceChanged; // a valid car surface arrived while Auto is on; it may not be the size the running DeX display was made with yet
    private volatile Context carFitCtx; // application context of that surface, for the refit once the session is ACTIVE
    private volatile boolean pendingStart; // Auto start waiting for the first car surface
    private volatile int carSurfaceDpi; // dpi of the last car surface (0 = unknown)
    private int runningW, runningH; // size startDeX was last called with; 0 = none running. Executor thread only.
    // the socket the DeX display's video (WFD stream) flows to; the car's decoder takes it once
    private DatagramSocket videoSocket;
    // while no decoder holds the socket, a drain thread discards the stream: the system's WFD
    // sender gives up (send retries exhausted) when the receive buffer fills, killing the session
    private Thread drainThread;
    private volatile boolean draining;

    // the raw service error of the last failed start, shown under the error card as "Details"
    private String lastErrorDetail;
    // the app's context, for the Shizuku auto-retry and the session notification
    private Context appCtx;

    // Debug dump (Prefs.dexDumpEnabled, default off): raw datagrams (4-byte BE length + full
    // bytes) so the proprietary WFD framing can be studied offline; bounded by packet count
    // and total bytes, counters reset when the file closes
    private java.io.RandomAccessFile dumpFile;
    private long dumpBytesWritten;
    private int dumpPkts;
    private static final int DUMP_MAX_PKTS = 4096;
    private static final long DUMP_MAX_BYTES = 8L * 1024 * 1024;
    // Cached Prefs.dexDumpEnabled, refreshed on toggle and at session start: the hot path
    // (every datagram) must not hit SharedPreferences. Default off, like the preference.
    private volatile boolean dexDumpCached;
    // Reused for the 4-byte BE length prefix, written in one call (dumpDatagram is synchronized).
    private final byte[] dumpHeader = new byte[4];
    private DexSession() {
        // Shizuku died mid-session: the session is gone, even if the service can't be reached
        Shell.addListener(new Shell.Listener() {
            @Override
            public void onShellChanged() {
                onShizukuChanged();
            }
        });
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

    /**
     * The DeX mode can run on this device: the Samsung pipeline ({@link #dexSupported()}), or
     * the VD-based "DeX-like" desktop the service falls back to when the Samsung APIs are
     * absent (DisplayService.aospDex — it needs only a virtual display and a launcher, both
     * present since the app's minSdk).
     */
    public static boolean dexUsable() {
        return dexSupported() || Build.VERSION.SDK_INT >= 29;
    }

    /** The session card's status text (spec §5). */
    public static String label(android.content.Context c, int state, int reason) {
        switch (state) {
            case OFF:
                return c.getString(R.string.dex_off);
            case STARTING:
                return c.getString(R.string.dex_starting);
            case ACTIVE:
                return c.getString(R.string.dex_running);
            default:
                switch (reason) {
                    case ERR_NO_SHIZUKU:
                        return c.getString(R.string.dex_no_shizuku);
                    case ERR_SHIZUKU_NOT_ALLOWED:
                        return c.getString(R.string.dex_not_allowed);
                    case ERR_DEX_UNSUPPORTED:
                        return c.getString(R.string.dex_unsupported);
                    case ERR_TIMEOUT:
                        return c.getString(R.string.dex_timeout);
                    case ERR_WFD_PORT_BUSY:
                        return c.getString(R.string.dex_wfd_busy);
                    default:
                        return c.getString(R.string.dex_stream_failed);
                }
        }
    }

    /**
     * The session card's fixing action, or null. Pure mapping in {@link DexLabels}.
     */
    public static String actionLabel(android.content.Context c, int state, int reason) {
        if (state != ERROR) return null;
        switch (reason) {
            case ERR_NO_SHIZUKU:
            case ERR_SHIZUKU_NOT_ALLOWED:
                return c.getString(R.string.dex_action_open_shizuku);
            case ERR_DEX_UNSUPPORTED:
                return null;
            default:
                return c.getString(R.string.dex_action_retry);
        }
    }

    /**
     * What the UI should show (spec §5): the session's own error reason, or a dead Shizuku while
     * DeX is the mode (no session error, but the mode can't be used). 0 = nothing to show.
     */
    public synchronized int attentionReason(Context c) {
        if (state == ERROR) return errorReason;
        if (Prefs.displayModeIsDex(c) && Shell.state() != Shell.State.READY)
            return Shell.state() == Shell.State.NO_PERMISSION ? ERR_SHIZUKU_NOT_ALLOWED : ERR_NO_SHIZUKU;
        return 0;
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
    /** The raw service error of the last failed start (the "Details" row), or null. */
    public synchronized String lastErrorDetail() {
        return lastErrorDetail;
    }

    /** The segments are disabled while the session is moving: STARTING, or a stop in flight. */
    public synchronized boolean busy() {
        return state == STARTING || stopping;
    }

    /**
     * Starts (or restarts) the session with the saved options. One attempt: the result lands in
     * state() — STARTING first, then ACTIVE, or an ERROR with a reason. A start while STARTING
     * does nothing (the service would refuse it anyway, and that used to read as "stream failed").
     */
    public void start(Context c) {
        appCtx = c.getApplicationContext();
        exec.execute(() -> startNow(c));
    }

    /**
     * Makes the session run for a car session that shows the DeX desktop (display mode dex):
     * the state is ephemeral per process, so a restarted process reads the session as off even
     * when the service runs it — and a session it didn't start streams to a socket it can't
     * see. Give the still-binding service a bounded moment, keep a live session of this
     * process, or restart the rest with this process's own video port. One attempt, like start().
     */
    public void ensureRunning(Context c) {
        appCtx = c.getApplicationContext(); // so set() can record the diagnostics
        exec.execute(() -> {
            if (state == STARTING || stopping) return;
            // a fresh process is still binding the service: give it a moment
            long deadline = System.currentTimeMillis() + 15_000;
            while (Shell.service() == null && Shell.state() == Shell.State.CONNECTING
                    && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    return;
                }
            }
            if (state == STARTING || stopping) return;
            if (state == ACTIVE && streamOurs) return; // this process started it: the stream is alive
            stopService(); // a session from an earlier lifetime, or none yet
            streamOurs = false;
            startNow(c);
        });
    }

    /** A car surface an Auto start may use: the same ranges and landscape rule as the custom dimensions. */
    static boolean isCarFitSize(int w, int h) {
        return TouchFit.isCarFitSize(w, h);
    }

    /**
     * A car surface arrived or changed (MirrorScreen, after Prefs.setCarSize recorded it).
     * With Auto on and a valid landscape size, the DeX display must match it: if the session
     * is ACTIVE and was made at another size, refit once; if it is still STARTING, leave the
     * flag for the ACTIVE transition (set), since startNow may already have used the last
     * surface. OFF and stopping need nothing: the next startNow reads the fresh car size.
     * Auto off, or an invalid/portrait surface: no save, no restart.
     */
    public void fitToCarSurface(Context c, int w, int h) { fitToCarSurface(c, w, h, 0); }

    public void fitToCarSurface(Context c, int w, int h, int dpi) {
        if (!Prefs.dexResolutionAuto(c)) return;
        if (!isCarFitSize(w, h)) {
            Log.w(TAG, "car surface " + w + "x" + h + " out of range or not landscape: keeping the running DeX size");
            return;
        }
        if (dpi > 0) carSurfaceDpi = dpi;
        Context fitCtx = c.getApplicationContext();
        carFitCtx = fitCtx;
        carSurfaceChanged = true;
        exec.execute(() -> {
            if (pendingStart) { pendingStart = false; startNow(fitCtx); }
            else if (state == ACTIVE) checkCarFit(fitCtx);
        });
    }

    /** One refit to the current car surface, only when the running display is at another size. */
    private void checkCarFit(Context c) {
        if (state != ACTIVE || !Prefs.dexResolutionAuto(c)) return;
        carSurfaceChanged = false;
        int[] car = Prefs.carSize(c);
        if (car == null || !isCarFitSize(car[0], car[1])) return;
        int[] target = DexAutoScale.effectiveSize(true, car[0], car[1], Prefs.dexAutoScale(c), runningW, runningH);
        if (runningW == target[0] && runningH == target[1]) return;
        Log.i(TAG, "car surface is " + car[0] + "x" + car[1] + " (scaled " + target[0] + "x" + target[1]
                + "), DeX runs " + runningW + "x" + runningH + ": refitting");
        stopService();
        startNow(c);
    }

    /** Restarts the session so new resolution/dpi take effect (the service reads them at start). */
    public void restart(Context c) {
        appCtx = c.getApplicationContext(); // so set() can record the diagnostics
        exec.execute(() -> {
            stopService();
            startNow(c);
        });
    }
    /** Stops the session and reports OFF. Called when the mode goes back to apps. */
    public void stop() {
        stopping = true;
        exec.execute(() -> {
            stopService();
            pendingStart = false;
            startedAt = 0;
            streamOurs = false;
            stopping = false;
            main.removeCallbacks(pollTask);
            set(OFF, 0);
        });
    }

    private void stopService() {
        IDisplayService s = Shell.service();
        if (s != null) {
            try {
                s.stopDeX();
            } catch (Exception ignored) {
            }
        }
        Log.i(TAG, "stopService: closing video socket " + (videoSocket == null ? "null" : videoSocket.getLocalPort()));
        stopDrain();
        joinDrain(1000);
        if (videoSocket != null) {
            videoSocket.close();
            videoSocket = null;
        }
        runningW = 0;
        runningH = 0;
        closeDump(); // next session gets a fresh file and a fresh 4096-packet / 8 MB budget
    }

    /**
     * Re-reads the service (the state is ephemeral, and the car process may have started the
     * session). Safe from any thread; the service call runs on the executor.
     */
    public void sync() {
        exec.execute(this::syncNow);
    }

    private void syncNow() {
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
                break;
            default: // off, stopped
                if (state == STARTING && startedAt > 0) {
                    // the service died mid-start: surface its real reason, not a generic one
                    try {
                        lastErrorDetail = s.lastError();
                        set(ERROR, mapError(lastErrorDetail));
                    } catch (Exception e) {
                        set(ERROR, ERR_STREAM_FAILED);
                    }
                }
                else if (state != OFF) set(OFF, 0);
        }
    }

    private void startNow(Context c) {
        if (state == STARTING || stopping) return; // already moving: the service would refuse
        // Auto with no car surface yet: defer instead of starting on the 1280x800 default.
        // fitToCarSurface() fires startNow() once the first surface arrives.
        int[] car = Prefs.carSize(c);
        if (DexStart.deferForSurface(Prefs.dexResolutionAuto(c), car != null && isCarFitSize(car[0], car[1]))) {
            pendingStart = true;
            startedAt = System.currentTimeMillis();
            set(STARTING, 0);
            poll();
            return;
        }
        pendingStart = false; // valid surface (or manual start): the wait is over, incl. after restart()/ensureRunning()
        refreshDexDumpEnabled(c); // the dump flag is cached per session, not read per datagram
        lastErrorDetail = null; // a new attempt must not inherit the previous failure's detail
        Prefs.recordDexStart(c); // diagnostics: one attempt, whatever it ends as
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
            // Explicit IPv4 loopback: on this device getLoopbackAddress() returns ::1, and the system's
        // WFD sender streams to 127.0.0.1 — an IPv4 datagram never reaches a socket bound to [::1].
        videoSocket = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
            videoSocket.setReceiveBufferSize(1 << 20);
            Log.i(TAG, "video socket bound " + videoSocket.getLocalAddress() + ":" + videoSocket.getLocalPort() + " pid=" + android.os.Process.myPid() + " uid=" + android.os.Process.myUid());
            int w = Prefs.dexW(c), h = Prefs.dexH(c);
            if (Prefs.dexResolutionAuto(c)) {
                // "Auto": size the DeX display to the current car screen (recorded by
                // MirrorScreen before fitToCarSurface), scaled by the Auto scale, and
                // remember the effective size in the settings.
                int[] car = Prefs.carSize(c);
                if (car != null && isCarFitSize(car[0], car[1])) {
                    int[] eff = DexAutoScale.effectiveSize(true, car[0], car[1], Prefs.dexAutoScale(c), w, h);
                    w = eff[0];
                    h = eff[1];
                    Prefs.setDexSize(c, w, h);
                    carSurfaceChanged = false; // this start consumed the current surface
                    Log.i(TAG, "auto size " + car[0] + "x" + car[1] + " -> " + w + "x" + h);
                } else {
                    Log.w(TAG, "auto size unknown or out of range: keeping " + w + "x" + h);
                }
            }
            runningW = 0;
            runningH = 0;
            int dpi = Prefs.dexResolutionAuto(c) && carSurfaceDpi > 0 ? carSurfaceDpi : Prefs.dexDpi(c);
            int id = s.startDeX(w, h, dpi, videoSocket.getLocalPort());
            if (id < 0) {
                videoSocket.close();
                videoSocket = null;
                Log.w(TAG, "startDeX failed: " + s.lastError());
                lastErrorDetail = s.lastError();
                set(ERROR, mapError(s.lastError()));
            } else {
                // Record the size the display actually got, not the requested one:
                // applySize() is best-effort, so the two can differ.
                int[] actual = null;
                try { actual = s.streamSize(); } catch (Exception ignored) {}
                runningW = actual != null && actual[0] > 0 && actual[1] > 0 ? actual[0] : w;
                runningH = actual != null && actual[0] > 0 && actual[1] > 0 ? actual[1] : h;
                startedAt = System.currentTimeMillis();
                streamOurs = true;
                set(STARTING, 0);
                startDrain(videoSocket);
                poll();
            }
        } catch (Exception e) {
            if (videoSocket != null) {
                videoSocket.close();
                videoSocket = null;
            }
            Log.w(TAG, "startNow failed", e);
            lastErrorDetail = "exception: " + e;
            set(ERROR, ERR_STREAM_FAILED);
        }
    }

    /** The socket the DeX display's video flows to; the car's decoder takes it once (or null). */
    public synchronized DatagramSocket takeVideoSocket() {
        stopDrain();
        Thread t = drainThread;
        drainThread = null;
        if (t != null) {
            try {
                t.join(1000); // the drain loop notices the flag within its 500 ms poll
            } catch (InterruptedException ignored) {
            }
        }
        DatagramSocket s = videoSocket;
        videoSocket = null;
        if (s != null) {
            try {
                s.setSoTimeout(0); // the drain used a timeout; the decoder wants blocking reads
            } catch (Exception ignored) {
            }
        }
        return s;
    }
    /** The car closed its screen but the session is still on: keep the socket for the next
     *  takeVideoSocket, so re-opening the card resumes the same stream. */
    public synchronized void putBackVideoSocket(DatagramSocket s) {
        if (s == null) return;
        if (videoSocket != null) videoSocket.close();
        videoSocket = s;
        startDrain(s);
    }

    private void startDrain(DatagramSocket s) {
        stopDrain();
        draining = true;
        Thread t = new Thread(() -> {
            byte[] buf = new byte[1 << 16];
            try {
                s.setSoTimeout(500); // poll the flag every 500 ms
                while (draining) {
                    try {
                                                DatagramPacket dp = new DatagramPacket(buf, buf.length);
                        s.receive(dp);
                        dumpDatagram(buf, 0, dp.getLength()); // TEMP debug: full raw datagrams
                    } catch (java.net.SocketTimeoutException e) {
                        // poll again
                    }
                }
            } catch (Exception ignored) {
                // socket closed: session stopped, or the decoder took it
            }
        }, "anyauto-dex-drain");
        t.setDaemon(true);
        drainThread = t;
        t.start();
    }

    private void stopDrain() {
        draining = false;
        draining = false;
    }

    /** Waits for the drain thread to notice the flag (500 ms poll), so a socket
     *  closed right after stopDrain() is not closed under a live receive(). */
    private void joinDrain(long timeoutMs) {
        Thread t = drainThread;
        drainThread = null;
        if (t != null) {
            try { t.join(timeoutMs); } catch (InterruptedException ignored) {}
        }
    }

    /** Prefs.setDexDumpEnabled changed the setting: update the cache so it takes effect now. */
    void setDexDumpEnabled(boolean on) {
        dexDumpCached = on;
    }

    /** Re-read the setting once (session start), instead of per datagram. */
    void refreshDexDumpEnabled(Context c) {
        dexDumpCached = Prefs.dexDumpEnabled(c);
    }

    /**
     * Append one raw datagram (4-byte BE length + bytes) to the dump file. Called
     * from the drain loop and from DexStream; the first datagram creates the file in the app's
     * external files dir so the user can share it. Bounded by packet count and total bytes.
     * Off by default (Prefs.dexDumpEnabled, cached in {@link #dexDumpCached}): with the cache
     * off the hot path is one volatile read and no preference access.
     */
    public synchronized void dumpDatagram(byte[] d, int off, int len) {
        if (d == null || len <= 0 || appCtx == null) return;
        if (!dexDumpCached) {
            if (dumpFile != null) closeDump(); // turned off mid-session: close and reset
            return;
        }
        if (dumpPkts >= DUMP_MAX_PKTS || dumpBytesWritten + 4L + len > DUMP_MAX_BYTES) return;
        try {
            if (dumpFile == null) {
                java.io.File dir = appCtx.getExternalFilesDir(null);
                if (dir == null) return;
                java.io.File f = new java.io.File(dir, "dexdump_" + (System.currentTimeMillis() / 1000) + ".bin");
                dumpFile = new java.io.RandomAccessFile(f, "rw");
                Log.i(TAG, "dex dump started: " + f.getAbsolutePath());
            }
            dumpHeader[0] = (byte) (len >>> 24);
            dumpHeader[1] = (byte) (len >>> 16);
            dumpHeader[2] = (byte) (len >>> 8);
            dumpHeader[3] = (byte) len;
            dumpFile.write(dumpHeader, 0, 4);
            dumpFile.write(d, off, len);
            dumpBytesWritten += 4L + len;
            int n = ++dumpPkts;
            if (n == 1 || n % 512 == 0) {
                Log.i(TAG, "dex dump: " + n + " datagrams, " + dumpBytesWritten + " bytes");
            }
        } catch (Exception e) {
            Log.w(TAG, "dex dump failed: " + e);
            closeDump();
        }
    }

    /** Closes the dump file (if any) and resets its counters, so the next file gets a full budget. */
    public synchronized void closeDump() {
        if (dumpFile != null) {
            try {
                dumpFile.close();
            } catch (Exception ignored) {
            }
            dumpFile = null;
        }
        dumpBytesWritten = 0;
        dumpPkts = 0;
    }

    /**
     * The 60 s timeout (START_TIMEOUT_MS) runs here, not in syncNow: if the Shizuku
     * service dies mid-start, syncNow can't see the "starting" state to time it out,
     * and "Starting DeX…" would hang forever. Re-posts itself every second while
     * STARTING (including while pendingStart waits for the first car surface).
     */
    private final Runnable pollTask = () -> {
        if (state != STARTING) return;
        if (DexStart.timedOut(startedAt, System.currentTimeMillis(), START_TIMEOUT_MS)) {
            startedAt = 0;
            set(ERROR, Shell.service() == null ? ERR_NO_SHIZUKU : ERR_TIMEOUT);
            return;
        }
        if (pendingStart) { poll(); return; }
        sync();
        poll();
    };

    private void poll() {
        main.removeCallbacks(pollTask);
        main.postDelayed(pollTask, 1000);
    }

    private void onShizukuChanged() {
        Shell.State st = Shell.state();
        if (st == Shell.State.READY) {
            // Shizuku is back (boot, or its service restarted): retry a session that failed only
            // because of it — the user already asked for DeX, so start it without another tap
            if (state == ERROR
                    && (errorReason == ERR_NO_SHIZUKU || errorReason == ERR_SHIZUKU_NOT_ALLOWED)
                    && appCtx != null && Prefs.displayModeIsDex(appCtx)) {
                Log.i(TAG, "Shizuku ready: retrying the DeX start");
                exec.execute(() -> startNow(appCtx));
            }
            return;
        }
        if (state != ACTIVE && state != STARTING) return;
        startedAt = 0;
        set(ERROR, st == Shell.State.NO_PERMISSION ? ERR_SHIZUKU_NOT_ALLOWED : ERR_NO_SHIZUKU);
    }

    /** Human-readable state name for the diagnostics log (v0.25, Manager item 3). */
    private static String stateName(int s) {
        switch (s) {
            case OFF: return "OFF";
            case STARTING: return "STARTING";
            case ACTIVE: return "ACTIVE";
            default: return "ERROR";
        }
    }

    private synchronized void set(int newState, int reason) {
        if (state == newState && errorReason == reason) return;
        // v0.25 diagnostics (Manager item 3): log every state transition so a silent session
        // death (ACTIVE -> OFF/ERROR without a log) is visible in logcat.
        int from = state;
        Log.i(TAG, "dex session: state " + stateName(from) + " -> " + stateName(newState)
                + " (reason=" + reason + ")");
        state = newState;
        errorReason = reason;
        if (newState != STARTING) main.removeCallbacks(pollTask);
        if (newState == ACTIVE) lastErrorDetail = null; // a success makes the old failure stale
        // Diagnostics (PRIV-73): persist the transition, so the last error survives reopening
        // Settings; only here, on real transitions, never per frame.
        if (appCtx != null) {
            if (newState == ACTIVE) {
                Prefs.recordDexSuccess(appCtx);
            } else if (newState == ERROR) {
                String text = label(appCtx, newState, reason);
                if (lastErrorDetail != null && !lastErrorDetail.isEmpty()) {
                    text += ": " + lastErrorDetail;
                }
                Prefs.recordDexError(appCtx, text);
            }
        }
        if (appCtx != null) {
            if (newState == ACTIVE) DexNotice.showSession(appCtx);
            else DexNotice.cancelSession(appCtx);
        }
        for (Runnable l : listeners) main.post(l::run);
        // A surface that arrived while the session was STARTING may have been missed by its
        // start: re-check against the current car size now that it is ACTIVE (no-op if it fits).
        if (newState == ACTIVE && carSurfaceChanged && carFitCtx != null) {
            Context fitCtx = carFitCtx;
            exec.execute(() -> checkCarFit(fitCtx));
        }
    }

    private static int mapError(String e) {
        if (e == null) return ERR_STREAM_FAILED;
        String s = e.toLowerCase(java.util.Locale.ROOT);
        if (s.contains("samsung") || s.contains("dex api") || s.contains("one ui")) return ERR_DEX_UNSUPPORTED;
        if (s.contains("shizuku")) return ERR_NO_SHIZUKU;
        if (s.contains("timeout") || s.contains("handshake")) return ERR_TIMEOUT;
        if (s.contains("port busy")) return ERR_WFD_PORT_BUSY;
        return ERR_STREAM_FAILED;
    }
}
