package pl.qbanin.anyautodex;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * Sends the phone's Bluetooth (or other hardware) keyboard and mouse to the car's display.
 *
 * <p>The system dispatches a Bluetooth keyboard's keys and a mouse's moves to the phone window
 * that has the focus, so while AnyAutoDex's screen is up they land in the activity: events whose
 * source is a keyboard or a mouse are forwarded to the display the input goes to right now (the
 * DeX display while its session is active, otherwise the virtual display) — the same targets the
 * touchpad and the on-screen keyboard use, so a Bluetooth device and a finger steer the same
 * cursor and type into the same field. Finger and software-keyboard events stay with the
 * activity, so the phone's own UI remains usable. When there is no display, nothing is consumed
 * and the phone keeps its own input.
 *
 * <p>A mouse position is scaled from the phone's screen to the display: the phone's top-left
 * corner is the display's top-left. The display's size is asked from the service and cached —
 * the service makes the display, so it knows it, and it changes rarely (a five-second re-ask
 * catches a change, e.g. the navigation bar going away).
 */
public final class BtInputBridge {
    private static final long SIZE_TTL_MS = 5000;
    private static final int PERMISSION_REQUEST = 4101;

    private static int sizeW, sizeH; // the input target's size in pixels, 0 = no display
    private static long sizeAt;      // when it was last asked
    private static volatile String lastDevice; // the last device that sent input here
    private static boolean asked;     // the Bluetooth permission was asked once this run

    private BtInputBridge() {
    }

    /** The name of the last keyboard or mouse that sent input through the bridge, or null. */
    public static String lastDeviceName() {
        return lastDevice;
    }

    /**
     * A key event from a physical (e.g. Bluetooth) keyboard. True when it went to the display
     * (the activity should consume it), false when the activity handles it.
     */
    public static boolean key(KeyEvent e, Activity a) {
        if ((e.getSource() & InputDevice.SOURCE_KEYBOARD) == 0) return false;
        IDisplayService s = Shell.service();
        if (s == null || !haveSize(s)) return false;
        askPermission(a);
        remember(e.getDevice());
        try {
            s.keyEvent(e);
            return true;
        } catch (RemoteException ex) {
            Shell.lost(s);
            sizeW = sizeH = 0;
            return false;
        }
    }

    /**
     * A mouse motion event (move, click, wheel) from a physical (e.g. Bluetooth) mouse. True
     * when it went to the display (the activity should consume it), false when the activity
     * handles it.
     */
    public static boolean mouse(MotionEvent e, Activity a) {
        // SOURCE_MOUSE (0x2002) shares bit 0x2 with SOURCE_TOUCHSCREEN (0x1002), so match the
        // full constant: a finger on the phone screen is not a mouse
        if ((e.getSource() & InputDevice.SOURCE_MOUSE) != InputDevice.SOURCE_MOUSE) return false;
        IDisplayService s = Shell.service();
        if (s == null || !haveSize(s)) return false;
        askPermission(a);
        remember(e.getDevice());
        float pw = a.getResources().getDisplayMetrics().widthPixels;
        float ph = a.getResources().getDisplayMetrics().heightPixels;
        MotionEvent.PointerProperties[] p = {new MotionEvent.PointerProperties()};
        p[0].id = 0;
        p[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] c = {new MotionEvent.PointerCoords()};
        c[0].x = e.getX() / pw * sizeW;
        c[0].y = e.getY() / ph * sizeH;
        float v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
        if (v != 0) c[0].setAxisValue(MotionEvent.AXIS_VSCROLL, v);
        float h = e.getAxisValue(MotionEvent.AXIS_HSCROLL);
        if (h != 0) c[0].setAxisValue(MotionEvent.AXIS_HSCROLL, h);
        MotionEvent m = MotionEvent.obtain(e.getDownTime(), SystemClock.uptimeMillis(), e.getAction(),
                1, p, c, e.getMetaState(), e.getButtonState(), 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            s.touch(m);
            return true;
        } catch (RemoteException ex) {
            Shell.lost(s);
            sizeW = sizeH = 0;
            return false;
        } finally {
            m.recycle();
        }
    }

    /** Asks for BLUETOOTH_CONNECT (Android 12+) again, e.g. from a retry button after a denial. */
    public static void request(Activity a) {
        if (Build.VERSION.SDK_INT < 31) return;
        if (a.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) return;
        a.requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, PERMISSION_REQUEST);
    }

    // ------------------------------------------------------------------ internals

    /** The input target's size from the service, cached; true when there is a display to send to. */
    private static boolean haveSize(IDisplayService s) {
        long now = SystemClock.uptimeMillis();
        if (now - sizeAt < SIZE_TTL_MS) return sizeW > 0; // a "no display" answer is cached too
        try {
            int[] sz = s.inputSize();
            sizeW = sz[0];
            sizeH = sz[1];
        } catch (RemoteException ex) {
            Shell.lost(s);
            sizeW = sizeH = 0;
        }
        sizeAt = now;
        return sizeW > 0 && sizeH > 0;
    }

    /** The device's name, for the source chip ("BT: <name>"). */
    private static void remember(InputDevice d) {
        if (d == null) return;
        try {
            lastDevice = d.getName();
        } catch (SecurityException ignored) {
            // no BLUETOOTH_CONNECT yet: the name comes with the next event after it is granted
        }
    }

    /** Android 12+: reading a Bluetooth device's name wants BLUETOOTH_CONNECT; ask once. */
    private static void askPermission(Activity a) {
        if (Build.VERSION.SDK_INT < 31 || asked) return;
        asked = true;
        request(a);
    }
}
