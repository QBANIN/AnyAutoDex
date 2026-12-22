package pl.qbanin.anyautodex;

/**
 * The floating DeX button's pure decisions (PRIV-87): which DeX-row label the panel shows and
 * whether it is enabled, and where a dragged / restored button snaps. No Android types, so it
 * compiles and tests on a plain JVM ({@code tools/test.sh}); {@link FloatingDexService} applies
 * the dp / inset / pixel math around these fractions and kinds.
 */
final class FloatingDexLogic {
    // DeX-row label kinds, resolved by FloatingDexService to string resources.
    static final int LABEL_START = 0, LABEL_STOP = 1, LABEL_ACTION = 2, LABEL_UNSUPPORTED = 3;

    private FloatingDexLogic() {
    }

    /** STARTING, or a stop in flight: the DeX row is disabled and the ring shows. */
    static boolean starting(int state, boolean busy) {
        return state == DexLabels.STARTING || busy;
    }

    static int dexRowLabelKind(int state, int reason) {
        if (state == DexLabels.ACTIVE) return LABEL_STOP;
        if (state == DexLabels.ERROR) {
            return DexLabels.actionLabel(state, reason) != null ? LABEL_ACTION : LABEL_UNSUPPORTED;
        }
        return LABEL_START;
    }

    static boolean dexRowEnabled(int state, int reason, boolean busy) {
        if (starting(state, busy)) return false;
        return dexRowLabelKind(state, reason) != LABEL_UNSUPPORTED;
    }

    /** A saved position is a valid 0..1 fraction pair; the Prefs sentinel -1 means "no save". */
    static boolean hasSavedPosition(float xFraction, float yFraction) {
        return xFraction >= 0f && xFraction <= 1f && yFraction >= 0f && yFraction <= 1f;
    }

    static float clampFraction(float v) {
        return v < 0f ? 0f : v > 1f ? 1f : v;
    }

    /** Snap to the nearest vertical edge: left when the fraction is left of the midpoint. */
    static boolean snapToLeft(float xFraction) {
        return clampFraction(xFraction) < 0.5f;
    }
}
