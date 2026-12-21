package pl.qbanin.anyautodex;

import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.util.HashSet;
import java.util.Set;

/**
 * "Stretch portrait apps" on Android 15. Android 16+ stretches every app on the car's display
 * (DisplayService.createDisplay). Android 15 can only do it per app, with a compatibility
 * override that Android reads when an activity starts: so it is put on the chosen apps ahead of
 * time (whenever the display service connects, and when the choice or the setting changes), not
 * when the car opens one. An app already open before that stretches once it has been closed.
 * On Android 16+ the overrides are taken off again (left from Android 15 before an upgrade).
 */
final class Stretch {
    private static final String TAG = "AnyAuto";

    private Stretch() {
    }

    /** True where the setting works app by app (Android 15). Pure logic in {@link StretchRules}. */
    static boolean byApp() {
        return StretchRules.byApp(Build.VERSION.SDK_INT);
    }

    /** The setting can do something here (Android 15+). Pure logic in {@link StretchRules}. */
    static boolean available() {
        return StretchRules.available(Build.VERSION.SDK_INT);
    }

    /** {@link #sync} off the main thread. */
    static void syncLater(Context c) {
        Context app = c.getApplicationContext();
        new Thread(() -> sync(app), "anyauto-stretch").start();
    }

    /**
     * Puts the override on the chosen apps (each time: it is cheap, and it comes back if
     * something cleared it) and takes it off the apps AnyAuto put it on that no longer need it.
     */
    static synchronized void sync(Context c) {
        if (!available()) return;
        IDisplayService s = Shell.service();
        if (s == null) return;
        Set<String> want = new HashSet<>();
        if (byApp() && Prefs.stretchPortrait(c)) {
            for (ComponentName cn : Prefs.carAppComponents(c)) want.add(cn.getPackageName());
        }
        Set<String> remove = StretchRules.pendingRemoval(Prefs.stretchedApps(c), want);
        if (want.isEmpty() && remove.isEmpty()) return;
        try {
            String r = s.stretchApps(want.toArray(new String[0]), remove.toArray(new String[0]));
            if ("ok".equals(r)) Prefs.setStretchedApps(c, want);
            else Log.w(TAG, "stretch portrait apps: " + r);
        } catch (Exception e) {
            Log.w(TAG, "stretch portrait apps: " + e);
        }
    }
}
