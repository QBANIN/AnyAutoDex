package pl.qbanin.anyautodex;

/**
 * Validation of the cached DeX display ids (PRIV-114): a "Desktop" display
 * recreated by the system gets a new id (e.g. {@code virtual:android,1000,Desktop,2}
 * after {@code ,0}), so a cached id that is no longer in the live display
 * list must be dropped instead of winning every tap into the void.
 * Pure, Android-free, so {@code ./build.sh test} covers it.
 */
public final class DexDisplayCache {
    private DexDisplayCache() {}

    /** {@code cached} if it is still in {@code liveIds}, else -1. */
    public static int live(int cached, int[] liveIds) {
        if (cached < 0 || liveIds == null) return cached < 0 ? -1 : cached;
        for (int id : liveIds) if (id == cached) return cached;
        return -1;
    }

    /** {@code cached} unless {@code removedId} was the cached display. */
    public static int onRemoved(int cached, int removedId) {
        return cached == removedId ? -1 : cached;
    }

    /** Whether a throttled refresh is due at {@code now} (last <= 0 = never run). */
    /** Whether a throttled refresh is due at {@code now} (last <= 0 = never run). */
    public static boolean due(long now, long last, long intervalMs) {
        return last <= 0 || now - last >= intervalMs;
    }

    /** First live "Desktop" wins in a scan: keep {@code current} when it is still
     *  in {@code liveIds}, else take {@code candidate} (a new display, or the first
     *  one found when none is cached yet). */
    public static int desktop(int current, int candidate, int[] liveIds) {
        if (current >= 0 && liveIds != null) {
            for (int id : liveIds) if (id == current) return current;
        }
        return candidate;
    }
}
