package pl.qbanin.anyautodex;

import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import java.net.DatagramSocket;
import android.os.DeadObjectException;
import android.os.RemoteException;
import android.util.Log;
import android.view.KeyEvent;

import java.util.Objects;

/** Pushing the desired display state to the service: the virtual display, DeX stream and problems. */
final class MirrorSync {
    private final Mirror host;

    // drives on which the car says that the phone's dark screen is on purpose
    private static final int DARK_TELL_TIMES = 3;
    // while the car shows AnyAuto: how often to ask whether the phone refused to stay dark
    private static final long FIGHT_CHECK_MS = 10_000;

    private final Runnable checkFightsTask = this::checkFights;

    // Last touch fit applied (0 = none yet): a change in any of them is logged, so a
    // resolution change mid-session shows up instead of silently keeping a stale map.
    private int lastFitTouchW, lastFitTouchH, lastFitStreamW, lastFitStreamH, lastFitSrcW, lastFitSrcH;

    MirrorSync(Mirror host) {
        this.host = host;
    }

    private interface Call {
        void call(IDisplayService s) throws RemoteException;
    }

    void sync() {
        IDisplayService s = Shell.service();
        if (s == null) {
            host.pushedTo = null;
            host.displayId = -1;
            setProblem(MirrorProblems.shellProblem(host.context, Shell.state()));
            return;
        }
        if (s != host.pushedTo) {
            // a new service process: nothing of ours is on it yet
            host.pushedTo = s;
            host.pushedOn = false;
            host.pushedKeep = false;
            host.pushedKeyboard = null;
            host.pushedPhoneOn = null;
            host.pushedStretch = null;
            host.displayId = -1;
            host.launched = null;
        }
        try {
            if (host.content.isEmpty()) {
                setProblem(null); // no surface yet
                return;
            }
            if (host.car && DexSession.get().state() == DexSession.ACTIVE) { // host.car only: the preview keeps the virtual display
                syncDex(s);
                return;
            }
            if (host.car && Prefs.displayModeIsDex(host.context)) {
                // A restart (Auto refit or Settings) made a new video socket: drop the old
                // decoder now, so the next ACTIVE builds a DexStream on the new port instead
                // of syncDex()'s early return keeping the stale frame. null: no stopDeX() —
                // the new start owns the service.
                if (host.dexActive) stopDex(null);
                // DeX mode but the session isn't active yet (or failed): say why, instead of
                // showing the launcher with no explanation
                DexSession ds = DexSession.get();
                setProblem(MirrorProblems.dexProblem(host.context, ds.state(), ds.errorReason()));
                return;
            }
            if (host.dexActive) { stopDex(s); host.applyContent(); } // the DeX session ended: the virtual display takes back the host.screen, and the bar returns to the user's pref
            // before the display is made: Android reads it only then. A change while the display
            // is up makes a new one, and the host.app moved to the phone with the old one: open it again
            Boolean stretch = Prefs.stretchPortrait(host.context);
            if (!stretch.equals(host.pushedStretch)) {
                int id = s.stretchPortrait(stretch);
                host.pushedStretch = stretch;
                if (host.displayId >= 0 && id != host.displayId) {
                    Log.i(Mirror.TAG, "display " + host.displayId + " remade as " + id + " (stretch portrait apps " + stretch + ")");
                    host.displayId = id;
                    host.launched = null;
                    host.pushedKeyboard = null;
                }
            }
            boolean on = host.screen != null;
            int w = host.virtualW > 0 ? host.virtualW : host.content.width();
            int h = host.virtualH > 0 ? host.virtualH : host.content.height();
            int showDpi = host.virtualDpi > 0 ? host.virtualDpi : host.dpi;
            if (host.displayId < 0 || on != host.pushedOn || w != host.pushedW || h != host.pushedH || showDpi != host.pushedDpi || host.vdPaused) {
                // without a host.screen the display gets no surface: it pauses instead of drawing for nobody
                host.displayId = s.show(on ? host.compositor.input() : null, w, h, showDpi);
                host.pushedOn = on;
                host.pushedW = w;
                host.pushedH = h;
                host.pushedDpi = showDpi;
                host.vdPaused = false;
                if (host.displayId < 0) {
                    setProblem(Shell.rootOnOldAndroid()
                            ? new MirrorProblem(host.context.getString(R.string.car_shizuku_root),
                                    host.context.getString(R.string.car_shizuku_root_body))
                            : new MirrorProblem(host.context.getString(R.string.car_cant_make_display), s.lastError()));
                    return;
                }
                host.pushedKeyboard = null; // a new display, or a new size: say it again
                Log.i(Mirror.TAG, s.info());
                // for the phone's Home host.screen: does this phone's host.screen go dark in the host.car?
                Prefs.setPhoneGroup(host.context, s.phoneGroup());
            }
            // the host.car: where the setting says; the preview: on the phone, since a finger on the
            // phone takes the focus and would close a keyboard on the display (DisplayService)
            Boolean keyboard = host.car && Prefs.keyboardOnCar(host.context);
            if (!keyboard.equals(host.pushedKeyboard)) {
                s.keyboardHere(keyboard);
                host.pushedKeyboard = keyboard;
            }
            Boolean phoneOn = host.car && Prefs.keepPhoneOn(host.context);
            if (!phoneOn.equals(host.pushedPhoneOn)) {
                s.phoneScreenOn(phoneOn);
                host.pushedPhoneOn = phoneOn;
            }
            boolean keep = host.screen != null || host.hold;
            if (host.car && host.pushedKeep != keep) {
                host.pushedKeep = keep;
                s.keepRunning(keep);
                if (keep) Mirror.setCarShowing(host);
                else if (Mirror.carShowing == host) Mirror.setCarShowing(null);
                host.io.removeCallbacks(checkFightsTask);
                if (keep) host.io.postDelayed(checkFightsTask, FIGHT_CHECK_MS);
                if (keep) tellDark(s);
            }
            if (host.app != null && !host.app.equals(host.launched)) {
                String r = s.launch(host.app);
                if (!"ok".equals(r)) {
                    setProblem(new MirrorProblem(host.context.getString(R.string.car_cant_open_fmt, label(host.app)), r + host.context.getString(R.string.car_try_again_apps)));
                    return;
                }
                host.launched = host.app;
                Log.i(Mirror.TAG, "opened " + host.app.flattenToShortString() + " on display " + host.displayId);
                host.compositor.nav(host.navBar, host.navSkip, host.navRight, true);
            }
            if (host.launched == null && !host.dexActive) host.compositor.nav(host.navBar, host.navSkip, host.navRight, false);
            setProblem(null);
        } catch (DeadObjectException e) {
            lost(s);
        } catch (RemoteException e) {
            setProblem(new MirrorProblem(host.context.getString(R.string.car_cant_reach_service), String.valueOf(e)));
        }
    }

