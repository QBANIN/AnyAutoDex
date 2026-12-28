package pl.qbanin.anyautodex;

/**
 * A finger held still on the display: whether it becomes a long-press (the app's
 * context menu) or a tap, and whether moving it turns a fired long-press into a
 * drag (a DeX window grabbed by its title bar) instead of cancelling it.
 *
 * <p>Pure: no Android types, no clock of its own (the caller passes the time), so
 * it compiles and tests on a plain JVM (see {@code tools/test.sh}). {@link Touch}
 * drives a synthesised long-press with it: {@code ACTION_DOWN} at the press, the
 * finger held past the view's 500 ms long-press timeout, then {@code ACTION_UP}.
 * Without the {@code DOWN} nothing ever fires, however long the finger waits.
 */
final class LongPress {
    /** Android's {@code ViewConfiguration} long-press timeout. */
    static final long DEFAULT_TIMEOUT_MS = 500;

    enum State {
        /** No press in progress. */
        IDLE,
        /** Pressed, still inside the timeout and the touch slop. */
        PENDING,
        /** Held past the timeout, still inside the slop: the app saw the long-press. */
        FIRED,
        /** Moved past the slop before the timeout: a tap or a plain drag, not a long-press. */
        CANCELLED,
        /** Moved past the slop after firing: drag the thing the long-press grabbed. */
        DRAGGING
    }

    private long downTime;
    private float x, y;
    private float slop;
    private long timeout;
    private State state = State.IDLE;

    /** A finger went down at (x, y); a previous press is forgotten. */
    void press(long now, float x, float y, float slop, long timeout) {
        downTime = now;
        this.x = x;
        this.y = y;
        this.slop = slop;
        this.timeout = timeout;
        state = State.PENDING;
    }

    /** True between the press and the timeout/slop decision, i.e. a hold is in flight. */
    boolean pending() {
        return state == State.PENDING;
    }

    /** True once the timeout elapsed inside the slop (or a drag followed it). */
    boolean fired() {
        return state == State.FIRED || state == State.DRAGGING;
    }

    /**
     * The timeout may have elapsed: fire when still pressed inside the slop.
     * Returns the current state; firing is sticky, so calling again keeps FIRED.
     */
    State check(long now) {
        if (state == State.PENDING && now - downTime >= timeout) state = State.FIRED;
        return state;
    }

    /**
     * The finger moved to (x, y): past the slop it cancels a pending long-press
     * and turns a fired one into a drag; inside the slop it may fire it.
     */
    State moved(long now, float x, float y) {
        if (state == State.IDLE || state == State.CANCELLED) return state;
        if (Math.hypot(x - this.x, y - this.y) > slop) {
            state = state == State.FIRED || state == State.DRAGGING ? State.DRAGGING : State.CANCELLED;
            return state;
        }
        return check(now);
    }

    /**
     * The finger lifted: true when it was a long-press (fired, or fired then
     * dragged), false for a tap or a cancelled press. Resets for the next press.
     */
    boolean release(long now) {
        boolean wasLong = fired() || check(now) == State.FIRED;
        state = State.IDLE;
        return wasLong;
    }

    /** The gesture went away (new gesture, area change): forget the press. */
    void cancel() {
        state = State.IDLE;
    }
}
