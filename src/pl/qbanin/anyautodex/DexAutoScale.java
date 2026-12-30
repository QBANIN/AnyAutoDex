package pl.qbanin.anyautodex;

import java.util.Locale;

/** Pure Auto-scale math (no Android types, so {@code tools/test.sh} covers it). */
public final class DexAutoScale {
    public static final double MIN = 0.5;
    public static final double MAX = 5.0;
    public static final double STEP = 0.1;
    public static final double DEFAULT = 1.0;
    /** Largest DeX display the system can plausibly make (matches TouchFit.isCarFitSize). */
    public static final int MAX_W = 3840;
    public static final int MAX_H = 2160;

    private DexAutoScale() {
    }

    /** Clamps to 0.5–5.0 and snaps to a 0.1 step; NaN falls back to the default. */
    public static double normalize(double scale) {
        if (Double.isNaN(scale)) return DEFAULT;
        double clamped = Math.min(MAX, Math.max(MIN, scale));
        return Math.round(clamped * 10.0) / 10.0;
    }

    /**
     * Detected car-screen size multiplied by the normalized scale, rounded per dimension,
     * then capped at {@link #MAX_W}×{@link #MAX_H} preserving aspect ratio. Each dimension
     * lands within 0.5 px of the exact product, so the aspect ratio is preserved within
     * 1 px of rounding; scale 1.0 reproduces the detected size exactly. Non-positive input
     * returns {@code {0, 0}}.
     */
    public static int[] scaledSize(int carW, int carH, double scale) {
        if (carW <= 0 || carH <= 0) return new int[]{0, 0};
        double s = normalize(scale);
        double w = carW * s, h = carH * s;
        // Cap at 3840x2160 preserving aspect: an uncapped 5.0x on a 1920 head unit made
        // a 9600x5400 display that applySize() silently failed to make.
        double cap = Math.min(1.0, Math.min(MAX_W / w, MAX_H / h));
        return new int[]{(int) Math.round(w * cap), (int) Math.round(h * cap)};
    }

    /** Auto scales the car size; any other profile keeps its fixed size, scale ignored. */
    public static int[] effectiveSize(boolean auto, int carW, int carH, double scale,
                                      int fixedW, int fixedH) {
        return auto ? scaledSize(carW, carH, scale) : new int[]{fixedW, fixedH};
    }

    /** Display label for a scale, e.g. "×1.0" (normalized, one decimal). */
    public static String label(double scale) {
        return String.format(Locale.US, "×%.1f", normalize(scale));
    }
}
