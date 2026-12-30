package pl.qbanin.anyautodex;

/**
 * Pure geometry for snapping DeX windows to the display sides (PRIV-293).
 * No Android types, so it compiles and tests on a plain JVM (see {@code tools/test.sh}).
 *
 * <p>All proportions come from the live virtual-display width {@code W} at snap time, never
 * from a hard-coded size. The ratio defines <b>slots</b>, not the dragged window's size:
 * dragging to the left edge puts the window in the left slot, to the right edge in the
 * right slot. Vertical bounds are always preserved. Mechanism (c)
 * ({@code IWindowManager}/{@code ActivityTaskManager}) is the only resize path; the
 * synthetic-drag fallback (a) only moves the window to the slot edge.
 */
public final class DexSnap {
    private DexSnap() {}

    /** Commit happens after {@link Touch#DRAG_END_MS} on finger lift; the ghost then
     *  holds for this long waiting for a confirming frame, then clears. */
    public static final long CONFIRM_TIMEOUT_MS = 300;
    /** Snap animation length (ease-out); skipped under reduced motion. */
    public static final long ANIM_MS = 150;
    /** Minimum visible strip of a window (caption / resize handle) after clamping. */
    public static final int MIN_VISIBLE_DP = 48;
    /** Extra distance past the threshold that disarms a target (hysteresis). */
    public static final int HYSTERESIS_DP = 16;

    public enum Side { NONE, LEFT, RIGHT }

    public enum Ratio {
        TWO_ONE("2:1", 2.0 / 3.0),
        ONE_TWO("1:2", 1.0 / 3.0),
        ONE_ONE("1:1", 0.5),
        SIXTEEN_NINE("16:9", 0.5),
        FULL("full", 1.0);

        final String key;
        /** The left slot's fraction of the display width. */
        final double leftFraction;

        Ratio(String key, double leftFraction) {
            this.key = key;
            this.leftFraction = leftFraction;
        }

        public String key() { return key; }

        /** Stored value (default {@link #ONE_ONE}) for an unknown or null key. */
        public static Ratio fromKey(String key) {
            for (Ratio r : values()) if (r.key.equals(key)) return r;
            return ONE_ONE;
        }

        /** The fraction of the display this side's slot takes, as "2/3", "1/3" or "1/2". */
        public String slotLabel(Side side) {
            if (this == SIXTEEN_NINE) return "16:9";
            if (this == FULL) return "full";
            if (side == Side.LEFT) return leftFraction > 0.5 ? "2/3" : leftFraction < 0.5 ? "1/3" : "1/2";
            if (side == Side.RIGHT) return leftFraction > 0.5 ? "1/3" : leftFraction < 0.5 ? "2/3" : "1/2";
            return "";
        }
    }

    /** Left slot width in px: {@code round(W * f)}; the right slot is {@code W - leftWidth}. */
    public static int leftWidth(int w, Ratio ratio) {
        if (w <= 0) return 0;
        return Math.max(0, Math.min(w, (int) Math.round(w * ratio.leftFraction)));
    }

    public static int rightWidth(int w, Ratio ratio) {
        return Math.max(0, w - leftWidth(w, ratio));
    }

    /** dp to px at {@code dpi} (160 dpi = 1 dp per px), rounded. */
    public static int dp(int dp, int dpi) {
        return Math.max(0, Math.round(dp * (dpi > 0 ? dpi / 160f : 1f)));
    }

    /**
     * Snap threshold {@code T} in px: {@code max(48 dp at the DeX display's density,
     * round(W / 16))}. At 1920 px / 240 dpi this is 120 px.
     */
    public static int threshold(int w, int dpi) {
        return Math.max(dp(MIN_VISIBLE_DP, dpi), Math.round(w / 16f));
    }

    /** Hysteresis release distance: {@code T + 16 dp}. */
    public static int releaseThreshold(int thresholdPx, int dpi) {
        return thresholdPx + dp(HYSTERESIS_DP, dpi);
    }

    /**
     * The side a window edge is near, or {@link Side#NONE}. Left is checked first,
     * so a window wider than the display arms the left side.
     */
    public static Side decide(int left, int right, int w, int thresholdPx) {
        if (w <= 0) return Side.NONE;
        if (left <= thresholdPx) return Side.LEFT;
        if (right >= w - thresholdPx) return Side.RIGHT;
        return Side.NONE;
    }

    /**
     * Stateful arming with hysteresis: once a side arms it stays armed until the
     * edge moves more than {@link #releaseThreshold} back inward, or {@link #reset()}.
     * One instance per drag.
     */
    public static final class ArmTracker {
        private Side armed = Side.NONE;

