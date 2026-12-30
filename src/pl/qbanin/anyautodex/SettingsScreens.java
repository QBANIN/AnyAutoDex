package pl.qbanin.anyautodex;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.RemoteException;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Category screens: DeX, input, in-car, updates, trust, and their pickers. */
final class SettingsScreens {
    private final SettingsActivity host;

    SettingsScreens(SettingsActivity host) {
        this.host = host;
    }

    void refreshDex(LinearLayout target) {
        SettingsRows.sectionLabel(host, target, host.getString(R.string.settings_dex_session_behaviour));
        LinearLayout behaviour = SettingsRows.card(host);
        behaviour.addView(SettingsRows.switchRow(host, host.getString(R.string.settings_dex_autostart),
                host.getString(R.string.settings_dex_autostart_desc),
                Prefs.dexAutoStart(host),
                (sw, on) -> Prefs.setDexAutoStart(host, on)));
        behaviour.addView(SettingsRows.switchRow(host, host.getString(R.string.settings_dex_stop_on_disconnect),
                host.getString(R.string.settings_dex_stop_desc),
                Prefs.dexStopOnDisconnect(host),
                (sw, on) -> Prefs.setDexStopOnDisconnect(host, on)));
        behaviour.addView(SettingsRows.switchRow(host, host.getString(R.string.floating_button_title),
                host.getString(R.string.floating_button_desc),
                Prefs.floatingButtonEnabled(host),
                (sw, on) -> setFloatingButton(on)));
        target.addView(behaviour);
        SettingsRows.sectionLabel(host, target, host.getString(R.string.settings_dex_display_section));
        LinearLayout display = SettingsRows.card(host);
        int w = Prefs.dexW(host), h = Prefs.dexH(host);
        display.addView(SettingsRows.optionRow(host, host.getString(R.string.settings_resolution),
                host.getString(R.string.settings_resolution_desc),
                Prefs.dexResolutionAuto(host) ? host.getString(R.string.settings_resolution_auto) : w + " × " + h,
                v -> new SettingsDexChoices(host).chooseResolution()));
        if (Prefs.dexCustom(host)) {
            display.addView(SettingsRows.optionRow(host, host.getString(R.string.settings_custom_width),
                    host.getString(R.string.settings_custom_width_desc),
                    String.valueOf(w), v -> new SettingsDexChoices(host).chooseCustomDim(true)));
            display.addView(SettingsRows.optionRow(host, host.getString(R.string.settings_custom_height),
                    host.getString(R.string.settings_custom_height_desc),
                    String.valueOf(h), v -> new SettingsDexChoices(host).chooseCustomDim(false)));
        }
        display.addView(SettingsRows.optionRow(host, host.getString(R.string.settings_quality_profile),
                host.getString(R.string.settings_quality_profile_desc),
                SettingsDexChoices.dexQualityLabel(Prefs.dexQualityProfile(host)), v -> new SettingsDexChoices(host).chooseQualityProfile()));
        if (Prefs.QUALITY_AUTO.equals(Prefs.dexQualityProfile(host))) {
            display.addView(SettingsRows.optionRow(host, host.getString(R.string.settings_auto_scale),
                    host.getString(R.string.settings_auto_scale_desc),
                    DexAutoScale.label(Prefs.dexAutoScale(host)), v -> new SettingsDexChoices(host).chooseAutoScale()));
        }
        display.addView(SettingsRows.switchRow(host, host.getString(R.string.settings_debug_dump),
                host.getString(R.string.settings_debug_dump_desc),
                Prefs.dexDumpEnabled(host),
                (sw, on) -> Prefs.setDexDumpEnabled(host, on)));
        display.addView(SettingsRows.optionRow(host, host.getString(R.string.settings_dpi),
                host.getString(R.string.settings_dpi_desc),
                String.valueOf(Prefs.dexDpi(host)), v -> new SettingsDexChoices(host).chooseDpi()));
        display.addView(SettingsRows.switchRow(host, host.getString(R.string.settings_sun_contrast),
                host.getString(R.string.settings_sun_contrast_desc),
                Prefs.sunContrast(host),
                (sw, on) -> Prefs.setSunContrast(host, on)));
        target.addView(display);
        refreshDexSnap(target);
    }

