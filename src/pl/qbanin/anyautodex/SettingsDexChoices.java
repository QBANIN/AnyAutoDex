package pl.qbanin.anyautodex;

import android.app.AlertDialog;
import android.content.Context;
import android.text.InputType;
import android.widget.EditText;
import android.widget.Toast;

/** DeX display choices: quality profile, resolution, custom dimensions and DPI. */
final class SettingsDexChoices {
    private final SettingsActivity host;

    SettingsDexChoices(SettingsActivity host) {
        this.host = host;
    }

    static String dexQualityLabel(String profile) {
        if (Prefs.QUALITY_AUTO.equals(profile)) return "Auto (car screen)";
        if (Prefs.QUALITY_PERFORMANCE.equals(profile)) return "Performance (1280 × 800)";
        if (Prefs.QUALITY_QUALITY.equals(profile)) return "Quality (1920 × 1080)";
        return "Custom";
    }

    void chooseQualityProfile() {
        String[] profiles = {Prefs.QUALITY_AUTO, Prefs.QUALITY_PERFORMANCE, Prefs.QUALITY_QUALITY};
        String[] items = {
                "Auto (car screen)",
                "Performance (1280 × 800)",
                "Quality (1920 × 1080) — may heat the phone and drain the battery"};
        String current = Prefs.dexQualityProfile(host);
        // A Custom resolution is not a profile: preselect Performance, the safe default.
        if (!current.equals(Prefs.QUALITY_AUTO) && !current.equals(Prefs.QUALITY_PERFORMANCE)
                && !current.equals(Prefs.QUALITY_QUALITY)) current = Prefs.QUALITY_PERFORMANCE;
        SettingsDialogs.choose(host, "Quality profile", dexQualityLabel(current), items, which -> {
            String profile = profiles[which];
            if (profile.equals(Prefs.dexQualityProfile(host))) {
                host.refresh();
                return;
            }
            Prefs.setDexQualityProfile(host, profile);
            if (DexSession.get().state() == DexSession.ACTIVE) {
                Toast.makeText(host, "DeX will restart", Toast.LENGTH_SHORT).show();
                DexSession.get().restart(host);
            } else {
                Toast.makeText(host, "Quality profile changed — applies on the next DeX start",
                        Toast.LENGTH_SHORT).show();
            }
            host.refresh();
        });
    }

    void chooseResolution() {
        int w = Prefs.dexW(host), h = Prefs.dexH(host);
        // fixed presets, no manual entry needed: w < 0 = Auto (car screen), w == 0 = Custom
        int[][] presets = {
                {-1, -1}, {1280, 720}, {1280, 800}, {1600, 900},
                {1920, 1080}, {1920, 1200}, {2560, 1440}, {0, 0}};
        String[] items = new String[presets.length];
        for (int i = 0; i < presets.length; i++) {
            items[i] = presets[i][0] < 0 ? host.getString(R.string.settings_resolution_auto)
                    : presets[i][0] == 0 ? host.getString(R.string.settings_resolution_custom) : presets[i][0] + " × " + presets[i][1];
        }
        String current = Prefs.dexResolutionAuto(host) ? host.getString(R.string.settings_resolution_auto)
                : Prefs.dexCustom(host) ? host.getString(R.string.settings_resolution_custom) : w + " × " + h;
        // A fixed size outside the presets has no matching row: preselect
        // Custom, as the old dialog did (picking it keeps the current values).
        boolean known = false;
        for (String item : items) if (item.equals(current)) { known = true; break; }
        if (!known) current = host.getString(R.string.settings_resolution_custom);
        SettingsDialogs.choose(host, host.getString(R.string.settings_resolution), current, items, which -> {
                    if (presets[which][0] < 0) {
                        // Auto: at DeX start the display is sized to the car screen
                        boolean wasAuto = Prefs.dexResolutionAuto(host);
                        Prefs.setDexResolutionAuto(host, true);
                        Prefs.setDexCustom(host, false);
                        Prefs.noteDexResolution(host);
                        if (!wasAuto && DexSession.get().state() == DexSession.ACTIVE) {
                            Toast.makeText(host, host.getString(R.string.settings_dex_will_restart), Toast.LENGTH_SHORT).show();
                            DexSession.get().restart(host);
                        }
                        host.refresh();
                    } else if (presets[which][0] == 0) {
                        // Custom: keep the current values, show the two rows below
                        Prefs.setDexResolutionAuto(host, false);
                        Prefs.setDexCustom(host, true);
                        Prefs.noteDexResolution(host);
                        host.refresh();
                    } else {
                        Prefs.setDexResolutionAuto(host, false);
                        Prefs.setDexCustom(host, false);
                        applyDexSize(presets[which][0], presets[which][1]);
                    }
                });
    }

