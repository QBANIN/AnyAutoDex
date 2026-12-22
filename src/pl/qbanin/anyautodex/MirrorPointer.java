package pl.qbanin.anyautodex;

import android.graphics.Rect;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

/** The knob / touchpad pointer: pan mode, pointer buttons, edge scrolling and touchpad moves. */
final class MirrorPointer {
    private final Mirror host;

    // the pointer (knob and touchpad cars), sizes in dp: a nudge moves it one step, quick nudges
    // the same way up to POINTER_MAX_SPEED steps; at most a 48 dp touch target apart, so any
    // button can be reached
    private static final float POINTER_STEP_DP = 32;
    private static final int POINTER_MAX_SPEED = 4;
    private static final long POINTER_ACCEL_MS = 600;
    // a knob's nudge: along one axis, at least this far (touchpad finger distances are not)
    private static final float NUDGE_MIN_DP = 30;
    // a touchpad finger pushing this far past an edge scrolls once
    private static final float EDGE_PUSH_DP = 48;
    // an edge push scrolls this share of the app's height (or width)
    private static final float SCROLL_SHARE = 0.45f;
    // a press ends pan mode; wait this long before the tap, so leaving the screen cancels it
    private static final long PAN_CLICK_MS = 150;
    private static final long POINTER_HIDE_MS = 2000;
    // Android Auto's own idle time: after it, the end of pan mode is not a click
    private static final long PAN_IDLE_MS = 10_000;
    // the pointer keeps this far inside the screen, so its dot stays visible
    private static final float POINTER_INSET_DP = 4;
    // drives on which the car explains the pointer
    private static final int POINTER_TELL_TIMES = 3;

    final Runnable pointerClickTask = this::pointerClick;
    final Runnable hidePointerTask = this::hidePointer;
    final Runnable panIdleTask = this::panIdleNow;

    MirrorPointer(Mirror host) {
        this.host = host;
    }

    /** Re-show the pointer after a content change, if it was placed before. */
    void restorePointer() {
        if (host.px >= 0) showPointer(host.pointerShown);
    }

    boolean buttonsOn() {
        return host.buttonsOn;
    }

    void panMode(boolean on) {
        host.io.post(() -> {
            if (on == host.panning) return;
            host.panning = on;
            host.io.removeCallbacks(hidePointerTask);
            host.io.removeCallbacks(pointerClickTask);
            host.io.removeCallbacks(panIdleTask);
            if (on) {
                host.panTouched = false;
                panActive();
                host.pushX = host.pushY = 0;
                host.lastDir = -1;
                if (!Prefs.carKnob(host.context)) {
                    Prefs.setCarKnob(host.context);
                    host.knobFound = true;
                }
                showPointer(true);
                tellPointer(host.context.getString(R.string.car_pointer_pan));
            } else {
                if (!host.panTouched && !host.panIdle) host.io.postDelayed(pointerClickTask, PAN_CLICK_MS);
                else Log.d(Mirror.TAG, "pan mode ended without a click (" + (host.panIdle ? "idle" : "touch") + ")");
                host.io.postDelayed(hidePointerTask, POINTER_HIDE_MS);
                // the action strip gets Apps; refreshed only now, so pan mode isn't disturbed
                if (host.knobFound) {
                    host.knobFound = false;
                    host.main.post(host.listener::onMirrorChanged);
                }
            }
        });
    }

    void pointerButtons(boolean on) {
        host.buttonsOn = on;
        host.io.post(() -> {
            if (on == host.stepping) return;
            host.stepping = on;
            host.io.removeCallbacks(hidePointerTask);
            if (on) {
                host.lastDir = -1;
                wake();
                showPointer(true);
                tellPointer(host.context.getString(R.string.car_pointer_buttons));
            } else if (!host.panning) {
                showPointer(false);
            }
        });
    }

    void pointerStep(int dir) {
        host.io.post(() -> {
            if (!host.stepping || host.screen == null) return;
            wake();
            float d = 2 * NUDGE_MIN_DP * host.dpi / 160f;
            movePointer(dir == Mirror.RIGHT ? d : dir == Mirror.LEFT ? -d : 0, dir == Mirror.DOWN ? d : dir == Mirror.UP ? -d : 0);
        });
    }

    void pointerTap() {
        host.io.post(() -> {
            if (host.stepping) pointerClick();
        });
    }

    void wake() {
        if (host.car && host.pushedKeep) host.call(s -> s.keepRunning(true));
    }

