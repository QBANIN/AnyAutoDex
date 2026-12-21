package pl.qbanin.anyautodex;

/**
 * Maps a tap on the DeX preview surface to DeX display (logical) coordinates.
 *
 * <p>Two stages, both measured on the S23: the decoded stream is rendered
 * into the {@code SurfaceView} filling the whole view (stretch, aspect
 * ignored), and the stream itself is a fit of the DeX desktop into the
 * configurable stream size — on the default 1280x800 stream the 16:9
 * desktop letterboxes with black bars top and bottom. A single linear
 * view-to-display map therefore lands taps ~40 display px high/low.
 * This maps view -&gt; stream (stretch), then undoes the centred fit
 * inside the stream. Taps in the letterbox bars clamp to the edge.
 */
public final class FitMap {
    private FitMap() {}

    /** Target x for a view x. Returns 0 when any size is not positive. */
    public static float mapX(float viewX, int viewW, int viewH, int streamW, int streamH,
                             int targetW, int targetH) {
        if (viewW <= 0 || viewH <= 0 || streamW <= 0 || streamH <= 0 || targetW <= 0 || targetH <= 0) return 0;
        float streamX = viewX / (float) viewW * streamW; // view fills the stream: stretch
        float scale = Math.min((float) streamW / targetW, (float) streamH / targetH); // fit inside stream
        float offset = (streamW - targetW * scale) / 2f;
        return clamp((streamX - offset) / scale, targetW);
    }

    /** Target y for a view y. Returns 0 when any size is not positive. */
    public static float mapY(float viewY, int viewW, int viewH, int streamW, int streamH,
                             int targetW, int targetH) {
        if (viewW <= 0 || viewH <= 0 || streamW <= 0 || streamH <= 0 || targetW <= 0 || targetH <= 0) return 0;
        float streamY = viewY / (float) viewH * streamH; // view fills the stream: stretch
        float scale = Math.min((float) streamW / targetW, (float) streamH / targetH); // fit inside stream
        float offset = (streamH - targetH * scale) / 2f;
        return clamp((streamY - offset) / scale, targetH);
    }

    private static float clamp(float v, int max) {
        return Math.max(0f, Math.min(v, max - 1f));
    }
}
