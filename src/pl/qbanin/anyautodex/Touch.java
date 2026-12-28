package pl.qbanin.anyautodex;

import android.graphics.Rect;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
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
 * <li><b>long-press</b>: down at the point, held {@value #LONG_CLICK_MS} ms (past the
 *     view's 500 ms long-press timeout), then up — so the app's context menu opens
 *     while the finger is still down. A scroll or fling first ends it early, and the
 *     point is recorded like a tap, so a drag after it grabs there (a window's title
 *     bar);</li>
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
 * <li><b>scale</b>: two fingers either side of the focus, never closer than {@value TouchMath#PINCH_MIN_DP} dp
 *     (apps ignore a pinch narrower than 27 mm, which is 170 dp on a virtual display), first
 *     moved past the apps' span slop in the pinch's direction, then apart or together by each
 *     factor. A pinch that spreads starts with the fingers close, one that closes starts with
 *     them up to {@value TouchMath#PINCH_MAX_DP} dp apart, along whichever line through the
 *     focus has the most room. Where they can't go further (the narrowest or widest gap, the
 *     edge of the display) they lift and grip again, as a hand would, and zoom on after
 *     {@value #PINCH_GRIP_MS} ms. A big step (a double tap's) is spread over a few frames.
 *     Scrolls and flings that come with a pinch are left out, since its focus already moves
 *     the fingers. Lifted {@value #PINCH_END_MS} ms after the last step.</li>
 * </ul>
 * Everything runs on the handler's thread, in order; each new gesture first ends the one before.
 */
public final class Touch {
    interface Sink {
        /** Takes the event (and recycles it). */
        void inject(MotionEvent e);
    }

    /** Called on the handler thread when a drag (window move) moves / lifts. */
    interface DragListener {
        void onDragMove(float x, float y);
        void onDragEnd(boolean pastSlop);
    }

    static final long TAP_MS = 40;
    static final long LONG_CLICK_MS = LongPress.DEFAULT_TIMEOUT_MS + 50;
    // 550 ms: the view's 500 ms long-press timeout plus 50 ms of handler slack,
    // so the finger is still down when the app's timer fires
    static final long DRAG_END_MS = 150;
    static final long PINCH_END_MS = 200;
    private static final long FLING_STEP_MS = 8;
    private static final int FLING_STEPS = 4;
    private static final long PINCH_FRAME_MS = 8;
    // a new grip's first move reaches the app in a frame of its own: the app's pinch starts with
    // the last move of that frame, so a zoom step in the same frame would be lost
    static final long PINCH_GRIP_MS = 50;
    // a display too small for the fingers: after this many grips without any zoom, the rest is dropped
    private static final int PINCH_DRY_GRIPS = 3;
    // a finger held still this long lifts without a fling (VelocityTracker forgets after 40 ms)
    private static final long HOLD_MS = 48;
    // the lines the pinch fingers can lie on: across, down, the two diagonals
    private static final float D = (float) Math.sqrt(0.5);
    private static final float[][] LINES = {{1, 0}, {0, 1}, {D, D}, {D, -D}};

    private static final int IDLE = 0, TAP = 1, DRAG = 2, PINCH = 3;

    private final Handler h;
    private final Sink sink;
    private int width = 1, height = 1;
    private boolean areaSet; // no area()/areaFit() yet: gestures drop, not clamp to (0, 0)
    private float dp = 1, slop = 10, cx, cy; // px per dp; slop in px; centre of the visible area
    private float sx = 1f, sy = 1f; // input space (the car's content rect) -> display space
    private float ox, oy; // display-space shift for absolute points (letterbox fit); deltas use sx/sy only
    private int mode = IDLE;
    private int gen; // gesture number, so stale fling steps stop
    private long downTime;
    private float x, y;     // finger (tap/drag) or pinch focus
    // pinch: the fingers lie on the line (ux, uy) through the focus (fx, fy), moved by
    // (pox, poy) when the focus is too near a corner for them, gap apart
    private float fx, fy, pox, poy, ux = 1, uy, gap;
    private double pending; // log of the zoom not yet passed on
    private int dry;        // grips in a row that left the fingers no room to zoom
    private int pinchDir = 1; // the pinch's direction: 1 apart, -1 together
    private long lastScale = -PINCH_END_MS;
    private long holdUntil; // a drag finger stays still until then, then the pinch starts
    private long zoomAt;    // a new grip zooms from then on
    private final DragStart dragStart = new DragStart(); // last tap, for a drag's start point
    private final LongPress hold = new LongPress(); // the synthesised long-press in flight
    private Runnable holdLift; // the delayed lift of a longClick; endNow() removes it
    private boolean gripActive; // this drag started at the grip: moveBy advances it with the window
    private float movedX, movedY; // actual (clamped) delta of the last moveBy
    private static final String TAG = "AnyAuto.touch";
    private DragListener dragListener;
    private boolean pastSlop; // a slop step moved this drag (beginDrag sets mode=DRAG even below slop)
    private final Runnable end = () -> endDrag();

    /** Lifts the gesture and reports a drag end (edge hit, fling end, or DRAG_END_MS). */
    private void endDrag() {
        boolean wasDrag = mode == DRAG;
        endNow();
        if (wasDrag && dragListener != null) dragListener.onDragEnd(pastSlop);
    }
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

    void setDragListener(DragListener l) { dragListener = l; }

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
        areaSet = true;
        endNow();
        dragStart.clear();
        width = Math.max(1, w);
        height = Math.max(1, hgt);
        dp = dpi / 160f;
        slop = TouchMath.slopForDpi(dpi); // a bit over ViewConfiguration's 8 dp touch slop
        Rect r = visible != null && !visible.isEmpty() ? visible : new Rect(0, 0, width, height);
        cx = clampX(r.exactCenterX());
        cy = clampY(r.exactCenterY());
    }

    private float toX(float px) {
        return TouchMath.map(px, sx, ox, width);
    }

    private float toY(float py) {
        return TouchMath.map(py, sy, oy, height);
    }

    public void click(float px, float py) {
        h.post(() -> {
            if (!areaSet) return;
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
            if (!areaSet) return;
            endNow();
            x = toX(px);
            y = toY(py);
            dragStart.record(x, y);
            // The ACTION_DOWN is the whole gesture: without it the scheduled lift
            // saw mode == IDLE and did nothing, so the app never saw a press at all.
            // The machine fires at the view's 500 ms; the lift waits LONG_CLICK_MS
            // (550 ms), so the finger is still down when the app's timer fires.
            hold.press(SystemClock.uptimeMillis(), x, y, slop, LongPress.DEFAULT_TIMEOUT_MS);
            begin(TAP);
            // Kept in a field: endNow() removes it, or a second longClick inside
            // the hold would leave the finger down — the first lift cancels the
            // second hold and the second lift then sees IDLE and does nothing.
            holdLift = () -> {
                holdLift = null;
                if (hold.release(SystemClock.uptimeMillis())) endDrag();
            };
            h.postDelayed(holdLift, LONG_CLICK_MS);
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
        long enteredAt = SystemClock.uptimeMillis(); // input -> frame budget (PRIV-294 D9)
        h.post(() -> {
            if (!areaSet) return;
            Log.d(TAG, "scroll in t=" + enteredAt + " dx=" + dx + " dy=" + dy
                    + " queue=" + (SystemClock.uptimeMillis() - enteredAt) + "ms");
            // Android Auto can scroll by the focus of a pinch: the pinch already moves with it
            if (pinchSteps()) return;
            if (mode == TAP && hold.pending()) {
                // A long-press finger that has only moved inside the slop is
                // still holding: no drag yet. Past the slop (cancelled before
                // firing, or dragging after it) fall through to a drag from
                // the press point, recorded by longClick like a tap.
                if (hold.moved(SystemClock.uptimeMillis(), x - dx * sx, y - dy * sy)
                        == LongPress.State.PENDING) return;
            }
            if (mode != DRAG) {
                if (hasOrigin) startDrag(-dx * sx, -dy * sy, ox, oy);
                else startDrag(-dx * sx, -dy * sy);
            }
            h.removeCallbacks(end);
            if (moveBy(-dx * sx, -dy * sy)) endDrag(); // edge hit: drag ends here, not at DRAG_END_MS
            else h.postDelayed(end, DRAG_END_MS);
            advanceGrip();
            if (mode == DRAG && dragListener != null) dragListener.onDragMove(x, y);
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
            if (!areaSet) return;
            if (pinchSteps()) return; // the last finger leaving a pinch
            if (mode != DRAG) {
                if (hasOrigin) startDrag(vx * sx, vy * sy, ox, oy);
                else startDrag(vx * sx, vy * sy);
            }
            h.removeCallbacks(end);
            flingStep(gen, vx * sx, vy * sy, 0);
        });
    }

    public void scale(float focusX, float focusY, float factor) {
        h.post(() -> {
            if (!areaSet) return;
            if (!(factor > 0) || Float.isInfinite(factor)) return;
            long now = SystemClock.uptimeMillis();
            if (mode != PINCH && now - lastScale > PINCH_END_MS) pending = 0; // a new pinch
            lastScale = now;
            fx = clampX(toX(focusX));
            fy = clampY(toY(focusY));
            pending += Math.log(factor);
            if (mode != PINCH && Math.abs(pending) < 1e-4) return; // no zoom yet: a drag goes on
            h.removeCallbacks(end);
            if (mode == DRAG) {
                // the two fingers' first moves came as scrolls: the drag finger stops (and any
                // fling steps with it), lifts once it has been still long enough, then the pinch
                if (holdUntil == 0) {
                    holdUntil = now + HOLD_MS;
                    gen++;
                }
            } else if (mode == TAP) {
                endNow();
            }
            pump();
        });
    }

    private final Runnable pump = this::pump;

    /**
     * A pinch is down, or about to be (its first moves came as a drag, now held still), and the
     * car still sends steps for it. Once those stop, a scroll is a new finger: it ends the pinch,
     * even one with zoom left to pass on.
     */
    private boolean pinchSteps() {
        return (mode == PINCH || holdUntil != 0)
                && SystemClock.uptimeMillis() - lastScale < PINCH_END_MS;
    }

    /** Passes on the zoom that is waiting, at most a frame's worth now and the rest frame by frame. */
    private void pump() {
        h.removeCallbacks(pump);
        if (holdUntil != 0) {
            if (SystemClock.uptimeMillis() < holdUntil) {
                h.postAtTime(pump, holdUntil);
                return;
            }
            holdUntil = 0;
            lift();
        }
        if (mode != PINCH) {
            if (Math.abs(pending) < 1e-4) return; // no zoom left, so no direction to grip for
            pinchDir = pending > 0 ? 1 : -1;
            grip();
        }
        h.removeCallbacks(end);
        h.postDelayed(end, PINCH_END_MS);
        if (SystemClock.uptimeMillis() < zoomAt) {
            h.postAtTime(pump, zoomAt);
            return;
        }
        double step = TouchMath.pinchStep(pending);
        pending -= step;
        zoom(step);
        if (Math.abs(pending) > 1e-6) h.postDelayed(pump, PINCH_FRAME_MS);
        else pending = 0;
    }

    /**
     * Moves the pinch fingers to the focus and changes their gap by e^step; where they can't go
     * that far, as far as they can, then they lift and grip again, and the rest waits for the
     * new grip.
     */
    private void zoom(double step) {
        float want = (float) (gap * Math.exp(step));
        float room = Math.min(maxGap(), room(fx + pox, fy + poy, ux, uy)), min = minGap();
        if (want >= min && want <= room) {
            gap = want;
            dry = 0;
            emit2(MotionEvent.ACTION_MOVE);
            return;
        }
        float edge = want > room ? room : min;
        if (want > room ? edge > gap : edge < gap) {
            step -= Math.log(edge / gap);
            gap = edge;
            dry = 0;
            emit2(MotionEvent.ACTION_MOVE);
        } else if (++dry >= PINCH_DRY_GRIPS) {
            dry = 0;
            pending = 0;
            return;
        }
        if (step > 0) pinchDir = 1;
        else if (step < 0) pinchDir = -1;
        lift();
        grip();
        pending += step;
    }

    /**
     * Puts two fingers down around the focus: close together for a pinch that spreads, wide apart
     * for one that closes, on the line with the most room (of those the display is long enough
     * for); then moves them past the apps' span slop, so the app's pinch starts there and every
     * step after {@link #PINCH_GRIP_MS} zooms it.
     */
    private void grip() {
        float best = -1, max = maxGap(), min = minGap();
        // a line the display is too short for leaves the fingers no room to zoom: they would lift
        // and grip again for ever (across always has room: minGap is at most a third of it)
        float need = (min + TouchMath.pinchSlop(dp, min)) * 1.5f;
        for (float[] l : LINES) {
            if (best >= 0 && pinchWidest(l[0], l[1]) < need) continue;
            float r = Math.min(max, room(fx, fy, l[0], l[1]));
            if (r > best * 1.1f) { // across, unless another line has clearly more room
                best = r;
                ux = l[0];
                uy = l[1];
            }
        }
        float widest = pinchWidest(ux, uy);
        float down = pinchDir > 0 ? min : Math.min(widest, Math.max(best, min * 1.5f));
        float pre = TouchMath.pinchSlop(dp, down);
        // room for the fingers to move: half as far again when spreading, down to the narrowest
        // gap when closing; near a corner, or over a bar at the top or bottom, the fingers'
        // middle moves inward to make it
        float reach = Math.min(widest, pinchDir > 0 ? (down + pre) * 1.5f : down);
        float ex = TouchMath.PINCH_EDGE_X_DP * dp, ey = TouchMath.PINCH_EDGE_Y_DP * dp;
        float hx = Math.abs(ux) * reach / 2, hy = Math.abs(uy) * reach / 2;
        pox = TouchMath.fit(fx, ex + hx, width - 1 - ex - hx) - fx;
        poy = TouchMath.fit(fy, ey + hy, height - 1 - ey - hy) - fy;
        gen++;
        mode = PINCH;
        downTime = SystemClock.uptimeMillis();
        gap = down;
        place();
        send(MotionEvent.ACTION_DOWN, 1);
        emit2(MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT));
        gap = down + pinchDir * pre;
        emit2(MotionEvent.ACTION_MOVE);
        zoomAt = downTime + PINCH_GRIP_MS;
    }

    /** The widest gap two fingers centred on (px, py) can have on the line (vx, vy). */
    private float room(float px, float py, float vx, float vy) {
        return TouchMath.pinchRoom(px, py, vx, vy,
                TouchMath.PINCH_EDGE_X_DP * dp, TouchMath.PINCH_EDGE_Y_DP * dp, width, height);
    }

    /** The widest gap the display has on the line (vx, vy). */
    private float pinchWidest(float vx, float vy) {
        return TouchMath.pinchWidest(vx, vy,
                TouchMath.PINCH_EDGE_X_DP * dp, TouchMath.PINCH_EDGE_Y_DP * dp, width, height);
    }

    /** The narrowest gap: apps' minimum scaling span with a margin (less on a tiny display). */
    private float minGap() {
        return TouchMath.pinchMinGap(dp,
                TouchMath.PINCH_EDGE_X_DP * dp, TouchMath.PINCH_EDGE_Y_DP * dp, width, height);
    }

    /** The widest gap a grip spreads to. */
    private float maxGap() {
        return TouchMath.pinchMaxGap(dp, minGap());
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
        pastSlop = false;
        float[] step = TouchMath.slopStep(dirX, dirY, slop);
        if (step != null) {
            pastSlop = true;
            moveBy(step[0], step[1]);
            advanceGrip(); // the grip follows even this first slop step
        }
    }

    private void flingStep(int g, float vx, float vy, int i) {
        if (g != gen || mode != DRAG) return;
        float dt = FLING_STEP_MS / 1000f;
        boolean done = moveBy(vx * dt, vy * dt) || i + 1 >= FLING_STEPS;
        advanceGrip();
        if (dragListener != null && mode == DRAG) dragListener.onDragMove(x, y);
        if (done) endDrag();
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
        emit1(MotionEvent.ACTION_DOWN);
    }

    /** Ends the gesture: lifts any finger, drops a zoom still waiting. */
    private void endNow() {
        h.removeCallbacks(end);
        h.removeCallbacks(pump);
        h.removeCallbacks(holdLift);
        holdLift = null;
        pending = 0;
        holdUntil = 0;
        hold.cancel();
        lift();
    }

    private void lift() {
        if (mode == PINCH) {
            emit2(MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT));
            emit1(MotionEvent.ACTION_UP, coords[0].x, coords[0].y);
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
        place();
        send(action, 2);
    }

    /** The pinch fingers' coordinates: gap apart on the line through the (moved) focus. */
    private void place() {
        float mx = fx + pox, my = fy + poy, hx = ux * gap / 2, hy = uy * gap / 2;
        coords[0].x = clampX(mx - hx);
        coords[0].y = clampY(my - hy);
        coords[1].x = clampX(mx + hx);
        coords[1].y = clampY(my + hy);
    }

    private void send(int action, int pointers) {
        long now = SystemClock.uptimeMillis();
        MotionEvent e = MotionEvent.obtain(downTime, now, action, pointers,
                props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP) {
            // gestureLen = whole gesture so far (UP) / 0 (DOWN); queue latency is the
            // scroll-in log above, the frame timestamp is DexStream/Compositor's (D9)
            Log.d(TAG, "send action=" + action + " t=" + now + " gestureLen=" + (now - downTime) + "ms");
        }
        sink.inject(e);
    }

    private float clampX(float v) {
        return TouchMath.clamp(v, width);
    }

    private float clampY(float v) {
        return TouchMath.clamp(v, height);
    }
}
