package pl.qbanin.anyautodex;

/** Pure start-decision logic for {@link DexSession} (Android-free, covered by tools/test.sh).
 *  The 60 s start timeout must be checked before the pendingStart wait, and a valid
 *  surface must clear pendingStart, or a restart after a deferred start hangs forever. */
public final class DexStart {
    private DexStart() {}

    /** Auto start with no usable car surface yet: wait instead of starting on the default size. */
    public static boolean deferForSurface(boolean resolutionAuto, boolean hasValidSurface) {
        return resolutionAuto && !hasValidSurface;
    }

    /** Start timed out: startedAt > 0 and more than timeoutMs elapsed. */
    public static boolean timedOut(long startedAt, long now, long timeoutMs) {
        return startedAt > 0 && now - startedAt > timeoutMs;
    }
}