        public Side update(int left, int right, int w, int dpi) {
            int t = threshold(w, dpi);
            if (armed == Side.LEFT && left <= releaseThreshold(t, dpi)) return armed;
            if (armed == Side.RIGHT && right >= w - releaseThreshold(t, dpi)) return armed;
            armed = decide(left, right, w, t);
            return armed;
        }

        public void reset() { armed = Side.NONE; }
    }

    /**
     * The bounds a window gets when snapped to {@code side}: the slot for the ratio,
     * preserving {@code top}/{@code bottom}. Move-only fallback (mechanism (a)):
     * the window keeps its width and only moves to the slot edge.
     */
    public static int[] slotBounds(int w, Ratio ratio, Side side, int top, int bottom,
                                   boolean moveOnly, int currentLeft, int currentWidth) {
        if (side == Side.NONE || w <= 0) return new int[]{currentLeft, top, currentLeft + currentWidth, bottom};
        if (side == Side.LEFT) {
            int right = moveOnly ? Math.min(Math.max(0, currentWidth), w) : leftWidth(w, ratio);
            return new int[]{0, top, right, bottom};
        }
        int left = moveOnly ? w - Math.max(0, currentWidth) : w - rightWidth(w, ratio);
        if (moveOnly) left = Math.max(0, Math.min(left, w));
        return new int[]{left, top, w, bottom};
    }

    /** The slot for any ratio: 16:9 and full use the display height too; side ratios
     *  keep the dragged window's vertical bounds (see {@link #slotBounds}). */
    public static int[] slotFor(int w, int h, Ratio ratio, Side side, int top, int bottom,
                                boolean moveOnly, int currentLeft, int currentWidth) {
        if (ratio == Ratio.FULL) return new int[]{0, 0, w, h};
        if (ratio == Ratio.SIXTEEN_NINE) return sixteenNineBounds(w, h, side);
        return slotBounds(w, ratio, side, top, bottom, moveOnly, currentLeft, currentWidth);
    }

    /** A 16:9 window on the display: as large as the display allows, centred
     *  vertically, anchored to the chosen side (left for LEFT, right for RIGHT). */
    public static int[] sixteenNineBounds(int w, int h, Side side) {
        if (w <= 0 || h <= 0) return new int[]{0, 0, w, h};
        int width = Math.min(w, (int) Math.round(h * 16.0 / 9.0));
        int height = (int) Math.round(width * 9.0 / 16.0);
        int top = Math.max(0, (h - height) / 2);
        int left = side == Side.RIGHT ? w - width : 0;
        return new int[]{left, top, left + width, top + height};
    }

    /** The whole display. */
    public static int[] fullscreenBounds(int w, int h) { return new int[]{0, 0, w, h}; }

    /** A window covering the whole display never snaps (no caption, no handle). */
    public static boolean isFullscreen(int left, int top, int right, int bottom, int w, int h) {
        return w > 0 && h > 0 && left <= 0 && top <= 0 && right >= w && bottom >= h;
    }

    /** Snap only when enabled, not fullscreen, past the slop, and a side is armed. */
    public static boolean shouldSnap(boolean enabled, boolean fullscreen, boolean pastSlop, Side armed) {
        return enabled && !fullscreen && pastSlop && armed != Side.NONE;
    }

    /**
     * Clamp a window so at least {@link #MIN_VISIBLE_DP} dp of it stays on the
     * display (caption and resize handle reachable), keeping its size. Snap
     * independent: applied to every drag.
     */
    public static int[] clampWindow(int left, int top, int right, int bottom, int w, int h, int dpi) {
        int min = dp(MIN_VISIBLE_DP, dpi);
        int width = right - left, height = bottom - top;
        if (w <= 0 || h <= 0 || width <= 0 || height <= 0) return new int[]{left, top, right, bottom};
        int lo = -(width - min), hi = w - min;
        int nLeft = left < lo ? lo : left > hi ? hi : left;
        int loY = -(height - min), hiY = h - min;
        int nTop = top < loY ? loY : top > hiY ? hiY : top;
        return new int[]{nLeft, nTop, nLeft + width, nTop + height};
    }

    /** Ease-out factor for the 150 ms snap animation: 0 at {@code elapsedMs <= 0}, 1 past {@link #ANIM_MS}. */
    public static double easeOut(int elapsedMs) {
        if (elapsedMs <= 0) return 0;
        if (elapsedMs >= ANIM_MS) return 1;
        double t = elapsedMs / (double) ANIM_MS;
        return 1 - (1 - t) * (1 - t);
    }
}
