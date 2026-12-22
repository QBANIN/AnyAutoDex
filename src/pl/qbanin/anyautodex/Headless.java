package pl.qbanin.anyautodex;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * The headless car, for tests from a computer without Android Auto: the display draws into an
 * ImageReader in the shell process (which keeps running while the phone sleeps, like Android
 * Auto's surface would), and the newest frame lands in /data/local/tmp/anyauto-headless.png.
 * Input then goes straight to the display: adb shell input -d &lt;id&gt; tap x y. Commands: README,
 * Testing. Exported only to holders of DUMP (the adb shell).
 */
public final class Headless extends BroadcastReceiver {
    private static final String TAG = "AnyAuto";

    @Override
    public void onReceive(Context c, Intent intent) {
        // --ez knob false: forget that a car had a knob (after testing on a rotary desktop head unit)
        // --ei carw/--ei carh: record a car size, as MirrorScreen.onSurfaceAvailable() does
        if (intent.hasExtra("carw") || intent.hasExtra("carh")) {
            Prefs.setCarSize(c, intent.getIntExtra("carw", 0), intent.getIntExtra("carh", 0));
            Log.i(TAG, "headless: car size " + intent.getIntExtra("carw", 0) + "x" + intent.getIntExtra("carh", 0));
            return;
        }
        if (intent.hasExtra("knob") && !intent.getBooleanExtra("knob", true)) {
            Prefs.forgetCarKnob(c);
            Log.i(TAG, "headless: knob car forgotten");
            return;
        }
        // --ez buttons true|false: the setting "Pointer buttons (knob)"
        if (intent.hasExtra("buttons")) {
            Prefs.setPointerButtons(c, intent.getBooleanExtra("buttons", false));
            Mirror.settingsChanged();
            Log.i(TAG, "headless: pointer buttons " + Prefs.pointerButtons(c));
            return;
        }
        // --ez navright true|false: the setting "Navigation bar side"
        if (intent.hasExtra("navright")) {
            Prefs.setNavRight(c, intent.getBooleanExtra("navright", false));
            Mirror.settingsChanged();
            Log.i(TAG, "headless: navigation bar on the " + (Prefs.navRight(c) ? "right" : "left"));
            return;
        // --ei vheight <px>: the setting "Display resolution" (0 = car native)
        if (intent.hasExtra("vheight")) {
            Prefs.setVirtualHeight(c, intent.getIntExtra("vheight", 0));
            Mirror.settingsChanged();
            Log.i(TAG, "headless: virtual height " + Prefs.virtualHeight(c));
            return;
        }
        // --es gesture <script>: play a gesture script ("tap x y", "scroll dx dy",
        // "fling vx vy", "scale x y factor", "scalescroll x y factor dx dy" (scale then
        // scroll by the focus's movement), separated by ';'; spaces after the verb are
        // required, a script is one line). Played on a new thread, so onReceive returns at once.
        // A gesture never needs the display service.
        // --ei gesture <n>: play gesture n of the built-in set
        // (0: pinch out, 1: pinch in, 2: scroll, 3: tap).
        if (intent.hasExtra("gesture")) {
            new Thread(() -> {
                String script = intent.getStringExtra("gesture");
                if (script == null && intent.hasExtra("gesture")) {
                    int n = intent.getIntExtra("gesture", 0);
                    script = n == 1 ? "scale 400 400 0.5" : n == 2 ? "scroll 0 200" : n == 3 ? "tap 400 400" : "scale 400 400 2.0";
                }
                if (script == null || script.isEmpty()) return;
                for (String w : script.split(";")) {
                    String[] a = w.trim().split("\\s+");
                    if (a.length == 0 || a[0].isEmpty()) continue;
                    Mirror m = Mirror.forTests();
                    if (m == null) {
                        Log.w(TAG, "headless gesture: no mirror");
                        return;
                    }
                    float[] f = new float[7];
                    for (int i = 1; i < a.length && i <= 6; i++) {
                        try { f[i - 1] = Float.parseFloat(a[i]); } catch (NumberFormatException e) { f[i - 1] = 0; }
                    }
                    switch (a[0]) {
                        case "tap":
                            m.click(f[0], f[1]);
                            break;
                        case "scroll":
                            m.scroll(f[0], f[1]);
                            break;
                        case "fling":
                            m.fling(f[0], f[1]);
                            break;
                        case "scale":
                            m.scale(f[0], f[1], f[2]);
                            break;
                        case "scalescroll":
                            m.scale(f[0], f[1], f[2]);
                            if (f[3] != 0 || f[4] != 0) m.scroll(f[3], f[4]);
                            break;
                        default:
                            Log.w(TAG, "headless gesture: unknown verb " + a[0]);
                    }
                    try { Thread.sleep(120); } catch (InterruptedException e) { return; }
                }
                Log.i(TAG, "headless gesture done: " + script);
            }).start();
            return;
        }
        }
        Shell.init(c);
        PendingResult result = goAsync();
        new Thread(() -> {
            try {
                IDisplayService s = null;
                for (int i = 0; i < 50 && (s = Shell.service()) == null; i++) Thread.sleep(100);
                if (s == null) {
                    Log.w(TAG, "headless: no display service (" + Shell.state() + ")");
                    return;
                }

                        // --es startdex: start the DeX session like the UI button does (works from
                        // a locked phone; the session is designed to run with the screen dark);
                        // --es stopdex stops it. Keep the app process alive afterwards (.Try).
                        // --es install <path>: install the APK at <path> through the shell
                        // service's PackageInstaller session (installer=com.android.vending,
                        // like King Installer); the system installer dialog does the rest
                        String installPath = intent.getStringExtra("install");
                        if (installPath != null) {
                            for (int i = 0; i < 20 && Shell.state() != Shell.State.READY; i++) Thread.sleep(500);
                            Log.i(TAG, "headless: install " + installPath + ": " + s.installApk(installPath));
                            return;
                        }
                        if (intent.hasExtra("startdex")) {
                            for (int i = 0; i < 20 && Shell.state() != Shell.State.READY; i++) Thread.sleep(500);
                            Log.i(TAG, "headless: DeX session start requested (shizuku " + Shell.state() + ")");
                            DexSession.get().start(c);
                            return;
                        }
                        if (intent.hasExtra("stopdex")) {
                            DexSession.get().stop();
                            Log.i(TAG, "headless: DeX session stop requested");
                            return;
                        }
                // --ez here false: keyboard on the phone (the setting's "On the phone")
                if (intent.hasExtra("here")) s.keyboardHere(intent.getBooleanExtra("here", true));
                // --es choose|unchoose <component>: ticks or unticks an app in Choose apps, then
                // brings Android 15's stretch overrides up to date (Stretch)
                for (String k : new String[]{"choose", "unchoose"}) {
                    ComponentName cn = intent.hasExtra(k) ? ComponentName.unflattenFromString(intent.getStringExtra(k)) : null;
                    if (cn == null) continue;
                    Prefs.setCarApp(c, cn, k.equals("choose"));
                    Stretch.sync(c);
                    Log.i(TAG, "headless: " + k + " " + cn.flattenToShortString() + "; stretched by app: " + Prefs.stretchedApps(c));
                    return;
                }
                // --ez stretch true|false: the setting "Stretch portrait apps" (Android 15+); a
                // display that is up is made again, so pass --es app to open the app on it again.
                // With --ez prefonly true only the setting changes: a Mirror (the preview, the car)
                // picks it up at its next sync, as after the menu.
                if (intent.hasExtra("stretch")) {
                    boolean on = intent.getBooleanExtra("stretch", true);
                    Prefs.setStretchPortrait(c, on);
                    Stretch.sync(c);
                    if (intent.getBooleanExtra("prefonly", false)) {
                        Mirror.settingsChanged();
                        Log.i(TAG, "headless: stretch portrait apps " + on + " (setting only)");
                        return;
                    }
                    Log.i(TAG, "headless: stretch portrait apps " + on + ": display " + s.stretchPortrait(on));
                }
                // --ez phoneon true: the setting "Keep the phone's screen on"
                if (intent.hasExtra("phoneon")) s.phoneScreenOn(intent.getBooleanExtra("phoneon", false));
                // --ez fights true: ask whether the flicker guard gave up darkening the phone
                if (intent.getBooleanExtra("fights", false)) {
                    Log.i(TAG, "headless: phone screen fights: " + s.phoneScreenFights() + " (" + s.info() + ")");
                    return;
                }
                // --ez keyboard true: press the keyboard button, as the car's action strip does
                if (intent.getBooleanExtra("keyboard", false)) {
                    Log.i(TAG, "headless: keyboard button: " + s.toggleKeyboard());
                    return;
                }
                // --ez close true: the navigation bar's Close (removes the tasks on the display)
                if (intent.getBooleanExtra("close", false)) {
                    Log.i(TAG, "headless: close: " + s.closeApp());
                    return;
                }
                if (intent.getBooleanExtra("stop", false)) {
                    s.close();
                    Log.i(TAG, "headless: display closed");
                    return;
                }
                int id = s.showHeadless(intent.getIntExtra("w", 1280), intent.getIntExtra("h", 480),
                        intent.getIntExtra("dpi", 160));
                Log.i(TAG, "headless: " + (id < 0 ? s.lastError() : s.info() + ", phone group " + s.phoneGroup()));
                String app = intent.getStringExtra("app");
                ComponentName cn = app == null ? null : ComponentName.unflattenFromString(app);
                if (id >= 0 && cn != null) Log.i(TAG, "headless: launch " + app + ": " + s.launch(cn));
                // like a car surface: keep the phone awake and dark (PhonePower)
                if (id >= 0) s.keepRunning(intent.getBooleanExtra("keep", true));
            } catch (Exception e) {
                Log.w(TAG, "headless failed", e);
            } finally {
                result.finish();
            }
        }, "anyauto-headless").start();
    }
}
