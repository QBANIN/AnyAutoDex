package android.os;

import java.util.ArrayList;
import java.util.List;

/**
 * Plain-JVM stub of {@link Handler}: {@code post} runs at once, {@code postDelayed}
 * queues until {@link #advanceBy(long)} moves the virtual clock past its due time.
 * Only what {@code Touch} uses, plus the test-only {@link #advanceBy(long)}.
 */
public final class Handler {
    private static final class Task {
        final long due;
        final Runnable r;

        Task(long due, Runnable r) {
            this.due = due;
            this.r = r;
        }
    }

    private final List<Task> queue = new ArrayList<>();

    public Handler() {
        SystemClock.now = 0;
    }

    public boolean post(Runnable r) {
        r.run();
        return true;
    }

    public boolean postDelayed(Runnable r, long delayMillis) {
        queue.add(new Task(SystemClock.now + delayMillis, r));
        return true;
    }

    public boolean postAtTime(Runnable r, long uptimeMillis) {
        queue.add(new Task(uptimeMillis, r));
        return true;
    }

    public void removeCallbacks(Runnable r) {
        queue.removeIf(t -> t.r == r);
    }

    /** Moves the virtual clock and runs everything due, earliest first. */
    public void advanceBy(long ms) {
        SystemClock.now += ms;
        while (true) {
            Task next = null;
            for (Task t : queue) {
                if (t.due <= SystemClock.now && (next == null || t.due < next.due)) next = t;
            }
            if (next == null) return;
            queue.remove(next);
            next.r.run();
        }
    }
}
