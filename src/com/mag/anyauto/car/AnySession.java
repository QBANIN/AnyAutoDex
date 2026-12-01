package com.mag.anyauto.car;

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

import com.mag.anyauto.Apps;
import com.mag.anyauto.DexSession;
import com.mag.anyauto.Mirror;
import com.mag.anyauto.Prefs;
import com.mag.anyauto.Shell;

/**
 * One car session, one virtual display for its whole life. The root screen is the mirror; the
 * apps grid goes on top of it when no app was shown before (or that app is gone).
 */
public final class AnySession extends Session {
    private Mirror mirror;
    private MirrorScreen screen;
    private boolean dexAutoStarted; // this car session started the DeX session: end it with the car

    @NonNull
    @Override
    public Screen onCreateScreen(@NonNull Intent intent) {
        CarContext c = getCarContext();
        Shell.init(c);
        // DeX mode + "Start DeX with Android Auto": the session starts with the car session
        if (Prefs.displayModeIsDex(c) && Prefs.dexAutoStart(c)) {
            DexSession.get().start(c);
            dexAutoStarted = true;
            // watchdog: startDeX takes ~30 s — after 60 s of OFF, leave a note in logcat
            new android.os.Handler(c.getMainLooper()).postDelayed(() -> Log.i("AnySession",
                            "DeX auto-start: state=" + DexSession.get().state()
                                    + (DexSession.get().state() == DexSession.OFF
                                            ? " (still OFF after 60 s — check the \"Details\" in the app's Settings)"
                                            : " (running)")),
                    60_000);
        }
        mirror = new Mirror(c, () -> {
            if (screen != null) screen.invalidate();
        }, true);
        screen = new MirrorScreen(c, mirror);
        getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override
            public void onDestroy(@NonNull LifecycleOwner owner) {
                mirror.release();
                if (dexAutoStarted && Prefs.dexStopOnDisconnect(c)) DexSession.get().stop();
            }
        });
        ComponentName last = Prefs.last(c);
        if (last != null && Apps.find(c, last) != null) {
            mirror.open(last);
            return screen;
        }
        c.getCarService(ScreenManager.class).push(screen);
        return new AppsScreen(c, mirror);
    }
}
