package pl.qbanin.anyautodex;

/**
 * Maps a tap on the DeX preview surface to DeX display coordinates.
 *
 * <p>The decoded video is rendered "fill": it covers the whole view, keeping
 * its aspect ratio, so when the view is wider than the video the scaled
 * frame is cropped top and bottom (and vice versa). A linear map across the
 * whole view therefore lands high/low by the cropped amount — taps on a
 * window's title bar missed it by ~40 px on a 2142x1080 view showing a
 * 1600x900 stream. This undoes the cover scale and the centred crop.
 */
public final class CoverMap {
    private CoverMap() {}

    /** DeX x for a view x. Returns 0 when either size is not positive. */
    public static float mapX(float viewX, int viewW, int viewH, int displayW, int displayH) {
        if (viewW <= 0 || viewH <= 0 || displayW <= 0 || displayH <= 0) return 0;
        float scale = Math.max((float) viewW / displayW, (float) viewH / displayH);
        float cropX = (displayW * scale - viewW) / 2f;
        return (viewX + cropX) / scale;
    }

    /** DeX y for a view y. Returns 0 when either size is not positive. */
    public static float mapY(float viewY, int viewW, int viewH, int displayW, int displayH) {
        if (viewW <= 0 || viewH <= 0 || displayW <= 0 || displayH <= 0) return 0;
        float scale = Math.max((float) viewW / displayW, (float) viewH / displayH);
        float cropY = (displayH * scale - viewH) / 2f;
        return (viewY + cropY) / scale;
    }
}
