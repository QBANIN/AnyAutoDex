package pl.qbanin.anyautodex;

/**
 * Which size touch lands on, for {@code DisplayService.inputSize()}: the
 * display {@code inputTarget()} picked, at its <i>real</i> logical size.
 * The "Desktop" display (1600x900 on the test phone) and the WFD stream
 * pipe (1920x1080) are different displays, so each takes its own size; the
 * configured {@code dexW}/{@code dexH} is the stream's requested size and
 * matches neither reliably. An unknown size is {-1, -1} so the caller
 * falls back to the effective size, never to a stale Prefs value.
 */
public final class DexInputSize {
    private DexInputSize() {}

    public static int[] pick(int targetId, int desktopId, int streamId,
                             int[] desktopSize, int[] streamSize,
                             int fallbackW, int fallbackH) {
        if (targetId < 0) return new int[]{-1, -1};
        if (targetId == desktopId) return valid(desktopSize) ? desktopSize : new int[]{-1, -1};
        if (targetId == streamId) return valid(streamSize) ? streamSize : new int[]{-1, -1};
        return new int[]{fallbackW, fallbackH};
    }

    private static boolean valid(int[] sz) {
        return sz != null && sz.length >= 2 && sz[0] > 0 && sz[1] > 0;
    }
}
