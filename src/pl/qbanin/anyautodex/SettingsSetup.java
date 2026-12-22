package pl.qbanin.anyautodex;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The Finish-setup checklist: Shizuku, DeX mode and the first car connection. */
final class SettingsSetup {
    private final SettingsActivity host;

    SettingsSetup(SettingsActivity host) {
        this.host = host;
    }

    int[] setupProgress() {
        Shell.State shell = Shell.state();
        boolean running = shell == Shell.State.READY || shell == Shell.State.CONNECTING;
        boolean allowed = shell == Shell.State.READY;
        boolean dexSupported = DexSession.dexSupported();
        boolean dexOn = Prefs.displayModeIsDex(host);
        boolean carEver = Prefs.last(host) != null;
        int done = (running ? 1 : 0) + (allowed ? 1 : 0) + (dexSupported && dexOn ? 1 : 0) + (carEver ? 1 : 0);
        int total = dexSupported ? 4 : 3;
        return new int[]{done, total};
    }

    void refreshSetupInto(LinearLayout target) {
        Shell.State shell = Shell.state();
        boolean running = shell == Shell.State.READY || shell == Shell.State.CONNECTING;
        boolean allowed = shell == Shell.State.READY;
        boolean dexSupported = DexSession.dexSupported();
        boolean dexOn = Prefs.displayModeIsDex(host);
        boolean carEver = Prefs.last(host) != null;
        LinearLayout card = SettingsRows.card(host);
        setupRow(card, host.getString(R.string.settings_setup_shizuku),
                running ? host.getString(R.string.settings_status_running) : shell == Shell.State.NO_SHIZUKU ? host.getString(R.string.settings_status_not_installed) : host.getString(R.string.settings_status_not_running),
                running ? null : v -> host.openShizuku());
        setupRow(card, host.getString(R.string.settings_setup_anyauto_in_shizuku), allowed ? host.getString(R.string.settings_status_allowed) : host.getString(R.string.settings_status_not_allowed),
                allowed ? null : v -> host.openShizuku());
        if (dexSupported)
            setupRow(card, host.getString(R.string.settings_setup_dex_mode), dexOn ? host.getString(R.string.settings_status_on) : host.getString(R.string.settings_status_off), dexOn ? null : v -> host.selectMode("dex"));
        setupRow(card, host.getString(R.string.settings_setup_connected), carEver ? host.getString(R.string.settings_status_yes) : host.getString(R.string.settings_status_not_yet), null);
        target.addView(card);
    }

    void setupRow(LinearLayout card, String title, String value, View.OnClickListener fix) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = Ui.text(host, title, 14, false, Ui.text(host));
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView v = Ui.text(host, value, 14, true, fix == null ? Ui.accent(host) : Ui.text2(host));
        row.addView(v);
        row.setPadding(0, fix == null ? Ui.dp(host, 4) : Ui.dp(host, 8), 0, fix == null ? Ui.dp(host, 4) : Ui.dp(host, 8));
        if (fix != null) row.setOnClickListener(fix);
        card.addView(row);
    }
}
