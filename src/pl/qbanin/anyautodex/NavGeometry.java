package pl.qbanin.anyautodex;

/** Pure geometry of the car's navigation bar (no Android types, so {@code tools/test.sh} covers it).
 *  One home for the slot formula previously triplicated in {@link Compositor#navButton},
 *  {@link Compositor#navCentreY} and {@code Compositor.renderNav} — hit-testing must match
 *  rendering exactly, so all three go through here. */
public final class NavGeometry {
    /** Bar width target: 92 dp (inside the 88–96 dp band), at most a sixth of the screen. */
    public static final int WIDTH_DP = 92;
    /** Every slot is at least this tall, so a button stays a finger-sized target. */
    public static final int MIN_SLOT_DP = 56;
    public static final int COUNT = 5;

    private NavGeometry() {}

    static int dp(int dpi, int dp) { return Math.round(dp * dpi / 160f); }

    /** Bar width in px: 92 dp, capped at screenW/6 — never floored, so a surface
     *  narrower than 320 px keeps the cap instead of breaking it (the old
     *  {@code Math.max(40, ...)} made the bar wider than 1/8 of such a surface). */
    public static int widthPx(int screenW, int dpi) {
        if (screenW <= 0 || dpi <= 0) return 0;
        return Math.max(0, Math.min(dp(dpi, WIDTH_DP), screenW / 6));
    }

    /** Slot height in px for a bar of {@code barH} px: even split, floored at 56 dp
     *  only when the band fits {@code count} x 56 dp plus padding; otherwise the
     *  computed split, so slots never overflow the bar. Short slot (<56 dp): the label may be dropped
     *  by the caller's guard instead of overflowing. */
    public static float slotHeight(int barH, int skipTop, int dpi, int count) {
        if (count <= 0 || barH <= 0) return 0;
        float pad = dp(dpi, 8);
        float avail = barH - skipTop - 2 * pad;
        float computed = avail / count;
        if (computed <= 0) return 0;
        return count * dp(dpi, MIN_SLOT_DP) <= avail
                ? Math.max(computed, dp(dpi, MIN_SLOT_DP)) : computed;
    }

    /** Index of the button under {@code y} in a bar starting at {@code barTop}, or -1. */
    public static int buttonAt(int barTop, int barH, int skipTop, int dpi, int count, float y) {
        float slot = slotHeight(barH, skipTop, dpi, count);
        if (slot <= 0) return -1;
        float pad = dp(dpi, 8);
        int i = (int) Math.floor((y - barTop - skipTop - pad) / slot);
        return i < 0 || i >= count ? -1 : i;
    }

    /** Centre y of button {@code i} in surface coordinates. */
    public static float centreY(int barTop, int barH, int skipTop, int dpi, int count, int i) {
        float slot = slotHeight(barH, skipTop, dpi, count);
        float pad = dp(dpi, 8);
        return barTop + skipTop + pad + (i + 0.5f) * slot;
    }

    /** Taskbar Close zone: the right quarter of the bar (x strictly past 3/4). */
    public static boolean inCloseZone(float x, float right, float width) {
        return x > right - width / 4f;
    }
}
