package pl.qbanin.anyautodex;

/**
 * The arithmetic {@link Touch} does before emitting a {@code MotionEvent}: clamping to
 * the display, the touch slop for a dpi, the input -&gt; display affine map, the pinch
 * geometry and the slop step a drag starts with. Pure: no Android types, so it
 * compiles and tests on a plain JVM (see {@code tools/test.sh}). Extracted from
 * {@code Touch} verbatim.
 */
public final class TouchMath {
    private TouchMath() {}

    /** Clamp {@code v} to the display's last valid pixel, {@code [0, size - 1]}. */
    public static float clamp(float v, int size) {
        return Math.max(0, Math.min(size - 1, v));
    }

    /** Touch slop in px: a bit over {@code ViewConfiguration}'s 8 dp. */
    public static float slopForDpi(int dpi) {
        return 10f * dpi / 160f;
    }

    /** Map an input-space point through {@code input * scale + offset}, clamped to the display. */
    public static float map(float input, float scale, float offset, int size) {
        return clamp(input * scale + offset, size);
    }

    /** The narrowest pinch gap in dp: apps ignore a pinch narrower than 27 mm (170 dp). */
    public static final int PINCH_MIN_DP = 200;
    /** The widest gap a grip spreads to, in dp: past this the fingers grip again. */
    public static final int PINCH_MAX_DP = 480;
    /** Pinch fingers stay this far inside the display, in dp (more at top/bottom: toolbars). */
    public static final float PINCH_EDGE_X_DP = 24, PINCH_EDGE_Y_DP = 64;
    /** First move past the apps' span slop, in dp (Android's is 16 dp). */
    public static final float PINCH_SLOP_DP = 24;
    /** ... or this part of the gap (Flutter: 5 %). */
    public static final float PINCH_SLOP_PART = 0.06f;
    /** Most zoom per frame, as a log factor. */
    public static final double PINCH_FRAME_STEP = Math.log(1.08);

    /**
     * The virtual display size {@code {width, height, dpi}} for a content rect of
     * {@code contentW} x {@code contentH} at {@code dpi} with target height
     * {@code targetH} (0 = the car native size). The aspect ratio is preserved and the dpi
     * scales with the size, so UI elements keep their size.
     */
    public static int[] virtualSize(int contentW, int contentH, int dpi, int targetH) {
        float scale = virtualScale(contentH, targetH);
        return new int[]{
                Math.max(1, Math.round(contentW * scale)),
                Math.max(1, Math.round(contentH * scale)),
                Math.max(1, Math.round(dpi * scale))};
    }

    /** The virtual-to-content scale for a target height (0 or no content: 1, car native). */
    public static float virtualScale(int contentH, int targetH) {
        return targetH > 0 && contentH > 0 ? (float) targetH / contentH : 1f;
    }

    /** The widest gap two fingers centred on {@code (px, py)} can have on the line {@code (vx, vy)}. */
    public static float pinchRoom(float px, float py, float vx, float vy,
                                  float edgeX, float edgeY, int width, int height) {
        float r = Float.MAX_VALUE;
        if (vx != 0) r = Math.min(r, Math.min(px - edgeX, width - 1 - edgeX - px) / Math.abs(vx));
        if (vy != 0) r = Math.min(r, Math.min(py - edgeY, height - 1 - edgeY - py) / Math.abs(vy));
        return Math.max(0, 2 * r);
    }

    /** The widest gap the display has on the line {@code (vx, vy)}. */
    public static float pinchWidest(float vx, float vy, float edgeX, float edgeY, int width, int height) {
        return pinchRoom((width - 1) / 2f, (height - 1) / 2f, vx, vy, edgeX, edgeY, width, height);
    }

    /** The narrowest pinch gap: the apps' minimum with a margin (less on a tiny display). */
    public static float pinchMinGap(float dp, float edgeX, float edgeY, int width, int height) {
        return Math.min(PINCH_MIN_DP * dp,
                pinchWidest(1, 0, edgeX, edgeY, width, height) / 3);
    }

    /** The widest gap a grip spreads to. */
    public static float pinchMaxGap(float dp, float minGap) {
        return Math.max(PINCH_MAX_DP * dp, minGap * 2);
    }

    /** The first move past the apps' span slop, for a grip starting at gap {@code down}. */
    public static float pinchSlop(float dp, float down) {
        return Math.max(PINCH_SLOP_DP * dp, PINCH_SLOP_PART * down);
    }

    /** One frame's worth of {@code pending} log zoom, capped at {@link #PINCH_FRAME_STEP}. */
    public static double pinchStep(double pending) {
        return Math.max(-PINCH_FRAME_STEP, Math.min(PINCH_FRAME_STEP, pending));
    }

    /** Clamp {@code v} to {@code [lo, hi]}; a range with {@code lo > hi} gives its middle. */
    public static float fit(float v, float lo, float hi) {
        return lo > hi ? (lo + hi) / 2 : Math.max(lo, Math.min(hi, v));
    }
    }

    /**
     * The first drag move: {@code slop} px along {@code (dx, dy)}, so the app's own slop
     * subtraction loses no distance. Returns {@code null} for a zero direction.
     */
    public static float[] slopStep(float dx, float dy, float slop) {
        float len = (float) Math.hypot(dx, dy);
        return len > 0 ? new float[]{dx / len * slop, dy / len * slop} : null;
    }
}
