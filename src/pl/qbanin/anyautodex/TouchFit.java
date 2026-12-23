package pl.qbanin.anyautodex;

/**
 * Pure DeX touch geometry for a changed car surface (PRIV-98): which size touch lands on,
 * and the affine that maps car-content points onto it. No Android types, so
 * {@code tools/test.sh} covers it.
 *
 * <p>The live sizes always win: {@code MirrorSync} asks the service for the DeX desktop's
 * real size ({@code DisplayService.inputSize()}) and the stream's real size
 * ({@code DisplayService.streamSize()}). This class only supplies the fallback when the
 * service does not know yet, plus the mapping itself. The fallback is the <i>effective</i>
 * size — detected car size times the Auto scale in Auto mode — never the raw detected
 * size and never a {@code Prefs} size written for an earlier surface: a car-surface
 * change must not leave touch fitted to the previous resolution.
 */
public final class TouchFit {
    private TouchFit() {}

    /** A car surface an Auto start may use: the same landscape/range rule as {@code DexSession}. */
    public static boolean isCarFitSize(int w, int h) {
        return w >= 480 && w <= 3840 && h >= 320 && h <= 2160 && w > h;
    }

    /**
     * The size touch falls back to when the service has no live size yet: in Auto mode
     * with a valid car surface, the scaled effective size; otherwise the given fixed
     * fallback (a fixed profile, or the last effective size {@code DexSession} wrote).
     */
    public static int[] effectiveTouchSize(boolean auto, int[] carSize, double scale,
                                           int fallbackW, int fallbackH) {
        if (auto && carSize != null && carSize.length >= 2 && isCarFitSize(carSize[0], carSize[1]))
            return DexAutoScale.effectiveSize(true, carSize[0], carSize[1], scale, fallbackW, fallbackH);
        return new int[]{fallbackW, fallbackH};
    }

    /**
     * The affine {@code MirrorSync} hands to {@code Touch.areaFit}: content point
     * {@code p} maps to {@code clamp(p * s + o)} on the touch display, undoing the fit
     * of that display inside the stream. Recomputed from the current sizes on every
     * sync, so a resolution change needs no DeX session restart.
     */
    public static float[] affine(int srcW, int srcH, int streamW, int streamH,
                                 int touchW, int touchH) {
        return FitMap.affine(srcW, srcH, streamW, streamH, touchW, touchH);
    }

    /** Whether a touch fit {@code {touchW, touchH, streamW, streamH, srcW, srcH}} differs
     *  from the one last applied. An unchanged fit must not re-apply: {@code Touch.areaFit}
     *  clears the drag grip, so re-fitting on every sync lost the title bar between drags
     *  (PRIV-114). A null/short {@code last} (nothing applied yet) always counts as changed. */
    public static boolean fitChanged(int[] fit, int[] last) {
        if (fit == null || fit.length < 6 || last == null || last.length < 6) return true;
        for (int i = 0; i < 6; i++) if (fit[i] != last[i]) return true;
        return false;
    }
}