    void panActive() {
        host.io.removeCallbacks(panIdleTask);
        host.io.postDelayed(panIdleTask, PAN_IDLE_MS);
        if (host.panIdle) {
            host.panIdle = false;
            showPointer(true);
        }
    }

    void panIdleNow() {
        if (!host.panning) return;
        host.panIdle = true;
        if (!host.stepping) showPointer(false);
    }

    void pointerClick() {
        if (host.screen == null || host.px < 0) return;
        Log.d(Mirror.TAG, "pointer click " + Math.round(host.px) + "," + Math.round(host.py));
        host.compositor.cursorPressed();
        host.tap(host.px, host.py);
    }

    void hidePointer() {
        if (!host.panning && !host.stepping) showPointer(false);
    }

    void showPointer(boolean on) {
        host.pointerShown = on;
        if (on) placePointer();
        if (host.px >= 0) host.compositor.cursor(host.px, host.py, on);
    }

    Rect pointerArea() {
        Rect r = new Rect(host.content);
        if (!host.navBar.isEmpty()) r.union(host.navBar);
        int in = Math.round(POINTER_INSET_DP * host.dpi / 160f);
        if (r.width() > 4 * in && r.height() > 4 * in) {
            r.inset(r.left <= 0 ? in : 0, r.top <= 0 ? in : 0);
            if (r.right >= host.screenW) r.right -= in;
            if (r.bottom >= host.screenH) r.bottom -= in;
        }
        return r;
    }

    void placePointer() {
        Rect a = pointerArea();
        if (a.isEmpty()) return;
        if (host.px < 0) {
            host.px = host.content.exactCenterX();
            host.py = host.content.exactCenterY();
        }
        host.px = MirrorGeometry.clamp(host.px, a.left, a.right - 1);
        host.py = MirrorGeometry.clamp(host.py, a.top, a.bottom - 1);
    }

    void movePointer(float dx, float dy) {
        Rect a = pointerArea();
        if (a.isEmpty()) return;
        if (host.panning) panActive();
        placePointer();
        float s = host.dpi / 160f;
        boolean nudge = (dx == 0) != (dy == 0) && Math.max(Math.abs(dx), Math.abs(dy)) >= NUDGE_MIN_DP * s;
        if (nudge) {
            int dir = dx > 0 ? Mirror.RIGHT : dx < 0 ? Mirror.LEFT : dy > 0 ? Mirror.DOWN : Mirror.UP;
            long now = SystemClock.uptimeMillis();
            host.streak = dir == host.lastDir && now - host.lastNudge < POINTER_ACCEL_MS ? Math.min(host.streak + 1, POINTER_MAX_SPEED - 1) : 0;
            host.lastDir = dir;
            host.lastNudge = now;
            if (!host.navBar.isEmpty() && navNudge(dir, POINTER_STEP_DP * s * (1 + host.streak), a)) {
                host.compositor.cursor(host.px, host.py, true);
                return;
            }
            boolean atEdge = dir == Mirror.RIGHT ? host.px >= a.right - 1 : dir == Mirror.LEFT ? host.px <= a.left
                    : dir == Mirror.DOWN ? host.py >= a.bottom - 1 : host.py <= a.top;
            if (atEdge) {
                edgeScroll(dir);
                return;
            }
            float step = POINTER_STEP_DP * s * (1 + host.streak);
            host.px = MirrorGeometry.clamp(host.px + Math.signum(dx) * step, a.left, a.right - 1);
            host.py = MirrorGeometry.clamp(host.py + Math.signum(dy) * step, a.top, a.bottom - 1);
        } else {
            float nx = host.px + dx, ny = host.py + dy;
            host.px = MirrorGeometry.clamp(nx, a.left, a.right - 1);
            host.py = MirrorGeometry.clamp(ny, a.top, a.bottom - 1);
            host.pushX = nx != host.px ? host.pushX + nx - host.px : 0;
            host.pushY = ny != host.py ? host.pushY + ny - host.py : 0;
            float limit = EDGE_PUSH_DP * s;
            if (Math.abs(host.pushY) >= limit) {
                edgeScroll(host.pushY > 0 ? Mirror.DOWN : Mirror.UP);
                host.pushY = 0;
            }
            if (Math.abs(host.pushX) >= limit) {
                edgeScroll(host.pushX > 0 ? Mirror.RIGHT : Mirror.LEFT);
                host.pushX = 0;
            }
        }
        host.compositor.cursor(host.px, host.py, true);
    }

