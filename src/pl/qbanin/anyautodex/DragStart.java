package pl.qbanin.anyautodex;

/**
 * Where a drag that arrives without a finger position starts: the last tap, or
 * nowhere (the caller falls back to the centre of the visible area).
 *
 * <p>The car only reports a tap position plus scroll <i>distances</i>, so a drag
 * has no press point of its own. A tap on a DeX window's title bar followed by a
 * swipe should grab that bar, not the middle of the screen: {@link Touch} records
 * every tap here and a new drag starts from it. The grip stays until another tap
 * replaces it or the area goes away — a time limit only lost the bar when the
 * driver paused between tap and swipe — and {@link #move(float, float)} follows
 * the window as the drag moves it, so the next swipe grabs the bar again at its
 * new place instead of the old one. Pure: no clock, so it compiles and tests on
 * a plain JVM (see {@code tools/test.sh}).
 */
final class DragStart {
    private float x, y;
    private boolean has;

    void record(float x, float y) {
        this.x = x;
        this.y = y;
        has = true;
    }

    /** The area changed or the surface went away: the old tap point means nothing. */
    void clear() {
        has = false;
    }

    /**
     * The display size changed: a grip is a point on the display, so it keeps its
     * relative place instead of being dropped — an area re-report in the middle
     * of a tap-then-swipe (the car re-says its stable area, a settings change
     * re-maps the touch) otherwise made the next swipe start from the centre.
     * Only a real size change moves it; an identical refit is a no-op.
     */
    void remap(int w, int h, int oldW, int oldH) {
        if (!has || oldW <= 0 || oldH <= 0 || w == oldW && h == oldH) return;
        x = x * w / oldW;
        y = y * h / oldH;
    }

    /** True when a tap point is on record; read {@link #x()} / {@link #y()} only then. */
    boolean has() {
        return has;
    }

    /** The finger (and the window it grabbed) moved by this much in display space. */
    void move(float dx, float dy) {
        if (has) {
            x += dx;
            y += dy;
        }
    }

    float x() {
        return x;
    }

    float y() {
        return y;
    }
}
