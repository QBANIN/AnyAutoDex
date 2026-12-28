// DisplayService runs in a Shizuku-spawned process with the shell user's rights (uid 2000):
// it owns the virtual display the car screen shows, starts apps on it and injects input.
package pl.qbanin.anyautodex;

import android.content.ComponentName;
import android.view.MotionEvent;
import android.view.Surface;

interface IDisplayService {
    // Shizuku convention: destroy() must use this transaction id so unbind can stop it.
    void destroy() = 16777114;

    // Creates the virtual display, or keeps the existing one and gives it this surface and size.
    // surface may be null: the apps keep running, nothing is drawn. Returns the display id, or -1
    // (then lastError() says why).
    int show(in Surface surface, int width, int height, int dpi) = 1;

    // Starts the app's launcher activity on the display, or brings its task there.
    // Returns "ok" or the reason it failed.
    String launch(in ComponentName component) = 2;

    // A touch event in display pixels; the service sets the display id and injects it.
    oneway void touch(in MotionEvent event) = 3;

    // Key press (down + up) on the display, e.g. KEYCODE_BACK.
    oneway void key(int keyCode) = 4;

    // Releases the display. Its tasks move back to the phone screen.
    void close() = 5;

    // Display id, flags used and the last error, for the phone screen and logs.
    String lastError() = 6;
    String info() = 7;

    // Tests without a car ("headless car", Headless.java): the display draws into an ImageReader
    // of this process instead of a surface, and the newest frame is written about once a second to
    // /data/local/tmp/anyauto-headless.png. Returns the display id, or -1.
    int showHeadless(int width, int height, int dpi) = 8;

    // The car shows AnyAuto (true) or not (false). If the display shares the phone's display group
    // it sleeps with the phone, so the phone is kept awake with its own screen dark (PhonePower);
    // if it has a group of its own, the phone is left alone (DisplayService.applyPhoneMode).
    oneway void keepRunning(boolean on) = 9;

    // Where the keyboard opens: on the display itself (true, the car: nobody touches the dark
    // phone) or on the phone's screen (false: the preview, where a finger on the phone moves the
    // focus there and would close a keyboard on the display; or the car with the setting "On the
    // phone", which also keeps the phone's screen on). Default true. Kept for new displays.
    oneway void keyboardHere(boolean here) = 10;

    // The keyboard button: hides an open keyboard (Back), or opens it for the focused text field
    // (a tap on the field). Returns "shown", "hidden", "no field", "old android" (needs
    // Android 11) or "error: ...".
    String toggleKeyboard() = 11;

    // The setting "Keep the phone's screen on" (car only): the phone stays awake with its screen
    // on while the car shows AnyAuto, instead of dark or left alone (DisplayService.applyPhoneMode).
    oneway void phoneScreenOn(boolean on) = 12;

    // The flicker guard (PhonePower): true once this phone turned its screen back on by itself, or
    // fell asleep, when AnyAuto powered the screen off; its screen then stays on instead.
    boolean phoneScreenFights() = 13;

    // Closes the app on the display, like swiping it away in Recents: every task on the display
    // is removed. Returns "ok", "none" (nothing was open there) or the reason it failed.
    String closeApp() = 14;

    // The display's display group: 1 = the phone's (the phone is kept awake while the car shows
    // AnyAuto, its screen dark unless a setting keeps it on), 0 = its own (the phone is left
    // alone), -1 = no display yet.
    int phoneGroup() = 15;

    // The setting "Stretch portrait apps" (Android 16+): true = every app fills the display, also
    // portrait-only ones; false = those stand upright in a column in the middle. Android reads it
    // only when it makes a display, so a change while a display is up makes a new one on the same
    // surface (its apps move to the phone for a moment: open the app again). Returns the display
    // id, which then differs from the old one; -1 = no display yet. Kept for new displays.
    int stretchPortrait(boolean on) = 16;

    // Android 15, which has no such switch for a display: Android's own per-app override
    // OVERRIDE_ANY_ORIENTATION_TO_USER, put on the apps in put and taken off those in remove
    // (package names). It counts only on screens that ignore apps' orientation (the car's, not
    // the phone's own), and only for activities started after it is set. Returns "ok" or the error.
    String stretchApps(in String[] put, in String[] remove) = 17;

