package android.os;

/** Plain-JVM stub: the virtual clock {@link Handler} advances in tests. */
public final class SystemClock {
    public static long now;

    private SystemClock() {}

    public static long uptimeMillis() {
        return now;
    }

    public static void sleep(long ms) {
        now += ms;
    }
}
