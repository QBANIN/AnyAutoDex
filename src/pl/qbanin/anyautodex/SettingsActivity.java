package pl.qbanin.anyautodex;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.RemoteException;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.Date;
import java.util.function.IntConsumer;
/**
 * Settings (spec: docs/ui-dex-mode.md): display mode (apps / Samsung DeX), the DeX session's
 * state and options, the in-car toggles that used to live in the phone's overflow menu, and
 * updates. Sections: Display mode, Finish setup, DeX session, In the car, DeX (visible in DeX
 * mode only, with a collapsible Advanced: DeX display), Advanced: Input & car controls,
 * Updates & support.
 */
public final class SettingsActivity extends Activity {
    private ScrollView scroll;
    private LinearLayout content;
    // the DeX session card, built once and rebuilt in place on session changes only
    private LinearLayout sessionContainer;
    // the "Diagnostics" card, built once and rebuilt in place on session changes only
    private LinearLayout diagnosticsContainer;
    // the "Type into DeX" field, when the session card shows one
    private EditText typeEdit;
    private boolean restoringType;
    private boolean dexDisplayExpanded;
    private boolean dexDisplayExpansionAnim;
    private boolean inputExpansionAnim;
    // Render order of the named groups on the single Settings screen (spec PRIV-80 §2).
    private static final int GROUP_MODE = 1, GROUP_SETUP = 2, GROUP_DEX = 3,
            GROUP_IN_CAR = 4, GROUP_INPUT = 5, GROUP_UPDATES = 6,
            GROUP_DIAGNOSTICS = 7, GROUP_PRIVACY = 8;
    private boolean inputAdvancedExpanded = true;
    // the session state already announced for screen readers (spec item 11), -1 = none yet
    private int announcedSession = -1;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Shell.init(this);
        setTitle(R.string.common_settings);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(8), dp(16), dp(32));
        scroll = new ScrollView(this);
        scroll.addView(content);
        setContentView(scroll);
        // Edge-to-edge (Android 15+): the content is drawn under the status bar and the title
        // bar; keep the first section clear of the top inset, like MainActivity does.
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(WindowInsets.Type.systemBars()).top
                    : insets.getSystemWindowInsetTop();
            content.setPadding(dp(16), dp(8) + top, dp(16), dp(32));
            return insets;
        });
        // Android 13+: the session notification is a runtime permission
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Shell.connect();
        DexSession.get().addListener(this::refreshSessionOnly);
        DexSession.get().sync();
    }

    @Override
    protected void onPause() {
        DexSession.get().removeListener(this::refreshSessionOnly);
        super.onPause();
    }

    // ------------------------------------------------------------------ sections

    private void refresh() {
        int sy = scroll.getScrollY();
        TypeDraft draft = captureTypeDraft();
        content.removeAllViews();
        // GROUP_MODE (1): display mode + DeX session card.
        refreshMode();
        if (sessionVisible()) {
            if (sessionContainer == null) {
                sessionContainer = new LinearLayout(this);
                sessionContainer.setOrientation(LinearLayout.VERTICAL);
            }
            content.addView(sessionContainer);
            refreshSessionInto(sessionContainer, draft);
        }
        // GROUP_SETUP (2): finish setup, only while something is missing.
        refreshSetup();
        // GROUP_DEX (3): DeX-only switches + collapsible DeX display sub-group.
        if (Prefs.displayModeIsDex(this)) refreshDex();
        // GROUP_IN_CAR (4).
        refreshInCar();
        // GROUP_INPUT (5): control & input, expanded by default.
        refreshInput();
        // GROUP_UPDATES (6).
        refreshUpdates();
        // GROUP_DIAGNOSTICS (7): before Privacy (8), so it never pushes real settings down.
        if (diagnosticsContainer == null) {
            diagnosticsContainer = new LinearLayout(this);
            diagnosticsContainer.setOrientation(LinearLayout.VERTICAL);
        }
        content.addView(diagnosticsContainer);
        refreshDiagnosticsInto(diagnosticsContainer);
        // GROUP_PRIVACY (8).
        refreshTrust();
        // a state change shouldn't lose the scroll position (the rebuild during STARTING)
        scroll.post(() -> scroll.scrollTo(0, sy));
    }

    /** A session change rebuilds only the session card, keeping draft, focus and scroll. */
    private void refreshSessionOnly() {
        if (sessionVisible() != (sessionContainer != null && sessionContainer.getParent() == content)) {
            refresh(); // the card appeared or disappeared: the whole page needs the new layout
            return;
        }
        if (sessionContainer == null || sessionContainer.getParent() != content) return;
        int sy = scroll.getScrollY();
        TypeDraft draft = captureTypeDraft();
        sessionContainer.removeAllViews();
        refreshSessionInto(sessionContainer, draft);
        // the persisted diagnostics change with the same transition
        if (diagnosticsContainer != null && diagnosticsContainer.getParent() == content) {
            diagnosticsContainer.removeAllViews();
            refreshDiagnosticsInto(diagnosticsContainer);
        }
        scroll.post(() -> scroll.scrollTo(0, sy));
    }

    private boolean sessionVisible() {
        return Prefs.displayModeIsDex(this) || DexSession.get().state() != DexSession.OFF;
    }

    private static final class TypeDraft {
        final String text;
        final boolean focused;
        final int selStart, selEnd;
        TypeDraft(String text, boolean focused, int selStart, int selEnd) {
            this.text = text;
            this.focused = focused;
            this.selStart = selStart;
            this.selEnd = selEnd;
        }
    }

    private TypeDraft captureTypeDraft() {
        EditText et = typeEdit;
        typeEdit = null;
        if (et == null || et.getParent() == null) return null;
        try {
            return new TypeDraft(et.getText().toString(), et.hasFocus(),
                    Math.max(0, et.getSelectionStart()), Math.max(0, et.getSelectionEnd()));
        } catch (Exception e) {
            return new TypeDraft(et.getText().toString(), et.hasFocus(), 0, 0);
        }
    }

    private void restoreTypeDraft(TypeDraft draft) {
        EditText et = typeEdit;
        if (draft == null || et == null) return;
        restoringType = true;
        et.setText(draft.text);
        restoringType = false;
        int len = et.getText().length();
        int s = Math.min(draft.selStart, len), e2 = Math.min(Math.max(draft.selEnd, s), len);
        try {
            et.setSelection(s, e2);
        } catch (Exception ignored) {
        }
        if (draft.focused) et.post(() -> et.requestFocus());
    }

    private void refreshMode() {
        content.addView(groupHeader(getString(R.string.settings_group_mode)));
        boolean dexMode = Prefs.displayModeIsDex(this);
        boolean supported = DexSession.dexSupported();
        boolean usable = DexSession.dexUsable();
        boolean busy = DexSession.get().busy();

        LinearLayout segs = new LinearLayout(this);
        segs.setOrientation(LinearLayout.HORIZONTAL);
        segs.setPadding(dp(4), dp(8), dp(4), dp(4));
        segs.setBackground(Ui.round(Ui.surface(this), dp(12)));
        Button apps = segment(getString(R.string.common_apps), "apps");
        Button dex = segment(getString(R.string.settings_mode_dex), "dex");
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(48), 1);
        half.setMargins(0, 0, dp(4), 0);
        apps.setLayoutParams(half);
        dex.setLayoutParams(half);
        segs.addView(apps);
        segs.addView(dex);
        content.addView(segs);

        styleSegment(apps, !dexMode, busy);
        styleSegment(dex, dexMode, busy || !usable);

        TextView note = null;
        if (!usable) {
            note = Ui.text(this, getString(R.string.settings_dex_requires_samsung), 14, false, Ui.text2(this));
            note.setPadding(0, dp(8), 0, 0);
            content.addView(note);
        } else if (!supported) {
            // no samsung dex api here: the service runs a "DeX-like" desktop on its own
            // virtual display instead (DisplayService.aospDex)
            note = Ui.text(this, getString(R.string.settings_dex_no_samsung), 14, false, Ui.text2(this));
            note.setPadding(0, dp(8), 0, 0);
            content.addView(note);
        }
    }

    private void refreshSessionInto(LinearLayout target, TypeDraft draft) {
        target.removeAllViews();
        target.addView(groupHeader(getString(R.string.settings_dex_session)));
        int state = DexSession.get().state();
        int reason = DexSession.get().errorReason();
        // a screen reader should hear a state change, once per change (spec item 11)
        if (announcedSession != state) {
            announcedSession = state;
            target.announceForAccessibility(DexSession.label(this, state, reason));
        }
        int bg = state == DexSession.ERROR ? Ui.errorContainer(this) : Ui.card(this);
        int fg = state == DexSession.ERROR ? Ui.onErrorContainer(this) : Ui.text(this);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        if (state == DexSession.STARTING) {
            ProgressBar p = new ProgressBar(this);
            p.setIndeterminate(true);
            row.addView(p, new LinearLayout.LayoutParams(dp(24), dp(24)));
        } else {
            int icon = state == DexSession.ACTIVE ? R.drawable.ic_car
                    : state == DexSession.ERROR ? R.drawable.ic_phone_alert : R.drawable.ic_shell;
            int tint = state == DexSession.ACTIVE ? Ui.accent(this)
                    : state == DexSession.ERROR ? fg : Ui.text2(this);
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(Ui.icon(this, icon, tint));
            // decorative: the text next to it carries the state
            iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(iv, new LinearLayout.LayoutParams(dp(18), dp(18)));
        }
        TextView t = Ui.text(this, DexSession.label(this, state, reason), 14, true, fg);
        t.setPadding(dp(12), 0, 0, 0);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        String action = DexSession.actionLabel(this, state, reason);
        if (action != null) {
            Button ab = Ui.outlined(this, action);
            ab.setOnClickListener(v -> onSessionAction(reason));
            row.addView(ab);
        }
        if (state == DexSession.ACTIVE) {
            // an explicit stop, independent of the mode and auto-start settings
            Button stopB = Ui.filled(this, getString(R.string.common_stop_dex));
            stopB.setOnClickListener(v -> DexSession.get().stop());
            row.addView(stopB);
        }
        if (state == DexSession.OFF && Prefs.displayModeIsDex(this)) {
            // DeX is the mode but the session is off: start it right here (review n2)
            Button startB = Ui.filled(this, getString(R.string.common_start_dex));
            startB.setOnClickListener(v -> DexSession.get().start(this));
            row.addView(startB);
        }
        if (state == DexSession.ACTIVE) {
            // the app that is on the DeX display now, back with one tap (spec item 7)
            Button lastB = Ui.textButton(this, getString(R.string.settings_last_app));
            lastB.setOnClickListener(v -> launchLastDexApp());
            row.addView(lastB);
        }

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        card.setBackground(Ui.round(bg, dp(16)));
        card.setLayoutParams(margins(dp(16), dp(8)));
        card.addView(row);
        // "Type into DeX" (spec §5): typing here lands in the focused field on the DeX
        // desktop (keyChar per char, DEL on delete, ENTER on the IME action); drawn only
        // while the session is ACTIVE, like the "Stop DeX" button above
        if (state == DexSession.ACTIVE) {
            TextView typeLabel = Ui.text(this, getString(R.string.settings_type_into_dex), 14, true, fg);
            typeLabel.setPadding(0, dp(12), 0, dp(4));
            card.addView(typeLabel);

            EditText et = new EditText(this);
            typeEdit = et;
            et.setHint(getString(R.string.settings_type_hint));
            et.setTextColor(fg);
            et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16); // bodyLarge (spec §5/§9)
            et.setSingleLine(true);
            et.setMinHeight(dp(48));
            et.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                }

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    if (restoringType) return; // restoring the draft after a rebuild, not typing
                    // before = chars removed, count = chars inserted at 'start'
                    IDisplayService svc = Shell.service();
                    if (svc == null) return; // not connected: nothing to type into
                    try {
                        for (int i = 0; i < before; i++) svc.key(KeyEvent.KEYCODE_DEL);
                        for (int i = 0; i < count; i++) svc.keyChar((int) s.charAt(start + i));
                    } catch (RemoteException e) {
                        Shell.lost(svc);
                    }
                }

                @Override
                public void afterTextChanged(Editable s) {
                }
            });
            et.setOnEditorActionListener((v, actionId, event) -> {
                dexKey(KeyEvent.KEYCODE_ENTER);
                return true;
            });
            card.addView(et);
        }
        // the raw service error under the card, collapsed behind "Details" (spec item 1)
        if (state == DexSession.ERROR) {
            String det = DexSession.get().lastErrorDetail();
            if (det != null && !det.isEmpty()) {
                final TextView details = Ui.text(this, det, 12, false, Ui.text2(this));
                details.setPadding(0, dp(8), 0, 0);
                details.setVisibility(View.GONE);
                TextView detailsToggle = Ui.text(this, getString(R.string.common_details), 14, false, Ui.accent(this));
                detailsToggle.setPadding(0, dp(4), 0, 0);
                detailsToggle.setOnClickListener(v -> details.setVisibility(
                        details.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
                card.addView(detailsToggle);
                card.addView(details);
            }
        }
        // variant B (spec §5): no button, a hint where the switch is
        if (state == DexSession.ERROR && reason == DexSession.ERR_DEX_UNSUPPORTED) {
            TextView hint = Ui.text(this,
                    getString(R.string.dex_enable_hint),
                    14, false, fg);
            hint.setPadding(0, dp(8), 0, 0);
            card.addView(hint);
        }
        target.addView(card);
        restoreTypeDraft(draft);
    }

    private void refreshDex() {
        content.addView(groupHeader(getString(R.string.settings_dex_header)));
        LinearLayout card = card();
        card.addView(switchRow(getString(R.string.settings_dex_autostart),
                getString(R.string.settings_dex_autostart_desc),
                Prefs.dexAutoStart(this),
                (sw, on) -> Prefs.setDexAutoStart(this, on)));
        card.addView(switchRow(getString(R.string.settings_dex_stop_on_disconnect),
                getString(R.string.settings_dex_stop_desc),
                Prefs.dexStopOnDisconnect(this),
                (sw, on) -> Prefs.setDexStopOnDisconnect(this, on)));
        content.addView(card);
        // Advanced: DeX display — collapsed by default, expanded state only in memory
        int count = 4 + (Prefs.dexCustom(this) ? 2 : 0);
        content.addView(advancedHeader(getString(R.string.settings_advanced_dex_display_fmt, count),
                dexDisplayExpanded, () -> {
                    dexDisplayExpanded = !dexDisplayExpanded;
                    if (dexDisplayExpanded) dexDisplayExpansionAnim = true;
                    refresh();
                }));
        if (dexDisplayExpanded) {
            LinearLayout adv = card();
            int w = Prefs.dexW(this), h = Prefs.dexH(this);
            adv.addView(optionRow(getString(R.string.settings_resolution),
                    getString(R.string.settings_resolution_desc),
                    Prefs.dexResolutionAuto(this) ? getString(R.string.settings_resolution_auto) : w + " × " + h,
                    v -> chooseResolution()));
            if (Prefs.dexCustom(this)) {
                adv.addView(optionRow(getString(R.string.settings_custom_width),
                        getString(R.string.settings_custom_width_desc),
                        String.valueOf(w), v -> chooseCustomDim(true)));
                adv.addView(optionRow(getString(R.string.settings_custom_height),
                        getString(R.string.settings_custom_height_desc),
                        String.valueOf(h), v -> chooseCustomDim(false)));
            }
            adv.addView(optionRow(getString(R.string.settings_quality_profile),
                    getString(R.string.settings_quality_profile_desc),
                    dexQualityLabel(Prefs.dexQualityProfile(this)), v -> chooseQualityProfile()));
            adv.addView(switchRow(getString(R.string.settings_debug_dump),
                    getString(R.string.settings_debug_dump_desc),
                    Prefs.dexDumpEnabled(this),
                    (sw, on) -> Prefs.setDexDumpEnabled(this, on)));
            adv.addView(optionRow(getString(R.string.settings_dpi),
                    getString(R.string.settings_dpi_desc),
                    String.valueOf(Prefs.dexDpi(this)), v -> chooseDpi()));
            content.addView(adv);
            animateExpansion(adv, dexDisplayExpansionAnim);
            dexDisplayExpansionAnim = false;
        }
    }

    private void refreshInput() {
        content.addView(advancedHeader(getString(R.string.settings_group_input),
                inputAdvancedExpanded, () -> {
                    inputAdvancedExpanded = !inputAdvancedExpanded;
                    if (inputAdvancedExpanded) inputExpansionAnim = true;
                    refresh();
                }));
        if (!inputAdvancedExpanded) return;
        LinearLayout card = card();
        card.addView(optionRow(getString(R.string.settings_touchpad_sensitivity),
                getString(R.string.settings_touchpad_sensitivity_desc),
                Prefs.touchpadSensitivity(this) + "×", v -> chooseTouchpadSensitivity()));
        card.addView(optionRow(getString(R.string.settings_nav_bar_side),
                getString(R.string.settings_nav_bar_side_desc),
                Prefs.navRight(this) ? getString(R.string.settings_nav_right) : getString(R.string.settings_nav_left), v -> chooseNavSide()));
        card.addView(switchRow(getString(R.string.settings_pointer_buttons_knob),
                getString(R.string.settings_pointer_buttons_knob_desc),
                Prefs.pointerButtons(this), (sw, on) -> {
                    Prefs.setPointerButtons(this, on);
                    Mirror.settingsChanged();
                    if (on) tellPointer();
                }));
        card.addView(optionRow(getString(R.string.settings_touchpad_keyboard_phone),
                getString(R.string.settings_touchpad_keyboard_phone_desc),
                null, v -> { startActivity(new Intent(this, ControlModeActivity.class)); Ui.fade(this); }));
        content.addView(card);
        animateExpansion(card, inputExpansionAnim);
        inputExpansionAnim = false;
    }

    /** A collapsible group header (48 dp, chevron + title with the option count). */
    private LinearLayout advancedHeader(String title, boolean expanded, Runnable toggle) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(48));
        row.setPadding(dp(8), dp(8), dp(8), dp(8));
        ImageView chevron = new ImageView(this);
        chevron.setImageDrawable(Ui.icon(this,
                expanded ? R.drawable.ic_chevron_down : R.drawable.ic_chevron_right,
                Ui.accent(this)));
        chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(chevron, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView t = Ui.text(this, title, 14, true, Ui.text(this));
        // One line on narrow screens: a long Polish title must ellipsize,
        // not wrap to a second line under the chevron.
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(dp(12), 0, 0, 0);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(24), 0, 0);
        row.setLayoutParams(lp);
        row.setContentDescription(title);
        row.setOnClickListener(v -> toggle.run());
        return row;
    }

    private void refreshInCar() {
        content.addView(groupHeader(getString(R.string.home_section_in_car)));
        LinearLayout card = card();
        if (Prefs.last(this) == null) {
            // nothing has run on the car screen yet: say where to go (spec item 4)
            TextView first = Ui.text(this,
                    getString(R.string.settings_not_connected_yet),
                    14, false, Ui.text2(this));
            first.setPadding(0, dp(8), 0, dp(4));
            card.addView(first);
        }
        card.addView(switchRow(getString(R.string.settings_full_screen),
                getString(R.string.settings_full_screen_desc),
                Prefs.fullScreen(this),
                (sw, on) -> {
                    Prefs.setFullScreen(this, on);
                    Mirror.settingsChanged();
                }));
        if (Stretch.available()) {
            card.addView(switchRow(getString(R.string.settings_stretch_portrait),
                    getString(R.string.settings_stretch_desc),
                    Prefs.stretchPortrait(this),
                    (sw, on) -> {
                        Prefs.setStretchPortrait(this, on);
                        Mirror.settingsChanged();
                        Stretch.syncLater(this);
                    }));
        }
        card.addView(switchRow(getString(R.string.settings_keep_phone_on),
                getString(R.string.settings_keep_phone_on_desc),
                Prefs.keepPhoneOn(this),
                (sw, on) -> {
                    Prefs.setKeepPhoneOn(this, on);
                    Mirror.settingsChanged();
                }));
        card.addView(optionRow(getString(R.string.common_keyboard),
                getString(R.string.settings_keyboard_desc),
                Prefs.keyboardOnCar(this)
                        ? getString(R.string.settings_keyboard_on_car) : getString(R.string.settings_keyboard_on_phone),
                v -> chooseKeyboard()));
        content.addView(card);
    }

    private void chooseKeyboard() {
        String[] choices = {getString(R.string.settings_keyboard_on_car), getString(R.string.settings_keyboard_on_phone)};
        choose(getString(R.string.common_keyboard),
                Prefs.keyboardOnCar(this) ? choices[0] : choices[1],
                choices,
                which -> {
                    Prefs.setKeyboardOnCar(this, which == 0);
                    Mirror.settingsChanged();
                    refresh();
                });
    }

    private void chooseTouchpadSensitivity() {
        String[] choices = {"0.5×", "0.75×", "1.0×", "1.25×", "1.5×", "1.75×", "2.0×"};
        float[] values = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f};
        choose(getString(R.string.settings_touchpad_sensitivity),
                Prefs.touchpadSensitivity(this) + "×",
                choices,
                which -> {
                    Prefs.setTouchpadSensitivity(this, values[which]);
                    refresh();
                });
    }

    private void chooseNavSide() {
        String[] choices = {getString(R.string.settings_nav_left), getString(R.string.settings_nav_right)};
        choose(getString(R.string.settings_nav_bar_side),
                Prefs.navRight(this) ? getString(R.string.settings_nav_right) : getString(R.string.settings_nav_left),
                choices,
                which -> {
                    Prefs.setNavRight(this, which == 1);
                    Mirror.settingsChanged();
                    refresh();
                });
    }

    private void refreshUpdates() {
        content.addView(groupHeader(getString(R.string.settings_updates_support)));
        LinearLayout card = card();
        card.addView(switchRow(getString(R.string.settings_check_updates_auto),
                getString(R.string.settings_check_updates_auto_desc),
                Prefs.autoUpdate(this),
                (sw, on) -> Prefs.setAutoUpdate(this, on)));
        card.addView(optionRow(getString(R.string.settings_check_updates_now), null, null, v -> {
            Toast.makeText(this, getString(R.string.settings_checking_updates), Toast.LENGTH_SHORT).show();
            Updater.check(this, true, r -> {
                String m = r.error != null ? getString(R.string.settings_check_updates_failed_fmt, r.error)
                        : r.version != null ? getString(R.string.settings_update_ready_fmt, r.version)
                        : getString(R.string.settings_up_to_date);
                Toast.makeText(this, m, Toast.LENGTH_LONG).show();
            });
        }));
        card.addView(optionRow(getString(R.string.settings_copy_report), null, null, v -> copyReport()));
        card.addView(optionRow(getString(R.string.common_help),
                getString(R.string.settings_help_desc),
                null, v -> { startActivity(new Intent(this, HelpActivity.class)); Ui.fade(this); }));
        card.addView(optionRow(getString(R.string.settings_show_checklist_again),
                getString(R.string.settings_show_checklist_desc), null, v -> {
                    Prefs.resetOnboarding(this);
                    Toast.makeText(this, getString(R.string.settings_checklist_will_show), Toast.LENGTH_SHORT).show();
                }));
        content.addView(card);
    }


    // ------------------------------------------------------------------ building blocks

    /** Animate a just-expanded sub-group card in (200 ms, Decelerate); instant under reduced motion. */
    private void animateExpansion(LinearLayout card, boolean expanding) {
        if (!expanding || Ui.reducedMotion(this)) return;
        card.setAlpha(0f);
        card.setTranslationY(dp(8));
        card.animate().alpha(1f).translationY(0f).setDuration(200)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    /** A named group title on the single Settings screen: 17 sp medium (Ui.title), onSurface. */
    private TextView groupHeader(String label) {
        TextView h = Ui.title(this, label);
        // One line on narrow screens: current titles fit at 288 dp, so this
        // only keeps a future (or large-font) title from wrapping, not cutting.
        h.setSingleLine(true);
        h.setEllipsize(TextUtils.TruncateAt.END);
        h.setPadding(0, dp(24), 0, dp(8));
        return h;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(4), dp(16), dp(4));
        c.setBackground(Ui.round(Ui.surface(this), dp(16)));
        c.setLayoutParams(margins(dp(16), dp(8)));
        return c;
    }

    private LinearLayout.LayoutParams margins(int h, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(h, top, h, 0);
        return lp;
    }

    /** One half of the display-mode segmented control; states are applied in refreshMode. */
    private Button segment(String label, String mode) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setMinHeight(dp(48));
        b.setMinimumHeight(dp(48));
        b.setPadding(dp(8), 0, dp(8), 0);
        b.setOnClickListener(v -> selectMode(mode));
        return b;
    }

    private void styleSegment(Button b, boolean selected, boolean disabled) {
        b.setEnabled(!disabled);
        b.setAlpha(disabled ? 0.38f : 1f);
        if (selected && !disabled) {
            b.setTextColor(Ui.onPrimary(this));
            b.setBackground(Ui.round(Ui.primary(this), dp(8)));
        } else {
            b.setTextColor(Ui.onSurfaceVariant(this));
            b.setBackground(Ui.round(Ui.surfaceContainer(this), dp(8)));
        }
    }

    /** The label plus its one-sentence subtitle (13 sp, Ui.text2) under it. */
    private LinearLayout labelWithSubtitle(String label, String subtitle) {
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView l = Ui.text(this, label, 14, false, Ui.text(this));
        left.addView(l, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (subtitle != null) {
            TextView s = Ui.text(this, subtitle, 13, false, Ui.text2(this));
            s.setPadding(0, dp(2), 0, 0);
            left.addView(s, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return left;
    }

    /** A row: label (+ subtitle), an optional right-aligned value, an optional tap action. Min 56 dp. */
    private LinearLayout optionRow(String label, String subtitle, String value, View.OnClickListener tap) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        row.setPadding(dp(8), dp(8), dp(8), dp(8));
        row.addView(labelWithSubtitle(label, subtitle),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (value != null) {
            TextView v = Ui.text(this, value, 12, false, Ui.text2(this));
            row.addView(v);
        }
        if (tap != null) {
            row.setContentDescription(label);
            row.setOnClickListener(tap);
        }
        return row;
    }

    /** A row: label (+ subtitle) on the left, a Switch on the right. */
    private LinearLayout switchRow(String label, String subtitle, boolean on, Switch.OnCheckedChangeListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        row.setPadding(dp(8), dp(8), dp(8), dp(8));
        row.addView(labelWithSubtitle(label, subtitle),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = new Switch(this);
        sw.setContentDescription(label);
        sw.setChecked(on);
        sw.setOnCheckedChangeListener(l);
        row.addView(sw);
        return row;
    }

    /**
     * The one choice dialog: current value on top, single-choice list, Close only.
     * Picking an option applies it at once (dismiss, then onPick).
     */
    private void choose(String title, String current, String[] items, IntConsumer onPick) {
        int currentIndex = -1;
        for (int i = 0; i < items.length; i++) {
            if (items[i].equals(current)) {
                currentIndex = i;
                break;
            }
        }
        // Custom view, not setMessage + setSingleChoiceItems: on One UI the
        // presence of a message makes the choice list vanish, whatever the
        // builder call order. "Current: ..." as a plain TextView plus a
        // RadioGroup does not depend on that quirk.
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setPadding(dp(24), dp(8), dp(24), dp(8));
        view.addView(Ui.text(this,
                        getString(R.string.common_current_pick, current),
                        14, false, Ui.text2(this)),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        for (int i = 0; i < items.length; i++) {
            RadioButton button = new RadioButton(this);
            button.setText(items[i]);
            button.setId(View.generateViewId());
            group.addView(button, new RadioGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (i == currentIndex) group.check(button.getId());
        }
        view.addView(group, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(view)
                .setNegativeButton(getString(R.string.common_close), null)
                .show();
        for (int i = 0; i < group.getChildCount(); i++) {
            final int index = i;
            group.getChildAt(i).setOnClickListener(v -> {
                dialog.dismiss();
                onPick.accept(index);
            });
        }
    }
    // ------------------------------------------------------------------ actions

    private void selectMode(String mode) {
        boolean dex = "dex".equals(mode);
        if (dex && !DexSession.dexUsable()) return;
        if (DexSession.get().busy()) return;
        if (dex == Prefs.displayModeIsDex(this)) return;
        Prefs.setDisplayMode(this, mode);
        if (!dex) DexSession.get().stop();   // going back to apps stops the session
        refresh();
    }

    private void onSessionAction(int reason) {
        switch (reason) {
            case DexSession.ERR_NO_SHIZUKU:
            case DexSession.ERR_SHIZUKU_NOT_ALLOWED:
                openShizuku();
                break;
            default: // timeout, stream failed: try again
                DexSession.get().start(this);
                break;
        }
    }

    private void openShizuku() {
        String pkg = Shell.manager();
        Intent i = pkg == null ? null : getPackageManager().getLaunchIntentForPackage(pkg);
        if (i != null) startActivity(i);
    }

    private static String dexQualityLabel(String profile) {
        if (Prefs.QUALITY_AUTO.equals(profile)) return "Auto (car screen)";
        if (Prefs.QUALITY_PERFORMANCE.equals(profile)) return "Performance (1280 × 800)";
        if (Prefs.QUALITY_QUALITY.equals(profile)) return "Quality (1920 × 1080)";
        return "Custom";
    }

    private void chooseQualityProfile() {
        String[] profiles = {Prefs.QUALITY_AUTO, Prefs.QUALITY_PERFORMANCE, Prefs.QUALITY_QUALITY};
        String[] items = {
                "Auto (car screen)",
                "Performance (1280 × 800)",
                "Quality (1920 × 1080) — may heat the phone and drain the battery"};
        String current = Prefs.dexQualityProfile(this);
        // A Custom resolution is not a profile: preselect Performance, the safe default.
        if (!current.equals(Prefs.QUALITY_AUTO) && !current.equals(Prefs.QUALITY_PERFORMANCE)
                && !current.equals(Prefs.QUALITY_QUALITY)) current = Prefs.QUALITY_PERFORMANCE;
        choose("Quality profile", dexQualityLabel(current), items, which -> {
            String profile = profiles[which];
            if (profile.equals(Prefs.dexQualityProfile(this))) {
                refresh();
                return;
            }
            Prefs.setDexQualityProfile(this, profile);
            if (DexSession.get().state() == DexSession.ACTIVE) {
                Toast.makeText(this, "DeX will restart", Toast.LENGTH_SHORT).show();
                DexSession.get().restart(this);
            } else {
                Toast.makeText(this, "Quality profile changed — applies on the next DeX start",
                        Toast.LENGTH_SHORT).show();
            }
            refresh();
        });
    }
    private void chooseResolution() {
        int w = Prefs.dexW(this), h = Prefs.dexH(this);
        // fixed presets, no manual entry needed: w < 0 = Auto (car screen), w == 0 = Custom
        int[][] presets = {
                {-1, -1}, {1280, 720}, {1280, 800}, {1600, 900},
                {1920, 1080}, {1920, 1200}, {2560, 1440}, {0, 0}};
        String[] items = new String[presets.length];
        for (int i = 0; i < presets.length; i++) {
            items[i] = presets[i][0] < 0 ? getString(R.string.settings_resolution_auto)
                    : presets[i][0] == 0 ? getString(R.string.settings_resolution_custom) : presets[i][0] + " × " + presets[i][1];
        }
        String current = Prefs.dexResolutionAuto(this) ? getString(R.string.settings_resolution_auto)
                : Prefs.dexCustom(this) ? getString(R.string.settings_resolution_custom) : w + " × " + h;
        // A fixed size outside the presets has no matching row: preselect
        // Custom, as the old dialog did (picking it keeps the current values).
        boolean known = false;
        for (String item : items) if (item.equals(current)) { known = true; break; }
        if (!known) current = getString(R.string.settings_resolution_custom);
        choose(getString(R.string.settings_resolution), current, items, which -> {
                    if (presets[which][0] < 0) {
                        // Auto: at DeX start the display is sized to the car screen
                        boolean wasAuto = Prefs.dexResolutionAuto(this);
                        Prefs.setDexResolutionAuto(this, true);
                        Prefs.setDexCustom(this, false);
                        Prefs.noteDexResolution(this);
                        if (!wasAuto && DexSession.get().state() == DexSession.ACTIVE) {
                            Toast.makeText(this, getString(R.string.settings_dex_will_restart), Toast.LENGTH_SHORT).show();
                            DexSession.get().restart(this);
                        }
                        refresh();
                    } else if (presets[which][0] == 0) {
                        // Custom: keep the current values, show the two rows below
                        Prefs.setDexResolutionAuto(this, false);
                        Prefs.setDexCustom(this, true);
                        Prefs.noteDexResolution(this);
                        refresh();
                    } else {
                        Prefs.setDexResolutionAuto(this, false);
                        Prefs.setDexCustom(this, false);
                        applyDexSize(presets[which][0], presets[which][1]);
                    }
                });
    }

    private void chooseCustomDim(boolean width) {
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(String.valueOf(width ? Prefs.dexW(this) : Prefs.dexH(this)));
        et.setSelection(et.length());
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(width ? getString(R.string.settings_custom_width) : getString(R.string.settings_custom_height))
                .setView(et)
                .setPositiveButton(getString(R.string.common_save), null)
                .setNegativeButton(getString(R.string.common_cancel), null)
                .create();
        d.setOnShowListener(dlg -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String s = et.getText().toString().trim();
            int n;
            try {
                n = Integer.parseInt(s);
            } catch (NumberFormatException e) {
                et.setError(getString(R.string.settings_number_pixels));
                return;
            }
            int min = width ? 480 : 320, max = width ? 3840 : 2160;
            if (n < min || n > max) {
                et.setError(min + "–" + max);
                return;
            }
            if (n % 2 != 0) {
                et.setError(getString(R.string.settings_must_be_even));
                return;
            }
            int w = width ? n : Prefs.dexW(this), h = width ? Prefs.dexH(this) : n;
            if (w <= h) {
                et.setError(getString(R.string.settings_width_greater_height));
                return;
            }
            applyDexSize(w, h);
            d.dismiss();
        }));
        d.show();
    }

    private void applyDexSize(int w, int h) {
        Prefs.setDexSize(this, w, h);
        Prefs.noteDexResolution(this);
        if (DexSession.get().state() == DexSession.ACTIVE) {
            Toast.makeText(this, getString(R.string.settings_dex_will_restart), Toast.LENGTH_SHORT).show();
            DexSession.get().restart(this);
        }
        refresh();
    }

    private void chooseDpi() {
        int[] values = {160, 213, 240, 320};
        String[] items = {"160", "213", "240", "320"};
        choose(getString(R.string.settings_dpi), String.valueOf(Prefs.dexDpi(this)), items, which -> {
            Prefs.setDexDpi(this, values[which]);
            if (DexSession.get().state() == DexSession.ACTIVE) {
                Toast.makeText(this, getString(R.string.settings_dex_will_restart), Toast.LENGTH_SHORT).show();
                DexSession.get().restart(this);
            }
            refresh();
        });
    }

    private void tellPointer() {
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.settings_pointer_buttons))
                .setMessage(getString(R.string.settings_pointer_buttons_body))
                .setPositiveButton(getString(R.string.common_ok), null)
                .show();
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    /**
     * The one setup checklist (spec items 3+4): Shizuku running, AnyAuto allowed in it,
     * DeX mode (when the phone has DeX), the car connected once. Shown until all work.
     */
    private void refreshSetup() {
        Shell.State shell = Shell.state();
        boolean running = shell == Shell.State.READY || shell == Shell.State.CONNECTING;
        boolean allowed = shell == Shell.State.READY;
        boolean dexSupported = DexSession.dexSupported();
        boolean dexOn = Prefs.displayModeIsDex(this);
        boolean carEver = Prefs.last(this) != null;
        if (running && allowed && (!dexSupported || dexOn) && carEver) return;
        content.addView(groupHeader(getString(R.string.settings_finish_setup)));
        LinearLayout card = card();
        setupRow(card, getString(R.string.settings_setup_shizuku),
                running ? getString(R.string.settings_status_running) : shell == Shell.State.NO_SHIZUKU ? getString(R.string.settings_status_not_installed) : getString(R.string.settings_status_not_running),
                running ? null : v -> openShizuku());
        setupRow(card, getString(R.string.settings_setup_anyauto_in_shizuku), allowed ? getString(R.string.settings_status_allowed) : getString(R.string.settings_status_not_allowed),
                allowed ? null : v -> openShizuku());
        if (dexSupported)
            setupRow(card, getString(R.string.settings_setup_dex_mode), dexOn ? getString(R.string.settings_status_on) : getString(R.string.settings_status_off), dexOn ? null : v -> selectMode("dex"));
        setupRow(card, getString(R.string.settings_setup_connected), carEver ? getString(R.string.settings_status_yes) : getString(R.string.settings_status_not_yet), null);
        content.addView(card);
    }

    private void setupRow(LinearLayout card, String title, String value, View.OnClickListener fix) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = Ui.text(this, title, 14, false, Ui.text(this));
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView v = Ui.text(this, value, 14, true, fix == null ? Ui.accent(this) : Ui.text2(this));
        row.addView(v);
        row.setPadding(0, fix == null ? dp(4) : dp(8), 0, fix == null ? dp(4) : dp(8));
        if (fix != null) row.setOnClickListener(fix);
        card.addView(row);
    }

    /** Diagnostics (PRIV-73): what support needs without logcat, from Prefs and the live state. */
    private void refreshDiagnosticsInto(LinearLayout host) {
        host.addView(groupHeader(getString(R.string.settings_group_diagnostics)));
        LinearLayout card = card();
        card.addView(optionRow("App version", null, appVersion(), null));
        card.addView(optionRow("Android", null,
                "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")", null));
        card.addView(optionRow("Device", null,
                Build.MANUFACTURER + " " + Build.MODEL, null));
        card.addView(optionRow("Mode", null,
                Prefs.displayModeIsDex(this) ? "DeX" : "apps", null));
        card.addView(optionRow("Shizuku", null,
                Shell.state() == Shell.State.READY ? "Yes" : "No", null));
        String lastError = Prefs.lastDexError(this);
        boolean hasError = lastError != null && !lastError.isEmpty();
        card.addView(optionRow("Last error", hasError ? lastError : null,
                hasError ? formatWhen(Prefs.lastDexErrorAt(this)) : "None", null));
        long lastSuccess = Prefs.lastDexSuccessAt(this);
        card.addView(optionRow("Last successful session", null,
                lastSuccess > 0 ? formatWhen(lastSuccess) : "Never", null));
        card.addView(optionRow("Session counters", "Starts / successful / errors",
                Prefs.dexStarts(this) + " / " + Prefs.dexSuccesses(this) + " / "
                        + Prefs.dexErrors(this), null));
        card.addView(optionRow("Share diagnostics", "Text only — no files, no personal data.",
                null, v -> shareReport()));
        host.addView(card);
    }

    private String appVersion() {
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return getString(R.string.settings_report_version_fmt, pi.versionName, pi.versionCode);
        } catch (Exception e) {
            return getString(R.string.settings_report_unknown);
        }
    }

    private static String formatWhen(long when) {
        return DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(new Date(when));
    }

    /** The version, session, settings and persisted diagnostics, as one shareable text. */
    private String buildReport() {
        DexSession session = DexSession.get();
        StringBuilder sb = new StringBuilder(getString(R.string.settings_report_title) + "\n");
        sb.append(getString(R.string.settings_report_app)).append(appVersion()).append('\n');
        sb.append(getString(R.string.settings_report_android)).append(Build.VERSION.RELEASE)
                .append(getString(R.string.settings_report_api_fmt, Build.VERSION.SDK_INT)).append("\n");
        sb.append(getString(R.string.settings_report_device)).append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        sb.append(getString(R.string.settings_report_shizuku)).append(Shell.state()).append('\n');
        sb.append(getString(R.string.settings_report_dex_session)).append(DexSession.label(this, session.state(), session.errorReason()));
        String recorded = Prefs.lastDexError(this);
        if (recorded != null && !recorded.isEmpty()) {
            sb.append('\n').append(getString(R.string.settings_report_last_error)).append(recorded);
            if (Prefs.lastDexErrorAt(this) > 0) {
                sb.append(" (").append(formatWhen(Prefs.lastDexErrorAt(this))).append(')');
            }
            sb.append('\n');
        } else {
            String detail = session.lastErrorDetail();
            if (detail != null && !detail.isEmpty()) sb.append('\n').append(getString(R.string.settings_report_last_error)).append(detail);
        }
        sb.append(getString(R.string.settings_report_last_success))
                .append(Prefs.lastDexSuccessAt(this) > 0
                        ? formatWhen(Prefs.lastDexSuccessAt(this)) : getString(R.string.settings_report_never)).append('\n');
        sb.append(getString(R.string.settings_report_counters_fmt, Prefs.dexStarts(this), Prefs.dexSuccesses(this), Prefs.dexErrors(this))).append('\n');
        sb.append(getString(R.string.settings_report_mode)).append(Prefs.displayModeIsDex(this) ? getString(R.string.settings_report_mode_dex) : getString(R.string.settings_report_mode_apps)).append('\n');
        sb.append(getString(R.string.settings_report_resolution)).append(Prefs.dexResolutionAuto(this)
                        ? getString(R.string.settings_report_auto_fmt, Prefs.dexW(this), Prefs.dexH(this))
                        : getString(R.string.settings_report_dimensions_fmt, Prefs.dexW(this), Prefs.dexH(this)))
                .append(getString(R.string.settings_report_dpi_fmt, Prefs.dexDpi(this))).append('\n');
        sb.append(getString(R.string.settings_report_autostart_fmt, Prefs.dexAutoStart(this) ? getString(R.string.settings_report_on) : getString(R.string.settings_report_off))).append('\n');
        sb.append(getString(R.string.settings_report_stop_on_disconnect_fmt, Prefs.dexStopOnDisconnect(this) ? getString(R.string.settings_report_on) : getString(R.string.settings_report_off))).append('\n');
        return sb.toString();
    }

    /** One tap: the report, on the clipboard (spec item 5). */
    private void copyReport() {
        android.content.ClipboardManager cm =
                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(android.content.ClipData.newPlainText(getString(R.string.settings_report_title), buildReport()));
        Toast.makeText(this, getString(R.string.settings_report_copied), Toast.LENGTH_SHORT).show();
    }

    /** One ACTION_SEND: the same report, as plain text, for any text app. */
    private void shareReport() {
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TEXT, buildReport());
        startActivity(Intent.createChooser(intent, getString(R.string.settings_share_diagnostics)));
    }

    /**
     * What AnyAuto does with the shell rights (spec item 6): the user should be able to answer
     * "what is this app doing in Shizuku?" without reading the README.
     */
    private void refreshTrust() {
        content.addView(groupHeader(getString(R.string.settings_group_privacy)));
        LinearLayout card = card();
        String[] lines = {
                getString(R.string.settings_trust_1),
                getString(R.string.settings_trust_2),
                getString(R.string.settings_trust_3),
                getString(R.string.settings_trust_4),
        };
        for (String l : lines) {
            // 13 sp, not Ui.caption's 12: these four points are the only
            // privacy facts, and must stay readable in dark mode (PRIV-82).
            TextView t = Ui.text(this, "• " + l, 13, false, Ui.onSurfaceVariant(this));
            t.setPadding(0, dp(2), 0, dp(2));
            card.addView(t);
        }
        content.addView(card);
    }

    /** The app that is on the DeX display now, back with one tap (spec item 7). */
    private void launchLastDexApp() {
        try {
            IDisplayService s = Shell.service();
            if (s == null) {
                Toast.makeText(this, getString(R.string.settings_shizuku_unavailable), Toast.LENGTH_SHORT).show();
                return;
            }
            String component = s.dexTopApp();
            if (component == null || component.isEmpty() || component.contains("launcher")) {
                Toast.makeText(this, getString(R.string.settings_no_app_in_dex), Toast.LENGTH_SHORT).show();
                return;
            }
            String result = s.launchDexApp(component);
            Toast.makeText(this, "ok".equals(result) ? getString(R.string.settings_opened_fmt, component.split("/")[0]) : result,
                    Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, e.toString(), Toast.LENGTH_SHORT).show();
        }
    }
    /** One key into the display the input goes to right now (spec §5: ENTER from the field). */
    private void dexKey(int keyCode) {
        IDisplayService svc = Shell.service();
        if (svc == null) return;
        try {
            svc.key(keyCode);
        } catch (RemoteException e) {
            Shell.lost(svc);
        }
    }
}