    /** Window snapping (PRIV-293): switch + 2:1 / 1:2 / 1:1 segments, dimmed when off. */
    private void refreshDexSnap(LinearLayout target) {
        boolean enabled = Prefs.dexSnapEnabled(host);
        String ratioKey = Prefs.dexSnapRatio(host);
        SettingsRows.sectionLabel(host, target, host.getString(R.string.settings_dex_snap_section));
        LinearLayout card = SettingsRows.card(host);
        card.addView(SettingsRows.switchRow(host, host.getString(R.string.settings_dex_snap),
                host.getString(R.string.settings_dex_snap_desc),
                enabled, (sw, on) -> {
                    Prefs.setDexSnapEnabled(host, on);
                    host.refresh();
                }));
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(host, 8), 0, Ui.dp(host, 4));
        row.setLayoutParams(lp);
        for (DexSnap.Ratio ratio : DexSnap.Ratio.values()) {
            boolean selected = ratio.key.equals(ratioKey);
            Button b = SettingsDialogs.segment(host, ratio.key, ratio.key, null);
            SettingsDialogs.styleSegment(host, b, selected, !enabled);
            b.setContentDescription(ratioWords(ratio));
            b.setOnClickListener(v -> {
                Prefs.setDexSnapRatio(host, ratio.key);
                host.refresh();
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    0, Ui.dp(host, 48), 1f);
            blp.setMargins(Ui.dp(host, 3), 0, Ui.dp(host, 3), 0);
            row.addView(b, blp);
        }
        card.addView(row);
        TextView caption = Ui.text(host, ratioWords(DexSnap.Ratio.fromKey(ratioKey))
                + (enabled && !Prefs.dexSnapResizeProven(host)
                        ? " — " + host.getString(R.string.settings_dex_snap_move_only) : ""),
                12, false, Ui.onSurfaceVariant(host));
        caption.setPadding(0, Ui.dp(host, 4), 0, Ui.dp(host, 2));
        card.addView(caption);
        TextView note = Ui.text(host, host.getString(R.string.settings_dex_snap_fullscreen),
                12, false, Ui.onSurfaceVariant(host));
        note.setPadding(0, 0, 0, Ui.dp(host, 4));
        card.addView(note);
        target.addView(card);
    }

    private String ratioWords(DexSnap.Ratio ratio) {
        switch (ratio) {
            case TWO_ONE: return host.getString(R.string.settings_dex_snap_ratio_2_1);
            case ONE_TWO: return host.getString(R.string.settings_dex_snap_ratio_1_2);
            case SIXTEEN_NINE: return host.getString(R.string.settings_dex_snap_ratio_16_9);
            case FULL: return host.getString(R.string.settings_dex_snap_ratio_full);
            default: return host.getString(R.string.settings_dex_snap_ratio_1_1);
        }
    }

    void refreshInput(LinearLayout target) {
        LinearLayout card = SettingsRows.card(host);
        card.addView(SettingsRows.optionRow(host, host.getString(R.string.settings_touchpad_sensitivity),
                host.getString(R.string.settings_touchpad_sensitivity_desc),
                Prefs.touchpadSensitivity(host) + "×", v -> chooseTouchpadSensitivity()));
        card.addView(SettingsRows.optionRow(host, host.getString(R.string.settings_nav_bar_side),
                host.getString(R.string.settings_nav_bar_side_desc),
                Prefs.navRight(host) ? host.getString(R.string.settings_nav_right) : host.getString(R.string.settings_nav_left), v -> chooseNavSide()));
        card.addView(SettingsRows.switchRow(host, host.getString(R.string.settings_pointer_buttons_knob),
                host.getString(R.string.settings_pointer_buttons_knob_desc),
                Prefs.pointerButtons(host), (sw, on) -> {
                    Prefs.setPointerButtons(host, on);
                    Mirror.settingsChanged();
                    if (on) tellPointer();
                }));
        card.addView(SettingsRows.optionRow(host, host.getString(R.string.settings_touchpad_keyboard_phone),
                host.getString(R.string.settings_touchpad_keyboard_phone_desc),
                null, v -> { host.startActivity(new Intent(host, ControlModeActivity.class)); Ui.fade(host); }));
        target.addView(card);
    }

