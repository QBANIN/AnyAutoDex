package pl.qbanin.anyautodex;

/** Pure fresh-install detection for the DeX quality profile (no Android types). */
public final class DexQualityDefaults {
    private DexQualityDefaults() {
    }

    /**
     * No resolution-related preference has ever been stored, so the install is fresh
     * and the quality profile falls back to Auto. Any stored key means an existing
     * install: its stored choice is kept, with no forced migration.
     */
    public static boolean freshInstall(boolean hasProfile, boolean hasAutoFlag,
                                       boolean hasCustomFlag, boolean hasWidth,
                                       boolean hasHeight) {
        return !hasProfile && !hasAutoFlag && !hasCustomFlag && !hasWidth && !hasHeight;
    }
}