    void chooseCustomDim(boolean width) {
        EditText et = new EditText(host);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(String.valueOf(width ? Prefs.dexW(host) : Prefs.dexH(host)));
        et.setSelection(et.length());
        AlertDialog d = new AlertDialog.Builder(host)
                .setTitle(width ? host.getString(R.string.settings_custom_width) : host.getString(R.string.settings_custom_height))
                .setView(et)
                .setPositiveButton(host.getString(R.string.common_save), null)
                .setNegativeButton(host.getString(R.string.common_cancel), null)
                .create();
        d.setOnShowListener(dlg -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String s = et.getText().toString().trim();
            int n;
            try {
                n = Integer.parseInt(s);
            } catch (NumberFormatException e) {
                et.setError(host.getString(R.string.settings_number_pixels));
                return;
            }
            int min = width ? 480 : 320, max = width ? 3840 : 2160;
            if (n < min || n > max) {
                et.setError(min + "–" + max);
                return;
            }
            if (n % 2 != 0) {
                et.setError(host.getString(R.string.settings_must_be_even));
                return;
            }
            int w = width ? n : Prefs.dexW(host), h = width ? Prefs.dexH(host) : n;
            if (w <= h) {
                et.setError(host.getString(R.string.settings_width_greater_height));
                return;
            }
            applyDexSize(w, h);
            d.dismiss();
        }));
        d.show();
    }

    void applyDexSize(int w, int h) {
        Prefs.setDexSize(host, w, h);
        Prefs.noteDexResolution(host);
        if (DexSession.get().state() == DexSession.ACTIVE) {
            Toast.makeText(host, host.getString(R.string.settings_dex_will_restart), Toast.LENGTH_SHORT).show();
            DexSession.get().restart(host);
        }
        host.refresh();
    }

    void chooseAutoScale() {
        EditText et = new EditText(host);
        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setText(String.format(java.util.Locale.US, "%.1f", Prefs.dexAutoScale(host)));
        et.setSelection(et.length());
        AlertDialog d = new AlertDialog.Builder(host)
                .setTitle(host.getString(R.string.settings_auto_scale))
                .setView(et)
                .setPositiveButton(host.getString(R.string.common_save), null)
                .setNegativeButton(host.getString(R.string.common_cancel), null)
                .create();
        d.setOnShowListener(dlg -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            double scale;
            try {
                scale = Double.parseDouble(et.getText().toString().trim());
            } catch (NumberFormatException e) {
                et.setError(host.getString(R.string.settings_auto_scale_step));
                return;
            }
            // Clamp to 0.5–5.0 and snap to a 0.1 step (0.55 becomes 0.6); the value
            // shown is the normalized one, so what is stored is what the user sees.
            Prefs.setDexAutoScale(host, scale);
            if (DexSession.get().state() == DexSession.ACTIVE) {
                Toast.makeText(host, host.getString(R.string.settings_dex_will_restart), Toast.LENGTH_SHORT).show();
                // The display itself must be remade at the new scaled size. With a
                // recorded car surface, fitToCarSurface refits only when the scaled
                // size actually changed (and flags it if still STARTING); without one,
                // fall back to a plain restart. Touch re-fits from the new live sizes
                // in MirrorSync on the next sync.
                int[] car = Prefs.carSize(host);
                if (Prefs.dexResolutionAuto(host) && car != null)
                    DexSession.get().fitToCarSurface(host, car[0], car[1]);
                else
                    DexSession.get().restart(host);
            }
            host.refresh();
            d.dismiss();
        }));
        d.show();
    }

    void chooseDpi() {
        int[] values = {160, 213, 240, 320};
        String[] items = {"160", "213", "240", "320"};
        SettingsDialogs.choose(host, host.getString(R.string.settings_dpi), String.valueOf(Prefs.dexDpi(host)), items, which -> {
            Prefs.setDexDpi(host, values[which]);
            if (DexSession.get().state() == DexSession.ACTIVE) {
                Toast.makeText(host, host.getString(R.string.settings_dex_will_restart), Toast.LENGTH_SHORT).show();
                DexSession.get().restart(host);
            }
            host.refresh();
        });
    }
}