    void refreshInCar(LinearLayout target) {
        LinearLayout card = SettingsRows.card(host);
        if (Prefs.last(host) == null) {
            // nothing has run on the car screen yet: say where to go (spec item 4)
            TextView first = Ui.text(host,
                    host.getString(R.string.settings_not_connected_yet),
                    14, false, Ui.text2(host));
            first.setPadding(0, Ui.dp(host, 8), 0, Ui.dp(host, 4));
            card.addView(first);
        }
        card.addView(SettingsRows.switchRow(host, host.getString(R.string.settings_full_screen),
                host.getString(R.string.settings_full_screen_desc),
                Prefs.fullScreen(host),
                (sw, on) -> {
                    Prefs.setFullScreen(host, on);
                    Mirror.settingsChanged();
                }));
        if (Stretch.available()) {
            card.addView(SettingsRows.switchRow(host, host.getString(R.string.settings_stretch_portrait),
                    host.getString(R.string.settings_stretch_desc),
                    Prefs.stretchPortrait(host),
                    (sw, on) -> {
                        Prefs.setStretchPortrait(host, on);
                        Mirror.settingsChanged();
                        Stretch.syncLater(host);
                    }));
        }
        card.addView(SettingsRows.switchRow(host, host.getString(R.string.settings_keep_phone_on),
                host.getString(R.string.settings_keep_phone_on_desc),
                Prefs.keepPhoneOn(host),
                (sw, on) -> {
                    Prefs.setKeepPhoneOn(host, on);
                    Mirror.settingsChanged();
                }));
        card.addView(SettingsRows.optionRow(host, host.getString(R.string.settings_display_resolution),
                host.getString(R.string.settings_display_resolution_desc),
                displayResolutionLabel(host, Prefs.virtualHeight(host)),
                v -> chooseDisplayResolution()));
        card.addView(SettingsRows.optionRow(host, host.getString(R.string.common_keyboard),
                host.getString(R.string.settings_keyboard_desc),
                Prefs.keyboardOnCar(host)
                        ? host.getString(R.string.settings_keyboard_on_car) : host.getString(R.string.settings_keyboard_on_phone),
                v -> chooseKeyboard()));
        target.addView(card);
    }

    void refreshUpdates(LinearLayout target) {
        LinearLayout card = SettingsRows.card(host);
        card.addView(SettingsRows.switchRow(host, host.getString(R.string.settings_check_updates_auto),
                host.getString(R.string.settings_check_updates_auto_desc),
                Prefs.autoUpdate(host),
                (sw, on) -> Prefs.setAutoUpdate(host, on)));
        card.addView(SettingsRows.optionRow(host, host.getString(R.string.settings_check_updates_now), null, null, v -> {
            Toast.makeText(host, host.getString(R.string.settings_checking_updates), Toast.LENGTH_SHORT).show();
            Updater.check(host, true, r -> {
                String m = r.error != null ? host.getString(R.string.settings_check_updates_failed_fmt, r.error)
                        : r.version != null ? host.getString(R.string.settings_update_ready_fmt, r.version)
                        : host.getString(R.string.settings_up_to_date);
                Toast.makeText(host, m, Toast.LENGTH_LONG).show();
            });
        }));
        card.addView(SettingsRows.optionRow(host, host.getString(R.string.settings_copy_report), null, null, v -> new SettingsReport(host).copyReport()));
        card.addView(SettingsRows.optionRow(host, host.getString(R.string.common_help),
                host.getString(R.string.settings_help_desc),
                null, v -> { host.startActivity(new Intent(host, HelpActivity.class)); Ui.fade(host); }));
        card.addView(SettingsRows.optionRow(host, host.getString(R.string.settings_show_checklist_again),
                host.getString(R.string.settings_show_checklist_desc), null, v -> {
                    Prefs.resetOnboarding(host);
                    Toast.makeText(host, host.getString(R.string.settings_checklist_will_show), Toast.LENGTH_SHORT).show();
                }));
        target.addView(card);
    }

