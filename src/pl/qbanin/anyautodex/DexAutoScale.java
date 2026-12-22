package pl.qbanin.anyautodex;

import java.util.Locale;

/** Pure Auto-scale math (no Android types, so {@code tools/test.sh} covers it). */
public final class DexAutoScale {
    public static final double MIN = 0.5;
    public static final double MAX = 5.0;
    public static final double STEP = 0.1;
    public static final double DEFAULT = 1.0;

    private DexAutoScale() {
    }

    /** Clamps to 0.5–5.0 and snaps to a 0.1 step; NaN falls back to the default. */
    public static double normalize(double scale) {
        if (Double.isNaN(scale)) return DEFAULT;
        double clamped = Math.min(MAX, Math.max(MIN, scale));
        return Math.round(clamped * 10.0) / 10.0;
    }

    /**
     * Detected car-screen size multiplied by the normalized scale, rounded per dimension.
     * Each dimension lands within 0.5 px of the exact product, so the aspect ratio is
     * preserved within 1 px of rounding; scale 1.0 reproduces the detected size exactly.
     */
    public static int[] scaledSize(int carW, int carH, double scale) {
        if (carW <= 0 || carH <= 0) return new int[]{carW, carH};
        double s = normalize(scale);
        return new int[]{(int) Math.round(carW * s), (int) Math.round(carH * s)};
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