    void syncDex(IDisplayService s) {
        int dw = Prefs.dexW(host.context), dh = Prefs.dexH(host.context); // the display the stream was made for; decoder only, not the host.touch target
        // the host.car shows DeX from here on: the phone preview gives its decoder the video socket
        // back (its onCarShowingChanged stops the preview stream), the retry below picks it up
        Mirror.setCarShowing(host);
        boolean wasDexActive = host.dexActive; // a refit reattaches inside one session; only a fresh entry resets the manual override
        if (host.dexActive) {
            if (host.dexAttachedW == dw && host.dexAttachedH == dh) {
                host.compositor.nav(host.navBar, host.navSkip, host.navRight, true);
                fitTouch(s, dw, dh);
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
            setProblem(new MirrorProblem(host.context.getString(R.string.car_dex_video_unavailable), host.context.getString(R.string.car_dex_video_unavailable_body)));
            // the phone preview may host.hold the socket briefly: retry a couple of times before
            // keeping the host.problem card for the whole drive (review M1)
            if (host.dexRetries < 2) {
                host.dexRetries++;
                host.io.postDelayed(this::sync, 500);
            }
            return;
        }
        try {
            if (host.displayId >= 0) {
                // the host.compositor input is the decoder's now: the virtual display pauses
                s.show(null, 0, 0, 0);
                host.vdPaused = true;
            }
            host.dexSurface = host.compositor.attachInput(dw, dh);
            host.dexStream = new DexStream(sock, host.dexSurface, dw, dh, (ok, detail) -> host.io.post(() -> setProblem(
                    ok ? null : new MirrorProblem(host.context.getString(R.string.car_dex_video_stream_failed), detail))));
            host.dexStream.start();
            host.dexActive = true;
            host.dexAttachedW = dw;
            host.dexAttachedH = dh;
            host.dexRetries = 0;
            Log.i(Mirror.TAG, "dex mode: video stream on port " + sock.getLocalPort());
        } catch (Exception e) {
            Log.e(Mirror.TAG, "dex mode: " + e, e);
            sock.close();
            stopDex(null);
            setProblem(new MirrorProblem(host.context.getString(R.string.car_cant_start_dex_video), String.valueOf(e)));
            return;
        }
        if (!wasDexActive) host.dexNavManual = false; // entering DeX: the bar auto-hides again
        host.applyContent(); // recomputes the bar (auto-hidden in DeX) and re-syncs with the full-width content
        fitTouch(s, dw, dh);
        setProblem(null);
    }


    /**
     * (Re)fit touch from the live sizes, on every syncDex call: the service's real
     * Desktop and stream sizes first, the effective scaled size ({@link TouchFit}) as
     * the fallback. No cached dimensions — a car-surface change mid-session reaches
     * this through the next sync, and the display refit itself needs no session
     * restart. {@code dw}/{@code dh} (Prefs) only size the decoder, never the touch
     * target directly.
     */
    private void fitTouch(IDisplayService s, int dw, int dh) {
        int[] effective = TouchFit.effectiveTouchSize(
                Prefs.dexResolutionAuto(host.context), Prefs.carSize(host.context),
                Prefs.dexAutoScale(host.context), dw, dh);
        int[] touchSize = MirrorGeometry.dexTouchSize(s, effective[0], effective[1]);
        int[] streamSize = MirrorGeometry.dexStreamSize(s, effective[0], effective[1]);
        int srcW = host.content.width(), srcH = host.content.height();
        int[] fit = {touchSize[0], touchSize[1], streamSize[0], streamSize[1], srcW, srcH};
        int[] last = {lastFitTouchW, lastFitTouchH, lastFitStreamW, lastFitStreamH,
                lastFitSrcW, lastFitSrcH};
        // Only a real change re-applies: areaFit clears the drag grip, and sync()
        // runs on every area re-report, so re-fitting unconditionally lost the
        // title bar between drags within one session (PRIV-114).
        if (!TouchFit.fitChanged(fit, last)) return;
        Log.i(Mirror.TAG, "touch fit " + touchSize[0] + "x" + touchSize[1]
                + " from stream " + streamSize[0] + "x" + streamSize[1]
                + " for content " + srcW + "x" + srcH);
        lastFitTouchW = touchSize[0];
        lastFitTouchH = touchSize[1];
        lastFitStreamW = streamSize[0];
        lastFitStreamH = streamSize[1];
        lastFitSrcW = srcW;
        lastFitSrcH = srcH;
        host.touch.areaFit(touchSize[0], touchSize[1], streamSize[0], streamSize[1],
                Prefs.dexDpi(host.context), srcW, srcH);
    }
    void stopDex(IDisplayService s) {
        if (host.dexStream != null) {
            host.dexStream.release();
            host.dexStream = null;
        }
        if (host.dexSurface != null) {
            host.dexSurface.release();
            host.dexSurface = null;
        }
        if (host.dexActive && s != null) {
            try {
                s.stopDeX();
            } catch (RemoteException ignored) {
            }
        }
        host.dexActive = false;
        host.dexAttachedW = 0;
        host.dexAttachedH = 0;
        // The fit was for the DeX stream: a re-entry at the same sizes must
        // re-apply it instead of fitChanged() seeing the stale values and
        // keeping the Apps-era mapping (PRIV-117).
        resetFit();
        if (s != null && host.virtualW > 0 && !host.content.isEmpty()) {
            // True exit: drop the DeX fit now, even if applyContent() below
            // finds the content unchanged (nav bar off) and skips its area().
            host.touch.area(host.virtualW, host.virtualH, host.virtualDpi, null,
                    host.content.width(), host.content.height());
        }
    }

    private void resetFit() {
        lastFitTouchW = lastFitTouchH = lastFitStreamW = lastFitStreamH = 0;
        lastFitSrcW = lastFitSrcH = 0;
    }

    void tellDark(IDisplayService s) throws RemoteException {
        if (host.darkTold || Prefs.darkTold(host.context) >= DARK_TELL_TIMES) return;
        if (s.phoneGroup() != 1 || Prefs.keepPhoneOn(host.context) || !Prefs.keyboardOnCar(host.context)) return;
        host.darkTold = true;
        Prefs.addDarkTold(host.context);
        host.say(host.context.getString(R.string.car_phone_screen_off), true);
    }

    void checkFights() {
        IDisplayService s = host.pushedTo;
        if (s == null || !host.car || !host.pushedKeep) return;
        try {
            if (s.phoneScreenFights()) {
                if (!Prefs.keepPhoneOn(host.context)) {
                    Prefs.setKeepPhoneOn(host.context, true);
                    Log.i(Mirror.TAG, "the phone does not stay dark: Keep the phone's screen on is now on");
                    host.applyContent(); // pushes the setting
                }
                return;
            }
        } catch (RemoteException e) {
            lost(s);
            return;
        }
        host.io.postDelayed(checkFightsTask, FIGHT_CHECK_MS);
    }

    void lost(IDisplayService s) {
        Log.w(Mirror.TAG, "display service died");
        host.pushedTo = null;
        host.displayId = -1;
        if (host.dexStream != null) {
            host.dexStream.release();
            host.dexStream = null;
        }
        if (host.dexSurface != null) {
            host.dexSurface.release();
            host.dexSurface = null;
        }
        host.dexActive = false;
        host.dexAttachedW = 0;
        host.dexAttachedH = 0;
        resetFit(); // the service is gone: a re-entry must re-apply the fit (PRIV-117)
        host.vdPaused = false;
        Shell.lost(s);
        setProblem(MirrorProblems.shellProblem(host.context, Shell.state()));
    }

    void setProblem(MirrorProblem p) {
        updateOverlay(p);
        if (Objects.equals(p, host.problem)) return;
        host.problem = p;
        if (p != null) Log.i(Mirror.TAG, "car screen: " + p.title + " (" + p.text + ")");
        host.main.post(host.listener::onMirrorChanged);
    }

    void updateOverlay(MirrorProblem p) {
        if (p != null) {
            // the host.car shows the text in its own message box; the phone preview has only this
            host.compositor.overlay(Compositor.PROBLEM, p.title, host.car ? null : p.text);
        } else if (host.pushedTo == null && Shell.state() == Shell.State.CONNECTING) {
            host.compositor.overlay(Compositor.CONNECTING, host.context.getString(R.string.car_connecting), null);
        } else if (host.app == null && DexSession.get().state() != DexSession.ACTIVE) {
            // while the DeX session is active the display hosts the desktop itself (the
            // launcher, on the AOSP fallback), not one chosen host.app
            ComponentName last = Prefs.last(host.context);
            String hint = last != null && host.dexActive
                    ? host.context.getString(R.string.car_resume_hint, last.getPackageName())
                    : (host.car ? host.context.getString(R.string.car_choose_apps_hint) : null);
            host.compositor.overlay(Compositor.IDLE, host.context.getString(R.string.car_no_app_open), hint);
        } else {
            host.compositor.overlay(Compositor.NONE, null, null);
        }
    }

    String label(ComponentName c) {
        try {
            PackageManager pm = host.context.getPackageManager();
            return String.valueOf(pm.getActivityInfo(c, 0).loadLabel(pm));
        } catch (PackageManager.NameNotFoundException e) {
            return c.getPackageName();
        }
    }

    void navTap(int button) {
        if (button < 0) return;
        boolean open = host.dexActive || host.launched != null;
        if (!open && button != Compositor.NAV_APPS) return;
        host.compositor.navPressed(button);
        // like a finger on the host.app: wakes the phone again if the user had put it to sleep
        if (host.car && host.pushedKeep) host.call(s -> s.keepRunning(true));
        switch (button) {
            case Compositor.NAV_BACK:
                host.call(s -> s.key(KeyEvent.KEYCODE_BACK));
                break;
            case Compositor.NAV_APPS:
                if (host.dexActive) {
                    host.call(s -> s.key(KeyEvent.KEYCODE_HOME)); // the DeX launcher
                } else {
                    host.main.post(() -> {
                        Mirror.Nav n = host.nav;
                        if (n != null) n.apps();
                    });
                }
                break;
            case Compositor.NAV_KEYBOARD:
                if (!host.dexActive) host.toggleKeyboard(r -> host.say(Mirror.keyboardMessage(host.context, r), false));
                break;
            case Compositor.NAV_CLOSE:
                if (host.dexActive) {
                    Prefs.setDisplayMode(host.context, "apps");
                    DexSession.get().stop();
                    host.applyContent();
                    host.main.post(host.listener::onMirrorChanged);
                } else {
                    closeApp();
                }
                break;
            case Compositor.NAV_HIDE:
                if (host.dexActive) host.dexNavManual = true; // manual Hide in DeX beats the auto-hide
                Prefs.setNavBar(host.context, false);
                host.applyContent();
                host.main.post(host.listener::onMirrorChanged);
                break;
        }
    }

    /** DeX taskbar tap: Close (right quarter) closes the app, otherwise resume the last one. */
    /** Resume the last DeX app (IDLE overlay tap: no Close zone here). */
    void resumeLast() {
        ComponentName last = Prefs.last(host.context);
        if (last != null) host.open(last);
    }
    void taskTap(float x, android.graphics.Rect bar) {
        if (Compositor.taskbarClose(bar, x)) {
            closeApp();
            return;
        }
        ComponentName last = Prefs.last(host.context);
        if (last != null) host.open(last);
    }

    void closeApp() {
        host.io.post(() -> {
            ComponentName was = host.launched;
            String[] r = {null};
            host.call(s -> r[0] = s.closeApp());
            Log.i(Mirror.TAG, "close " + (was == null ? "-" : was.flattenToShortString()) + ": " + r[0]);
            if (r[0] == null) return; // no service: nothing is shown anyway
            if (!"ok".equals(r[0]) && !"none".equals(r[0])) {
                host.say(host.context.getString(R.string.car_cant_close_fmt, r[0].startsWith("close: ") ? r[0].substring(7) : r[0]), false);
                return;
            }
            host.app = null;
            host.launched = null;
            Prefs.clearLast(host.context);
            host.relayout();
            host.main.post(host.listener::onMirrorChanged);
        });
    }
}
