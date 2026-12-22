package pl.qbanin.anyautodex;

import android.graphics.Rect;
import android.os.Handler;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;

/**
 * Turns the car's surface gestures back into touch streams for the virtual display.
 *
 * <p>Android Auto does not pass raw touches to a navigation app: it runs its own gesture
 * detector and calls {@code SurfaceCallback} with a tap position, scroll <i>distances</i>
 * (previous minus current, as {@code GestureDetector}), a fling velocity and pinch steps, but no
 * finger position for drags. So:
 * <ul>
 * <li><b>tap</b>: down and up at the point, {@value #TAP_MS} ms apart;</li>
 * <li><b>scroll</b>: one finger put down at the centre of the visible area — or,
 *     at the last tap ({@link DragStart}), so a tap on a DeX window's title bar
 *     followed by a swipe grabs the bar, and the grip follows the window as it
 *     moves so the next swipe grabs it again; a drag started from an explicit
 *     press point (the phone preview's {@code GestureDetector} {@code e1}) starts
 *     there instead. First moved past the touch slop in the scroll direction
 *     (views subtract the slop, so no distance is lost), then by every distance;
 *     lifted {@value #DRAG_END_MS} ms after the last step, or at the edge of
 *     the display (the next step starts a new drag from the grip's new place);</li>
 * <li><b>fling</b>: a few fast moves at the given velocity, then up, so the app's VelocityTracker
 *     sees the fling;</li>
 * <li><b>scale</b>: two fingers around the focus, their distance multiplied by each factor,
 *     lifted {@value #PINCH_END_MS} ms after the last step.</li>
 * </ul>
 * Everything runs on the handler's thread, in order; each new gesture first ends the one before.
 */
public final class Touch {
    interface Sink {
        /** Takes the event (and recycles it). */
        void inject(MotionEvent e);
    }

    static final long TAP_MS = 40;
    static final long LONG_CLICK_MS = 550; // just over the view's 500 ms long-press timeout
    static final long DRAG_END_MS = 150;
    static final long PINCH_END_MS = 200;
    private static final long FLING_STEP_MS = 8;
    private static final int FLING_STEPS = 4;

    private static final int IDLE = 0, TAP = 1, DRAG = 2, PINCH = 3;

