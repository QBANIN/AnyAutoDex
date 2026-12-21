package pl.qbanin.anyautodex;

/**
 * Where a drag that arrives without a finger position starts: the last tap, or
 * nowhere (the caller falls back to the centre of the visible area).
 *
 * <p>The car only reports a tap position plus scroll <i>distances</i>, so a drag
 * has no press point of its own. A tap on a DeX window's title bar followed by a
 * swipe should grab that bar, not the middle of the screen: {@link Touch} records
 * every tap here and a new drag starts from it while it is still recent. Pure:
 * the clock is passed in, so it compiles and tests on a plain JVM (see
 * {@code tools/test.sh}).
 */
final class DragStart {
    /** How long a tap still counts as the next drag's grip point. */
    static final long TAP_WINDOW_MS = 1500;

    private float x, y;
    private long tapAt = -1; // no tap recorded yet

    void record(float x, float y, long nowMs) {
        this.x = x;
        this.y = y;
        tapAt = nowMs;
    }

    /** The area changed or the surface went away: the old tap point means nothing. */
    void clear() {
        tapAt = -1;
    }

    /** True when a tap within {@link #TAP_WINDOW_MS} is on record; read {@link #x()} / {@link #y()} only then. */
    boolean isRecent(long nowMs) {
        return tapAt >= 0 && nowMs >= tapAt && nowMs - tapAt <= TAP_WINDOW_MS;
    }

    float x() {
        return x;
    }

    float y() {
        return y;
    }
}
