package pl.qbanin.anyautodex;

/**
 * The DeX session states, error reasons and the card's status/fixing-action text (spec §5).
 * Pure: no Android types, so it compiles and tests on a plain JVM (see {@code tools/test.sh}).
 * {@link DexSession} re-exports the constants and delegates {@code label()}/{@code actionLabel()}
 * here, so callers keep using {@code DexSession.OFF} etc.
 */
final class DexLabels {
    // Session states
    static final int OFF = 0, STARTING = 1, ACTIVE = 2, ERROR = 3;

    // ERROR reasons
    static final int ERR_NO_SHIZUKU = 1, ERR_SHIZUKU_NOT_ALLOWED = 2, ERR_DEX_UNSUPPORTED = 3,
            ERR_TIMEOUT = 4, ERR_STREAM_FAILED = 5, ERR_WFD_PORT_BUSY = 6;

    private DexLabels() {
    }

    /** The session card's status text (spec §5). */
    static String label(int state, int reason) {
        switch (state) {
            case OFF:
                return "DeX off";
            case STARTING:
                return "Starting DeX… may take ~30 s";
            case ACTIVE:
                return "DeX running";
            default:
                switch (reason) {
                    case ERR_NO_SHIZUKU:
                        return "Shizuku isn't running";
                    case ERR_SHIZUKU_NOT_ALLOWED:
                        return "Allow AnyAuto in Shizuku";
                    case ERR_DEX_UNSUPPORTED:
                        return "This phone has no Samsung DeX";
                    case ERR_TIMEOUT:
                        return "DeX didn't start (60 s)";
                    case ERR_WFD_PORT_BUSY:
                        return "WFD port busy";
                    default:
                        return "DeX video stream failed";
                }
        }
    }

    /**
     * The session card's fixing action, or null. DexUnsupported gets no button (spec §5 variant B):
     * the hint text under the card says where the switch is.
     */
    static String actionLabel(int state, int reason) {
        if (state != ERROR) return null;
        switch (reason) {
            case ERR_NO_SHIZUKU:
            case ERR_SHIZUKU_NOT_ALLOWED:
                return "Open Shizuku";
            case ERR_DEX_UNSUPPORTED:
                return null;
            default:
                return "Retry";
        }
    }
}