    private final Handler h;
    private final Sink sink;
    private int width = 1, height = 1;
    private float slop = 10, cx, cy; // slop in px; centre of the visible area
    private float sx = 1f, sy = 1f; // input space (the car's content rect) -> display space
    private float ox, oy; // display-space shift for absolute points (letterbox fit); deltas use sx/sy only
    private int mode = IDLE;
    private int gen; // gesture number, so stale fling steps stop
    private long downTime;
    private float x, y;     // finger (tap/drag) or pinch focus
    private float span;     // half the distance between the pinch fingers
    private final DragStart dragStart = new DragStart(); // last tap, for a drag's start point
    private boolean gripActive; // this drag started at the grip: moveBy advances it with the window
    private float movedX, movedY; // actual (clamped) delta of the last moveBy
    private final Runnable end = this::endNow;
    private final MotionEvent.PointerProperties[] props = {new MotionEvent.PointerProperties(),
            new MotionEvent.PointerProperties()};
    private final MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords(),
            new MotionEvent.PointerCoords()};

    Touch(Handler h, Sink sink) {
        this.h = h;
        this.sink = sink;
        for (int i = 0; i < 2; i++) {
            props[i].id = i;
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i].pressure = 1;
            coords[i].size = 1;
        }
    }

    /** Display size and dpi, and the part of it the car does not cover with its own buttons. */
    void area(int w, int hgt, int dpi, Rect visible, int srcW, int srcH) {
        h.post(() -> {
            beginArea(w, hgt, dpi, visible);
            ox = 0;
            oy = 0;
            sx = srcW > 0 ? (float) width / srcW : 1f;
            sy = srcH > 0 ? (float) height / srcH : 1f;
        });
    }

    /**
     * DeX mode: {@code w}/{@code hgt} is the display touch lands on, but the video in
     * {@code srcW}/{@code srcH} is a fit of that display into the {@code streamW}x{@code streamH}
     * stream (letterboxed), so absolute points undo the fit like {@link FitMap} while deltas
     * only scale. Without this a tap lands shifted by the letterbox bars.
     */
    void areaFit(int w, int hgt, int streamW, int streamH, int dpi, int srcW, int srcH) {
        h.post(() -> {
            beginArea(w, hgt, dpi, null);
            float[] f = FitMap.affine(srcW, srcH, streamW, streamH, width, height);
            sx = f[0];
            ox = f[1];
            sy = f[2];
            oy = f[3];
        });
    }

    private void beginArea(int w, int hgt, int dpi, Rect visible) {
        endNow();
        dragStart.clear();
        width = Math.max(1, w);
        height = Math.max(1, hgt);
        slop = 10f * dpi / 160f; // a bit over ViewConfiguration's 8 dp touch slop
        Rect r = visible != null && !visible.isEmpty() ? visible : new Rect(0, 0, width, height);
        cx = clampX(r.exactCenterX());
        cy = clampY(r.exactCenterY());
    }

    private float toX(float px) {
        return clampX(px * sx + ox);
    }

    private float toY(float py) {
        return clampY(py * sy + oy);
    }

    public void click(float px, float py) {
        h.post(() -> {
            endNow();
            x = toX(px);
            y = toY(py);
            dragStart.record(x, y);
            begin(TAP);
            h.postDelayed(end, TAP_MS);
        });
    }

    /** A press held long enough for the app's long-press (its context menu) at the point. */
    public void longClick(float px, float py) {
        h.post(() -> {
            endNow();
            x = toX(px);
            y = toY(py);
            dragStart.record(x, y);
            h.postDelayed(end, LONG_CLICK_MS);
        });
    }

    public void scroll(float dx, float dy) {
        scroll(dx, dy, false, 0, 0);
    }

    /** A scroll whose press point is known (the preview's {@code e1}); a new drag starts there. */
    public void scroll(float dx, float dy, float ox, float oy) {
        scroll(dx, dy, true, ox, oy);
    }

    private void scroll(float dx, float dy, boolean hasOrigin, float ox, float oy) {
        h.post(() -> {
            if (mode != DRAG) {
                if (hasOrigin) startDrag(-dx * sx, -dy * sy, ox, oy);
                else startDrag(-dx * sx, -dy * sy);
            }
            h.removeCallbacks(end);
            if (moveBy(-dx * sx, -dy * sy)) endNow();
            else h.postDelayed(end, DRAG_END_MS);
            advanceGrip();
        });
    }

    public void fling(float vx, float vy) {
        fling(vx, vy, false, 0, 0);
    }

    /** A fling whose press point is known (the preview's {@code e1}); a new drag starts there. */
    public void fling(float vx, float vy, float ox, float oy) {
        fling(vx, vy, true, ox, oy);
    }

    private void fling(float vx, float vy, boolean hasOrigin, float ox, float oy) {
        h.post(() -> {
            if (mode != DRAG) {
                if (hasOrigin) startDrag(vx * sx, vy * sy, ox, oy);
                else startDrag(vx * sx, vy * sy);
            }
            h.removeCallbacks(end);
            flingStep(gen, vx * sx, vy * sy, 0);
        });
    }

    public void scale(float fx, float fy, float factor) {
        h.post(() -> {
            if (factor <= 0 || Float.isNaN(factor)) return;
            if (mode != PINCH) {
                endNow();
                dragStart.clear();
                x = toX(fx);
                y = toY(fy);
                span = Math.max(slop * 4, Math.min(width, height) / 8f);
                begin(PINCH);
            }
            x = toX(fx);
            y = toY(fy);
            span = Math.max(slop, Math.min(span * factor, Math.max(width, height) / 2f));
            emit2(MotionEvent.ACTION_MOVE);
            h.removeCallbacks(end);
            h.postDelayed(end, PINCH_END_MS);
        });
    }

    /**
     * One mouse-wheel event at (x, y): {@code v} notches vertically (positive scrolls up, as
     * {@code AXIS_VSCROLL}) and {@code h} horizontally (positive scrolls right). Views scroll by
     * their own wheel step, about 64 dp a notch. Unlike a drag, it can't turn into a tap.
     */
    static MotionEvent wheel(float x, float y, float v, float h) {
        MotionEvent.PointerProperties[] pp = {new MotionEvent.PointerProperties()};
        pp[0].id = 0;
        pp[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] pc = {new MotionEvent.PointerCoords()};
        pc[0].x = x;
        pc[0].y = y;
        pc[0].setAxisValue(MotionEvent.AXIS_VSCROLL, v);
        pc[0].setAxisValue(MotionEvent.AXIS_HSCROLL, h);
        long now = SystemClock.uptimeMillis();
        return MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, pp, pc, 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_MOUSE, 0);
    }
    /** The input -> display scale factors; the wheel builds its event in the car's space, so it scales too. */
    public float scaleX() {
        return sx;
    }

    public float scaleY() {
        return sy;
    }

    /** Lifts any finger now (e.g. when the surface goes away). */
    public void cancel() {
        h.post(() -> {
            endNow();
            dragStart.clear();
        });
    }

    // ------------------------------------------------------------------ handler thread only

    private void startDrag(float dirX, float dirY) {
        endNow();
        if (dragStart.has()) {
            x = dragStart.x();
            y = dragStart.y();
            gripActive = true;
        } else {
            x = cx;
            y = cy;
            gripActive = false;
        }
        beginDrag(dirX, dirY);
    }

    /** A drag from an explicit press point, in input space (scaled and clamped like a tap). */
    private void startDrag(float dirX, float dirY, float ox, float oy) {
        endNow();
        x = toX(ox);
        y = toY(oy);
        gripActive = false;
        beginDrag(dirX, dirY);
    }

    private void beginDrag(float dirX, float dirY) {
        begin(DRAG);
        float len = (float) Math.hypot(dirX, dirY);
        if (len > 0) moveBy(dirX / len * slop, dirY / len * slop);
    }

    private void flingStep(int g, float vx, float vy, int i) {
        if (g != gen || mode != DRAG) return;
        float dt = FLING_STEP_MS / 1000f;
        boolean done = moveBy(vx * dt, vy * dt) || i + 1 >= FLING_STEPS;
        advanceGrip();
        if (done) endNow();
        else h.postDelayed(() -> flingStep(g, vx, vy, i + 1), FLING_STEP_MS);
    }

    /** A grip drag moved the window: the title bar moved with the finger, so the grip follows. */
    private void advanceGrip() {
        if (gripActive) dragStart.move(movedX, movedY);
    }

    /** Moves the drag finger; true when it hit the display edge. */
    private boolean moveBy(float dx, float dy) {
        float ox = x, oy = y;
        x = clampX(x + dx);
        y = clampY(y + dy);
        movedX = x - ox;
        movedY = y - oy;
        emit1(MotionEvent.ACTION_MOVE);
        return x != ox + dx || y != oy + dy;
    }

    private void begin(int m) {
        gen++;
        mode = m;
        downTime = SystemClock.uptimeMillis();
        if (m == PINCH) {
            emit1(MotionEvent.ACTION_DOWN, x - span, y);
            emit2(MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT));
        } else {
            emit1(MotionEvent.ACTION_DOWN);
        }
    }

    private void endNow() {
        h.removeCallbacks(end);
        if (mode == PINCH) {
            emit2(MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT));
            emit1(MotionEvent.ACTION_UP, clampX(x - span), y);
        } else if (mode != IDLE) {
            emit1(MotionEvent.ACTION_UP);
        }
        mode = IDLE;
        gen++;
    }

    private void emit1(int action) {
        emit1(action, x, y);
    }

    private void emit1(int action, float px, float py) {
        coords[0].x = clampX(px);
        coords[0].y = clampY(py);
        send(action, 1);
    }

    private void emit2(int action) {
        coords[0].x = clampX(x - span);
        coords[0].y = y;
        coords[1].x = clampX(x + span);
        coords[1].y = y;
        send(action, 2);
    }

    private void send(int action, int pointers) {
        MotionEvent e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, pointers,
                props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        sink.inject(e);
    }

    private float clampX(float v) {
        return Math.max(0, Math.min(width - 1, v));
    }

    private float clampY(float v) {
        return Math.max(0, Math.min(height - 1, v));
    }
}
