package pl.qbanin.anyautodex;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.Date;

/** Diagnostics: the shareable report and the read-only facts behind it. */
final class SettingsReport {
    private final SettingsActivity host;

    SettingsReport(SettingsActivity host) {
        this.host = host;
    }

    void refreshDiagnosticsInto(LinearLayout target) {
        target.addView(SettingsRows.groupHeader(host, host.getString(R.string.settings_group_diagnostics)));
        LinearLayout card = SettingsRows.card(host);
        card.addView(SettingsRows.optionRow(host, "App version", null, appVersion(), null));
        card.addView(SettingsRows.optionRow(host, "Android", null,
                "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")", null));
        card.addView(SettingsRows.optionRow(host, "Device", null,
                Build.MANUFACTURER + " " + Build.MODEL, null));
        card.addView(SettingsRows.optionRow(host, "Mode", null,
                Prefs.displayModeIsDex(host) ? "DeX" : "apps", null));
        card.addView(SettingsRows.optionRow(host, "Shizuku", null,
                Shell.state() == Shell.State.READY ? "Yes" : "No", null));
        String lastError = Prefs.lastDexError(host);
        boolean hasError = lastError != null && !lastError.isEmpty();
        card.addView(SettingsRows.optionRow(host, "Last error", hasError ? lastError : null,
                hasError ? SettingsReport.formatWhen(Prefs.lastDexErrorAt(host)) : "None", null));
        long lastSuccess = Prefs.lastDexSuccessAt(host);
        card.addView(SettingsRows.optionRow(host, "Last successful session", null,
                lastSuccess > 0 ? SettingsReport.formatWhen(lastSuccess) : "Never", null));
        card.addView(SettingsRows.optionRow(host, "Session counters", "Starts / successful / errors",
                Prefs.dexStarts(host) + " / " + Prefs.dexSuccesses(host) + " / "
                        + Prefs.dexErrors(host), null));
        card.addView(SettingsRows.optionRow(host, "Share diagnostics", "Text only — no files, no personal data.",
                null, v -> shareReport()));
        target.addView(card);
    }

    String appVersion() {
        try {
            android.content.pm.PackageInfo pi = host.getPackageManager().getPackageInfo(host.getPackageName(), 0);
            return host.getString(R.string.settings_report_version_fmt, pi.versionName, pi.versionCode);
        } catch (Exception e) {
            return host.getString(R.string.settings_report_unknown);
        }
    }

    static String formatWhen(long when) {
        return DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(new Date(when));
    }

    String buildReport() {
        DexSession session = DexSession.get();
        StringBuilder sb = new StringBuilder(host.getString(R.string.settings_report_title) + "\n");
        sb.append(host.getString(R.string.settings_report_app)).append(appVersion()).append('\n');
        sb.append(host.getString(R.string.settings_report_android)).append(Build.VERSION.RELEASE)
                .append(host.getString(R.string.settings_report_api_fmt, Build.VERSION.SDK_INT)).append("\n");
        sb.append(host.getString(R.string.settings_report_device)).append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        sb.append(host.getString(R.string.settings_report_shizuku)).append(Shell.state()).append('\n');
        sb.append(host.getString(R.string.settings_report_dex_session)).append(DexSession.label(host, session.state(), session.errorReason()));
        String recorded = Prefs.lastDexError(host);
        if (recorded != null && !recorded.isEmpty()) {
            sb.append('\n').append(host.getString(R.string.settings_report_last_error)).append(recorded);
            if (Prefs.lastDexErrorAt(host) > 0) {
                sb.append(" (").append(SettingsReport.formatWhen(Prefs.lastDexErrorAt(host))).append(')');
            }
            sb.append('\n');
        } else {
            String detail = session.lastErrorDetail();
            if (detail != null && !detail.isEmpty()) sb.append('\n').append(host.getString(R.string.settings_report_last_error)).append(detail);
        }
        sb.append(host.getString(R.string.settings_report_last_success))
                .append(Prefs.lastDexSuccessAt(host) > 0
                        ? SettingsReport.formatWhen(Prefs.lastDexSuccessAt(host)) : host.getString(R.string.settings_report_never)).append('\n');
        sb.append(host.getString(R.string.settings_report_counters_fmt, Prefs.dexStarts(host), Prefs.dexSuccesses(host), Prefs.dexErrors(host))).append('\n');
        sb.append(host.getString(R.string.settings_report_mode)).append(Prefs.displayModeIsDex(host) ? host.getString(R.string.settings_report_mode_dex) : host.getString(R.string.settings_report_mode_apps)).append('\n');
        sb.append(host.getString(R.string.settings_report_resolution)).append(Prefs.dexResolutionAuto(host)
                        ? host.getString(R.string.settings_report_auto_fmt, Prefs.dexW(host), Prefs.dexH(host))
                        : host.getString(R.string.settings_report_dimensions_fmt, Prefs.dexW(host), Prefs.dexH(host)))
                .append(host.getString(R.string.settings_report_dpi_fmt, Prefs.dexDpi(host))).append('\n');
        sb.append(host.getString(R.string.settings_report_autostart_fmt, Prefs.dexAutoStart(host) ? host.getString(R.string.settings_report_on) : host.getString(R.string.settings_report_off))).append('\n');
        sb.append(host.getString(R.string.settings_report_stop_on_disconnect_fmt, Prefs.dexStopOnDisconnect(host) ? host.getString(R.string.settings_report_on) : host.getString(R.string.settings_report_off))).append('\n');
        return sb.toString();
    }

    void copyReport() {
        android.content.ClipboardManager cm =
                (android.content.ClipboardManager) host.getSystemService(SettingsActivity.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(android.content.ClipData.newPlainText(host.getString(R.string.settings_report_title), buildReport()));
        Toast.makeText(host, host.getString(R.string.settings_report_copied), Toast.LENGTH_SHORT).show();
    }

    void shareReport() {
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TEXT, buildReport());
        host.startActivity(Intent.createChooser(intent, host.getString(R.string.settings_share_diagnostics)));
    }
}
