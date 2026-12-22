package pl.qbanin.anyautodex;

import android.content.Context;

/** The wording for a missing app: Shizuku state and DeX session state. */
final class MirrorProblems {
    private MirrorProblems() {}

    static MirrorProblem shellProblem(Context context, Shell.State st) {
        switch (st) {
            case NO_SHIZUKU:
                return new MirrorProblem(context.getString(R.string.car_shell_not_installed), context.getString(R.string.car_shell_not_installed_body));
            case NOT_RUNNING: {
                String name = Shell.managerLabel();
                return new MirrorProblem(context.getString(R.string.car_shell_not_running_fmt, name), context.getString(R.string.car_shell_not_running_body_fmt, name));
            }
            case OLD_SHIZUKU:
                return new MirrorProblem(context.getString(R.string.car_shell_too_old), context.getString(R.string.car_shell_too_old_body));
            case NO_PERMISSION:
                return new MirrorProblem(context.getString(R.string.car_shell_not_allowed_fmt, Shell.managerLabel()), context.getString(R.string.car_shell_not_allowed_body));
            default:
                return null;
        }
    }

    static MirrorProblem dexProblem(Context context, int state, int reason) {
        String title = DexSession.label(context, state, reason);
        String text;
        if (state == DexSession.ERROR) {
            switch (reason) {
                case DexSession.ERR_DEX_UNSUPPORTED:
                    text = context.getString(R.string.dex_enable_hint);
                    break;
                case DexSession.ERR_NO_SHIZUKU:
                    text = context.getString(R.string.car_dex_start_shizuku);
                    break;
                case DexSession.ERR_SHIZUKU_NOT_ALLOWED:
                    text = context.getString(R.string.car_dex_open_allow);
                    break;
                default:
                    text = context.getString(R.string.car_dex_retry_phone);
            }
        } else if (state == DexSession.STARTING) {
            text = context.getString(R.string.car_dex_up_to_minute);
        } else {
            text = context.getString(R.string.car_dex_start_from_phone);
        }
        return new MirrorProblem(title, text);
    }
}
