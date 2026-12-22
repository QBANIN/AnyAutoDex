package pl.qbanin.anyautodex;

/**
 * The arithmetic {@link Touch} does before emitting a {@code MotionEvent}: clamping to
 * the display, the touch slop for a dpi, the input -&gt; display affine map, the pinch
 * span bounds and the slop step a drag starts with. Pure: no Android types, so it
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

    /** The pinch span (half the distance between the fingers) a pinch starts with. */
    public static float pinchSpanInitial(float slop, int width, int height) {
        return Math.max(slop * 4, Math.min(width, height) / 8f);
    }

    /** The pinch span after scaling by {@code factor}, bounded by the slop and half the larger side. */
    public static float pinchSpanNext(float span, float factor, float slop, int width, int height) {
        return Math.max(slop, Math.min(span * factor, Math.max(width, height) / 2f));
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