    boolean navNudge(int dir, float step, Rect a) {
        int n = Compositor.navCount();
        boolean onBar = host.navBar.contains((int) host.px, (int) host.py);
        if (onBar) {
            int i = navButtonNear(host.py);
            if (dir == Mirror.UP || dir == Mirror.DOWN) {
                i = Math.max(0, Math.min(n - 1, i + (dir == Mirror.DOWN ? 1 : -1)));
                host.py = Compositor.navCentreY(host.navBar, host.navSkip, host.dpi, i);
            } else if (host.navRight ? dir == Mirror.LEFT : dir == Mirror.RIGHT) {
                host.px = MirrorGeometry.clamp(host.navRight ? host.navBar.left - step : host.navBar.right + step, a.left, a.right - 1);
            }
            return true;
        }
        if (dir != (host.navRight ? Mirror.RIGHT : Mirror.LEFT)) return false;
        float nx = host.px + (host.navRight ? step : -step);
        if (host.navRight ? nx < host.navBar.left : nx >= host.navBar.right) return false;
        host.px = host.navBar.exactCenterX();
        host.py = Compositor.navCentreY(host.navBar, host.navSkip, host.dpi, navButtonNear(host.py));
        return true;
    }

    int navButtonNear(float y) {
        int i = Compositor.navButton(host.navBar, host.navSkip, host.dpi, y);
        if (i >= 0) return i;
        return y < Compositor.navCentreY(host.navBar, host.navSkip, host.dpi, 0) ? 0 : Compositor.navCount() - 1;
    }

    void edgeScroll(int dir) {
        if (host.content.isEmpty()) return;
        boolean vertical = dir == Mirror.UP || dir == Mirror.DOWN;
        float notch = 64f * host.dpi / 160f;
        int n = Math.max(1, Math.round(SCROLL_SHARE * (vertical ? host.content.height() : host.content.width()) / notch));
        float x = vertical ? MirrorGeometry.clamp(host.px, host.content.left, host.content.right - 1) : host.content.exactCenterX();
        float y = vertical ? host.content.exactCenterY() : MirrorGeometry.clamp(host.py, host.content.top, host.content.bottom - 1);
        float v = dir == Mirror.DOWN ? -n : dir == Mirror.UP ? n : 0;
        float h = dir == Mirror.RIGHT ? n : dir == Mirror.LEFT ? -n : 0;
        float sx = host.touch.scaleX(), sy = host.touch.scaleY();
        Log.d(Mirror.TAG, "pointer scroll " + (vertical ? "v " + v : "h " + h));
        host.inject(Touch.wheel((x - host.content.left) * sx, (y - host.content.top) * sy, v * sy, h * sx));
    }

    void tellPointer(String how) {
        if (host.pointerTold || Prefs.pointerTold(host.context) >= POINTER_TELL_TIMES) return;
        host.pointerTold = true;
        Prefs.addPointerTold(host.context);
        host.say(how, true);
    }

    void touchpadMove(float fx, float fy) {
        host.io.post(() -> {
            if (host.screen == null || host.content.isEmpty()) return;
            float sens = Prefs.touchpadSensitivity(host.context);
            placePointer();
            Rect a = pointerArea();
            host.px = MirrorGeometry.clamp(host.px + fx * host.content.width() * sens, a.left, a.right - 1);
            host.py = MirrorGeometry.clamp(host.py + fy * host.content.height() * sens, a.top, a.bottom - 1);
            host.compositor.cursor(host.px, host.py, true);
        });
    }

    void touchpadClick() {
        host.io.post(() -> {
            if (host.screen == null) return;
            if (host.px < 0) placePointer();
            if (host.px < 0) return;
            host.compositor.cursorPressed();
            host.tap(host.px, host.py);
        });
    }

    void touchpadLongClick() {
        host.io.post(() -> {
            if (host.screen == null || host.content.isEmpty()) return;
            if (host.px < 0) placePointer();
            if (host.px < 0) return;
            host.touch.longClick(host.px - host.content.left, host.py - host.content.top);
        });
    }

    void touchpadCenter() {
        host.io.post(() -> {
            if (host.screen == null || host.content.isEmpty()) return;
            host.px = host.content.exactCenterX();
            host.py = host.content.exactCenterY();
            placePointer();
            host.compositor.cursor(host.px, host.py, true);
        });
    }
}