    void refreshTrust(LinearLayout target) {
        LinearLayout card = SettingsRows.card(host);
        String[] lines = {
                host.getString(R.string.settings_trust_1),
                host.getString(R.string.settings_trust_2),
                host.getString(R.string.settings_trust_3),
                host.getString(R.string.settings_trust_4),
        };
        for (String l : lines) {
            // 13 sp, not Ui.caption's 12: these four points are the only
            // privacy facts, and must stay readable in dark mode (PRIV-82).
            TextView t = Ui.text(host, "• " + l, 13, false, Ui.onSurfaceVariant(host));
            t.setPadding(0, Ui.dp(host, 2), 0, Ui.dp(host, 2));
            card.addView(t);
        }
        target.addView(card);
    }

    static String displayResolutionLabel(Context c, int h) {
        if (h <= 0) return c.getString(R.string.settings_display_resolution_car_native);
        return h + "p";
    }

    void chooseDisplayResolution() {
        int[] heights = {0, 360, 480, 720, 1080, 1440};
        String[] choices = new String[heights.length];
        for (int i = 0; i < heights.length; i++) {
            choices[i] = displayResolutionLabel(host, heights[i]);
        }
        SettingsDialogs.choose(host, host.getString(R.string.settings_display_resolution),
                displayResolutionLabel(host, Prefs.virtualHeight(host)),
                choices,
                which -> {
                    Prefs.setVirtualHeight(host, heights[which]);
                    Mirror.settingsChanged();
                    host.refresh();
                });
    }

    void chooseKeyboard() {
        String[] choices = {host.getString(R.string.settings_keyboard_on_car), host.getString(R.string.settings_keyboard_on_phone)};
        SettingsDialogs.choose(host, host.getString(R.string.common_keyboard),
                Prefs.keyboardOnCar(host) ? choices[0] : choices[1],
                choices,
                which -> {
                    Prefs.setKeyboardOnCar(host, which == 0);
                    Mirror.settingsChanged();
                    host.refresh();
                });
    }

    void chooseTouchpadSensitivity() {
        String[] choices = {"0.5×", "0.75×", "1.0×", "1.25×", "1.5×", "1.75×", "2.0×"};
        float[] values = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f};
        SettingsDialogs.choose(host, host.getString(R.string.settings_touchpad_sensitivity),
                Prefs.touchpadSensitivity(host) + "×",
                choices,
                which -> {
                    Prefs.setTouchpadSensitivity(host, values[which]);
                    host.refresh();
                });
    }

    void chooseNavSide() {
        String[] choices = {host.getString(R.string.settings_nav_left), host.getString(R.string.settings_nav_right)};
        SettingsDialogs.choose(host, host.getString(R.string.settings_nav_bar_side),
                Prefs.navRight(host) ? host.getString(R.string.settings_nav_right) : host.getString(R.string.settings_nav_left),
                choices,
                which -> {
                    Prefs.setNavRight(host, which == 1);
                    Mirror.settingsChanged();
                    host.refresh();
                });
    }

    void setFloatingButton(boolean on) {
        Prefs.setFloatingButtonEnabled(host, on);
        if (!on) {
            FloatingDexService.stop(host);
            return;
        }
        if (!Settings.canDrawOverlays(host)) {
            Toast.makeText(host, R.string.floating_button_no_permission, Toast.LENGTH_SHORT).show();
            host.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + host.getPackageName())));
            return;
        }
        FloatingDexService.start(host);
    }

    void tellPointer() {
        new AlertDialog.Builder(host)
                .setTitle(host.getString(R.string.settings_pointer_buttons))
                .setMessage(host.getString(R.string.settings_pointer_buttons_body))
                .setPositiveButton(host.getString(R.string.common_ok), null)
                .show();
    }

    void onSessionAction(int reason) {
        switch (reason) {
            case DexSession.ERR_NO_SHIZUKU:
            case DexSession.ERR_SHIZUKU_NOT_ALLOWED:
                host.openShizuku();
                break;
            default: // timeout, stream failed: try again
                DexSession.get().start(host);
                break;
        }
    }

    void dexKey(int keyCode) {
        IDisplayService svc = Shell.service();
        if (svc == null) return;
        try {
            svc.key(keyCode);
        } catch (RemoteException e) {
            Shell.lost(svc);
        }
    }
}
