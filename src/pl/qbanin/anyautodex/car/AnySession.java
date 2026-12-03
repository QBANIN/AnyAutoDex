package pl.qbanin.anyautodex.car;

import android.content.ComponentName;
import android.content.Intent;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.Screen;
import androidx.car.app.ScreenManager;
import androidx.car.app.Session;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import pl.qbanin.anyautodex.Apps;
import pl.qbanin.anyautodex.DexSession;
import pl.qbanin.anyautodex.Mirror;
import pl.qbanin.anyautodex.Prefs;
import pl.qbanin.anyautodex.Shell;

/**
 * One car session, one virtual display for its whole life. The root screen is the mirror; the
 * apps grid goes on top of it when no app was shown before (or that app is gone). In DeX mode
 * the desktop takes the whole screen while the session is active (PRIV-29): the grid is the
 * default view only while DeX is not active.
 */
public final class AnySession extends Session {
    private CarContext ctx;
    private Mirror mirror;
    private MirrorScreen screen;
    private boolean dexAutoStarted; // dex mode is on for this car session: keep the session alive with it
    private final Runnable dexState = this::onDexState; // DexSession posts it to the main thread

    @NonNull
    @Override
    public Screen onCreateScreen(@NonNull Intent intent) {
        CarContext c = getCarContext();
        ctx = c;
        Shell.init(c);
        // DeX mode + the "Start DeX with Android Auto" switch (default on): the car screen
        // shows the DeX desktop — pick up a session the service already runs (a restarted
        // process reads it as off) or start one
        if (Prefs.displayModeIsDex(c) && Prefs.dexAutoStart(c)) {
            DexSession.get().ensureRunning(c);
            dexAutoStarted = true;
            // watchdog: startDeX takes ~30 s — after 60 s of OFF, leave a note in logcat
            new android.os.Handler(c.getMainLooper()).postDelayed(() -> Log.i("AnySession",
                            "DeX auto-start: state=" + DexSession.get().state()
                                    + (DexSession.get().state() == DexSession.OFF
                                            ? " (still OFF after 60 s — check the \"Details\" in the app's Settings)"
                                            : " (running)")),
                    60_000);
        }
        // While the DeX session becomes active (or stops), swap the top screen: the desktop
        // owns the car screen when active, the apps grid is the default view when not
        DexSession.get().addListener(dexState);
        mirror = new Mirror(c, () -> {
            if (screen != null) screen.invalidate();
        }, true);
        screen = new MirrorScreen(c, mirror);
        getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override
            public void onDestroy(@NonNull LifecycleOwner owner) {
                DexSession.get().removeListener(dexState);
                mirror.release();
                if (dexAutoStarted && Prefs.dexStopOnDisconnect(c)) DexSession.get().stop();
            }
        });
        // DeX is already running (this process started it from the phone's UI): the desktop
        // is the car screen from the start
        if (Prefs.displayModeIsDex(c) && DexSession.get().state() == DexSession.ACTIVE) {
            return screen;
        }
        ComponentName last = Prefs.last(c);
        if (last != null && Apps.find(c, last) != null) {
            mirror.open(last);
            return screen;
        }
        c.getCarService(ScreenManager.class).push(screen);
        return new AppsScreen(c, mirror);
    }

    /**
     * The DeX session's state changed (main thread). Active: the desktop takes the whole car
     * screen, whatever is on top now. Stopped and nothing open on the virtual display: back to
     * the apps grid — the default view while DeX is off (spec, PRIV-29).
     */
    private void onDexState() {
        if (ctx == null || screen == null || mirror == null) return;
        if (!Prefs.displayModeIsDex(ctx)) return;
        ScreenManager sm = ctx.getCarService(ScreenManager.class);
        Screen top = sm.getTop();
        if (DexSession.get().state() == DexSession.ACTIVE) {
            if (top != null && top != screen) sm.pop(); // the apps grid goes, the desktop shows
        } else if (top == screen && mirror.currentApp() == null) {
            sm.push(new AppsScreen(ctx, mirror)); // nothing open: the grid is the default view
        }
    }
}
