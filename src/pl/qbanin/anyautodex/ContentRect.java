package pl.qbanin.anyautodex;

/**
 * The rect decisions {@link Mirror} makes from the car's stable / visible areas: the
 * full-screen and card expansions and how far the navigation bar's buttons start below
 * the view's top. Pure: rects are {@code int[]{left, top, right, bottom}} (exclusive
 * right/bottom, like {@code Rect}), so it compiles and tests on a plain JVM (see
 * {@code tools/test.sh}). Extracted from {@code Mirror} verbatim.
 */
public final class ContentRect {
    // A gap between the stable area and the screen's edge this small is only the margin
    // (12 px on the desktop head unit), not room for Android Auto's button.
    private static final int MARGIN_DP = 32, CARD_BAND_DP = 128;

    private ContentRect() {}

    /**
     * The setting "Full screen in the car": the app gets the whole surface, edge to edge.
     * A stable area narrower than 80% of the surface is a card, not the full-width view.
     */
    public static int[] fullScreen(int[] stable, int screenW, int screenH, int dpi) {
        if (stable[2] - stable[0] < screenW * 0.8f) return cardScreen(stable, screenW, screenH, dpi);
        return new int[]{0, 0, screenW, screenH};
    }

    /**
     * Full screen in a card (Android Auto's split screen, the app beside a media card):
     * the card goes out to the screen's edges where the gap is just the margin, and up
     * through the button's band at the top. Toward the other card it reaches as far past
     * its stable area as it does at the screen's edge.
     */
    public static int[] cardScreen(int[] s, int screenW, int screenH, int dpi) {
        int margin = Math.round(MARGIN_DP * dpi / 160f);
        int left = s[0], right = screenW - s[2];
        int[] r = s.clone();
        if (left <= margin) {
            r[0] = 0;
            if (right > margin) r[2] = s[2] + left;
        }
        if (right <= margin) {
            r[2] = screenW;
            if (left > margin) r[0] = s[0] - right;
        }
        if (screenH - s[3] <= margin) r[3] = screenH;
        if (s[1] <= Math.round(CARD_BAND_DP * dpi / 160f)) r[1] = 0;
        return r;
    }

    /**
     * How far below the top of the view {@code r} the navigation bar's buttons start, so
     * Android Auto's own button (floating over the full-width view) doesn't cover one:
     * below a column on the bar's side, or on the right below the band. With no stable
     * area the buttons start below an 80 dp button on the right, else at the top.
     */
    public static int navSkip(boolean stableEmpty, int[] stable, int[] r, boolean right, int dpi) {
        if (stableEmpty) return right ? Math.round(80 * dpi / 160f) : 0;
        int margin = Math.round(MARGIN_DP * dpi / 160f);
        int column = right ? r[2] - stable[2] : stable[0] - r[0];
        if (column > margin) return column;
        int band = stable[1] - r[1];
        return right && band > margin ? band : 0;
    }
}