    // Samsung DeX without a computer (Dex.java): the phone's wifi display stack connects to
    // itself over the loopback and system_server makes a DeX display. Returns its display id,
    // or -1 (lastError() then says why: not a samsung device, no dex api, one ui too old,
    // rtsp port busy, handshake timeout, display not found).
    // The caller binds a loopback socket on videoPort and decodes the DeX display's video from it
    int startDeX(int width, int height, int dpi, int videoPort) = 18;

    // Ends the session: closes the rtsp socket, releases the udp ports and disconnects the
    // wifi display, so the DeX display goes away.
    void stopDeX() = 19;

    // A character typed on the phone's on-screen keyboard (ControlModeActivity): down + up is
    // not needed, one ACTION_MULTIPLE event carries it (the focused field inserts it).
    oneway void keyChar(int unicodeChar) = 25;

    // The session state: "off", "starting", "active" or "stopped".
    String dexState() = 20;

    // The activity resumed on the DeX display, as "pkg/.act"; "" when none or unknown.
    String dexTopApp() = 21;

    // Starts the component (as "pkg/.act") on the DeX display. Returns "ok" or the reason.
    String launchDexApp(String component) = 22;

    // One key event from the phone's (e.g. Bluetooth) keyboard: down or up, its meta state and
    // repeats kept, injected on the display the input goes to right now.
    oneway void keyEvent(in KeyEvent event) = 23;

    // The size in pixels of the display the input goes to right now (the DeX display while its
    // session is active, otherwise the virtual display), width and height, or -1, -1 when there
    // is no display.
    int[] inputSize() = 24;

    // The size in pixels of the display the stream actually carries (the WFD display's
    // logical size), or -1, -1 when there is no DeX session. Falls back to the
    // configurable dexW/dexH when the display size is unknown.
    int[] streamSize() = 28;

    // Which display the next touch/key events belong to. The UI side knows what it is
    // showing (the virtual display's own content in "Apps" mode, the DeX desktop's
    // stream in "dex" mode) and says it here: -1 = let the service decide (by the
    // session's state), 0 = the service's own virtual display, regardless of it.
    oneway void inputDisplay(int displayId) = 26;

    // Installs an APK (a new build of this app) by handing it to the system installer
    // (com.google.android.packageinstaller) as a VIEW intent from this shell process,
    // with the installer named as Google Play, so dumpsys records packageSource=3,
    // originatingPackageName=com.android.shell and
    // initiatingPackageName=com.google.android.packageinstaller — the King Installer
    // result. The user taps Install in the installer dialog; returns "ok" once the
    // dialog opens, or the error.
    String installApk(in String path) = 27;

    // The top DeX window's bounds "left,top,right,bottom,W,H", or "" (PRIV-294 snap).
    String dexWindowBounds() = 29;

    // Snaps the top DeX window to the slot for ratio ("2:1"/"1:2"/"1:1") and side
    // (0 = left, 1 = right): "ok" (resized), "move-only", "fullscreen" or "error: ...".
    String snapDexWindow(String ratio, int side) = 30;

    // Clamps the top DeX window so at least 48 dp stays on the display: "clamped" or "".
    String clampDexWindow(int dpi) = 31;

    // PRIV-298 voice: tasks on the DeX display as "pkg|taskId|l,t,r,b;pkg|..." (freeform only).
    String dexTasks() = 32;
    // PRIV-298: launch a component on the DeX display ("ok" or reason). Alias of launchDexApp.
    String dexLaunch(String component) = 33;
    // PRIV-298: tap at display pixels on the DeX display: "ok" or reason.
    String dexTap(int x, int y) = 34;
    // PRIV-298: swipe on the DeX display: "ok" or reason.
    String dexSwipe(int x1, int y1, int x2, int y2, int durationMs) = 35;
    // PRIV-298: type text: ASCII via `input text`, Polish via Accessibility ACTION_SET_TEXT.
    String dexTypeText(String text) = 36;
    // PRIV-298: force-stop a package on the DeX display ("*" = all tasks there): "ok" or reason.
    String dexCloseApp(String pkg) = 37;
    // PRIV-298: resize/move the top freeform DeX window: "ok" or reason.
    String dexResizeWindow(int left, int top, int right, int bottom) = 38;
    // PRIV-298: resumed activity on the DeX display ("pkg/.act" or "").
    String dexForeground() = 39;
}
