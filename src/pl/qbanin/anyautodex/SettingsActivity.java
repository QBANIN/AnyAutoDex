package pl.qbanin.anyautodex;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.provider.Settings;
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
 * Settings (spec: docs/ui-dex-mode.md, hub redesign PRIV-84): a hub of category buttons
 * (Mode &amp; DeX session, DeX, Control &amp; input, In the car, Updates &amp; support,
 * Diagnostics, Privacy &amp; trust) plus a conditional Finish-setup card; each category is
 * its own screen in this one Activity. Display mode (apps / Samsung DeX), the DeX session's
 * state and options, the in-car toggles and updates live behind those categories.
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
    // Hub navigation (PRIV-84): null = hub, otherwise the category on screen.
    private Category activeCategory;
    // Hub scroll position, restored when returning from a category.
    private int hubScrollY;
    // the session state already announced for screen readers (spec item 11), -1 = none yet
    private int announcedSession = -1;

    private enum Category {
        MODE_SESSION(R.string.settings_cat_mode_session, R.drawable.ic_apps),
        DEX(R.string.settings_cat_dex, R.drawable.ic_shell),
        INPUT(R.string.settings_cat_input, R.drawable.ic_touch),
        IN_CAR(R.string.settings_cat_in_car, R.drawable.ic_car),
        UPDATES(R.string.settings_cat_updates, R.drawable.ic_search),
        DIAGNOSTICS(R.string.settings_cat_diagnostics, R.drawable.ic_phone_alert),
        PRIVACY(R.string.settings_cat_privacy, R.drawable.ic_shield),
        SETUP(R.string.settings_cat_setup, R.drawable.ic_check);

        final int titleRes, iconRes;

        Category(int titleRes, int iconRes) {
            this.titleRes = titleRes;
            this.iconRes = iconRes;
        }
    }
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
        // Wide screens: keep the phone-shaped settings list capped at 720 dp and centred.
        if (getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density > 720) {
            ScrollView.LayoutParams lp = new ScrollView.LayoutParams(dp(720), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.TOP;
            content.setLayoutParams(lp);
        }
        // Back from a category returns to the hub (scroll restored); at the hub it exits.
        // (No AndroidX here, so the plain onBackPressed override below does the job.)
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
        FloatingDexService.sync(this);
    }

    @Override
    protected void onPause() {
        DexSession.get().removeListener(this::refreshSessionOnly);
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (activeCategory != null) {
            goBack();
        } else {
            super.onBackPressed();
        }
    }

    // ------------------------------------------------------------------ sections

    void refresh() {
        refresh(false);
    }

    /** Rebuild the current screen: the hub, or the open category. startAtTop resets the scroll. */
    private void refresh(boolean startAtTop) {
        int sy = startAtTop ? 0 : scroll.getScrollY();
        TypeDraft draft = captureTypeDraft();
        content.removeAllViews();
        if (activeCategory == null) {
            refreshHub();
        } else {
            refreshCategory(activeCategory, draft);
        }
        // a state change shouldn't lose the scroll position (the rebuild during STARTING)
        scroll.post(() -> scroll.scrollTo(0, sy));
    }

    private void openCategory(Category category) {
        hubScrollY = scroll.getScrollY();
        activeCategory = category;
        refresh(true);
        transitionIn();
    }

    private void goBack() {
        activeCategory = null;
        refresh(false);
        scroll.post(() -> scroll.scrollTo(0, hubScrollY));
        transitionIn();
    }

    /** 200 ms fade-in for a hub/category switch; a no-op under reduced motion. */
    private void transitionIn() {
        if (Ui.reducedMotion(this)) return;
        content.setAlpha(0f);
        content.animate().alpha(1f).setDuration(200).start();
    }

    /** The hub: an optional Finish-setup attention card, then one button per category. */
    private void refreshHub() {
        int[] setup = new SettingsSetup(this).setupProgress();
        if (setup[0] < setup[1]) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(0, 0, 0, 0);
            card.setBackground(Ui.round(Ui.primaryContainer(this), dp(16)));
            card.setLayoutParams(SettingsRows.margins(this, dp(16), dp(8)));
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(64));
            row.setPadding(dp(16), dp(8), dp(16), dp(8));
            row.setContentDescription(getString(R.string.settings_cat_setup) + ": "
                    + getString(R.string.settings_cat_setup_subtitle_fmt, setup[0], setup[1]));
            row.setOnClickListener(v -> openCategory(Category.SETUP));
            row.addView(SettingsRows.iconContainer(this, R.drawable.ic_check, Ui.primaryContainer(this),
                    Ui.onPrimaryContainer(this)));
            TextView title = Ui.text(this, getString(R.string.settings_cat_setup), 14, true,
                    Ui.onPrimaryContainer(this));
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setPadding(dp(12), 0, 0, 0);
            row.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView sub = Ui.text(this,
                    getString(R.string.settings_cat_setup_subtitle_fmt, setup[0], setup[1]),
                    13, false, Ui.onPrimaryContainer(this));
            sub.setPadding(dp(12), 0, 0, 0);
            row.addView(sub);
            row.addView(SettingsRows.chevron(this, Ui.onPrimaryContainer(this)));
            card.addView(row);
            content.addView(card);
        }
        LinearLayout hubCard = new LinearLayout(this);
        hubCard.setOrientation(LinearLayout.VERTICAL);
        hubCard.setBackground(Ui.round(Ui.surface(this), dp(16)));
        hubCard.setLayoutParams(SettingsRows.margins(this, dp(16), dp(8)));
        Category[] order = {
                Category.MODE_SESSION, Category.DEX, Category.INPUT, Category.IN_CAR,
                Category.UPDATES, Category.DIAGNOSTICS, Category.PRIVACY};
        for (Category c : order) {
            if (c == Category.DEX && !Prefs.displayModeIsDex(this)) continue; // DeX settings are DeX-mode only
            if (hubCard.getChildCount() > 0) {
                View divider = new View(this);
                divider.setBackgroundColor(Ui.outlineVariant(this));
                divider.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
                hubCard.addView(divider);
            }
            hubCard.addView(categoryRow(c));
        }
        content.addView(hubCard);
    }

    /** One hub row: 40 dp icon container, title, live subtitle, chevron. Min 64 dp. */
    private LinearLayout categoryRow(Category c) {
        boolean sessionError = c == Category.MODE_SESSION && DexSession.get().state() == DexSession.ERROR;
        int containerBg = sessionError ? Ui.errorContainer(this) : Ui.primaryContainer(this);
        int iconTint = sessionError ? Ui.onErrorContainer(this) : Ui.onPrimaryContainer(this);
        String title = getString(c.titleRes);
        String subtitle = categorySubtitle(c);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(64));
        row.setPadding(dp(16), dp(8), dp(16), dp(8));
        row.setFocusable(true);
        row.setContentDescription(title + ": " + subtitle);
        row.setOnClickListener(v -> openCategory(c));
        row.addView(SettingsRows.iconContainer(this, c.iconRes, containerBg, iconTint));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, 0, 0);
        TextView t = Ui.text(this, title, 14, true, Ui.onSurface(this));
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(t, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView s = Ui.text(this, subtitle, 13, false, Ui.onSurfaceVariant(this));
        s.setMaxLines(2);
        s.setEllipsize(TextUtils.TruncateAt.END);
        s.setPadding(0, dp(2), 0, 0);
        texts.addView(s, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(SettingsRows.chevron(this, Ui.onSurfaceVariant(this)));
        return row;
    }

    /** The live one-line summary under a hub row title (PRIV-84 §4). */
    private String categorySubtitle(Category c) {
        switch (c) {
            case MODE_SESSION:
                if (!Prefs.displayModeIsDex(this)) return getString(R.string.common_apps);
                return getString(R.string.settings_cat_mode_session_dex_fmt,
                        DexSession.label(this, DexSession.get().state(), DexSession.get().errorReason()));
            case DEX: {
                String resolution = Prefs.dexResolutionAuto(this)
                        ? getString(R.string.settings_resolution_auto)
                        : Prefs.dexW(this) + " × " + Prefs.dexH(this);
                return getString(R.string.settings_cat_dex_subtitle_fmt, resolution, Prefs.dexDpi(this));
            }
            case INPUT:
                return getString(R.string.settings_cat_input_subtitle_fmt,
                        String.valueOf(Prefs.touchpadSensitivity(this)),
                        Prefs.navRight(this) ? getString(R.string.settings_nav_right)
                                : getString(R.string.settings_nav_left));
            case IN_CAR:
                return getString(R.string.settings_cat_in_car_subtitle_fmt,
                        SettingsRows.cap(Prefs.fullScreen(this) ? getString(R.string.settings_report_on)
                                : getString(R.string.settings_report_off)),
                        Prefs.keyboardOnCar(this) ? getString(R.string.settings_keyboard_on_car)
                                : getString(R.string.settings_keyboard_on_phone));
            case UPDATES:
                return getString(R.string.settings_cat_updates_subtitle_fmt,
                        SettingsRows.cap(Prefs.autoUpdate(this) ? getString(R.string.settings_report_on)
                                : getString(R.string.settings_report_off)));
            case DIAGNOSTICS: {
                long last = Prefs.lastDexSuccessAt(this);
                return getString(R.string.settings_cat_diagnostics_subtitle_fmt,
                        last > 0 ? SettingsReport.formatWhen(last) : SettingsRows.cap(getString(R.string.settings_report_never)),
                        Prefs.dexStarts(this), Prefs.dexSuccesses(this), Prefs.dexErrors(this));
            }
            case PRIVACY:
                return getString(R.string.settings_cat_privacy_subtitle);
            case SETUP: {
                int[] setup = new SettingsSetup(this).setupProgress();
                return getString(R.string.settings_cat_setup_subtitle_fmt, setup[0], setup[1]);
            }
            default:
                return "";
        }
    }


    /** A 40 dp icon container (12 dp radius) with a decorative 24 dp icon inside. */


    /** A category screen: back bar (48 dp target, category title 17 sp), then the category body. */
    private void refreshCategory(Category category, TypeDraft draft) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(dp(48));
        bar.setPadding(0, dp(8), 0, dp(8));
        LinearLayout back = new LinearLayout(this);
        back.setGravity(Gravity.CENTER);
        back.setMinimumWidth(dp(48));
        back.setMinimumHeight(dp(48));
        back.setContentDescription(getString(R.string.common_back));
        back.setOnClickListener(v -> goBack());
        ImageView backIcon = new ImageView(this);
        backIcon.setImageDrawable(Ui.icon(this, R.drawable.ic_back, Ui.onSurface(this)));
        backIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        back.addView(backIcon, new LinearLayout.LayoutParams(dp(24), dp(24)));
        bar.addView(back);
        TextView title = Ui.title(this, getString(category.titleRes));
        title.setPadding(dp(4), 0, 0, 0);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        content.addView(bar);
        View barDivider = new View(this);
        barDivider.setBackgroundColor(Ui.outlineVariant(this));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        divLp.setMargins(dp(16), 0, dp(16), 0);
        content.addView(barDivider, divLp);
        switch (category) {
            case MODE_SESSION:
                refreshMode(content);
                if (sessionVisible()) {
                    if (sessionContainer == null) {
                        sessionContainer = new LinearLayout(this);
                        sessionContainer.setOrientation(LinearLayout.VERTICAL);
                    }
                    content.addView(sessionContainer);
                    refreshSessionInto(sessionContainer, draft);
                } else {
                    LinearLayout card = SettingsRows.card(this);
                    TextView info = Ui.text(this, getString(R.string.settings_cat_session_hidden),
                            14, false, Ui.onSurfaceVariant(this));
                    info.setPadding(0, dp(8), 0, dp(8));
                    card.addView(info);
                    content.addView(card);
                }
                break;
            case DEX:
                new SettingsScreens(this).refreshDex(content);
                break;
            case INPUT:
                new SettingsScreens(this).refreshInput(content);
                break;
            case IN_CAR:
                new SettingsScreens(this).refreshInCar(content);
                break;
            case UPDATES:
                new SettingsScreens(this).refreshUpdates(content);
                break;
            case DIAGNOSTICS:
                if (diagnosticsContainer == null) {
                    diagnosticsContainer = new LinearLayout(this);
                    diagnosticsContainer.setOrientation(LinearLayout.VERTICAL);
                }
                content.addView(diagnosticsContainer);
                new SettingsReport(this).refreshDiagnosticsInto(diagnosticsContainer);
                break;
            case PRIVACY:
                new SettingsScreens(this).refreshTrust(content);
                break;
            case SETUP:
                new SettingsSetup(this).refreshSetupInto(content);
                break;
        }
    }

    /** A session change rebuilds only the session card, keeping draft, focus and scroll. */
    private void refreshSessionOnly() {
        if (activeCategory == null) {
            refresh(); // hub subtitles carry the live session state
            return;
        }
        if (activeCategory != Category.MODE_SESSION) return; // re-read on return to the category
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
            new SettingsReport(this).refreshDiagnosticsInto(diagnosticsContainer);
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

    private void refreshMode(LinearLayout target) {
        boolean dexMode = Prefs.displayModeIsDex(this);
        boolean supported = DexSession.dexSupported();
        boolean usable = DexSession.dexUsable();
        boolean busy = DexSession.get().busy();

        LinearLayout segs = new LinearLayout(this);
        segs.setOrientation(LinearLayout.HORIZONTAL);
        segs.setPadding(dp(4), dp(8), dp(4), dp(4));
        segs.setBackground(Ui.round(Ui.surface(this), dp(12)));
        Button apps = SettingsDialogs.segment(this, getString(R.string.common_apps), "apps", v -> selectMode("apps"));
        Button dex = SettingsDialogs.segment(this, getString(R.string.settings_mode_dex), "dex", v -> selectMode("dex"));
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(48), 1);
        half.setMargins(0, 0, dp(4), 0);
        apps.setLayoutParams(half);
        dex.setLayoutParams(half);
        segs.addView(apps);
        segs.addView(dex);
        target.addView(segs);

        SettingsDialogs.styleSegment(this, apps, !dexMode, busy);
        SettingsDialogs.styleSegment(this, dex, dexMode, busy || !usable);

        TextView note = null;
        if (!usable) {
            note = Ui.text(this, getString(R.string.settings_dex_requires_samsung), 14, false, Ui.text2(this));
            note.setPadding(0, dp(8), 0, 0);
            target.addView(note);
        } else if (!supported) {
            // no samsung dex api here: the service runs a "DeX-like" desktop on its own
            // virtual display instead (DisplayService.aospDex)
            note = Ui.text(this, getString(R.string.settings_dex_no_samsung), 14, false, Ui.text2(this));
            note.setPadding(0, dp(8), 0, 0);
            target.addView(note);
        }
    }

    private void refreshSessionInto(LinearLayout target, TypeDraft draft) {
        target.removeAllViews();
        target.addView(SettingsRows.groupHeader(this, getString(R.string.settings_dex_session)));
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
            ab.setOnClickListener(v -> new SettingsScreens(this).onSessionAction(reason));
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
        card.setLayoutParams(SettingsRows.margins(this, dp(16), dp(8)));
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
                new SettingsScreens(this).dexKey(KeyEvent.KEYCODE_ENTER);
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

    /** Floating button switch: without the overlay permission, ask for it and start on return. */




    /** A category card: surface, 16 dp radius, and a 1 dp divider between tagged rows. */



    /** One half of the display-mode segmented control; states are applied in refreshMode. */


    /** The label plus its one-sentence subtitle (13 sp, Ui.text2) under it. */

    /** A row: label (+ subtitle), an optional right-aligned value, an optional tap action. Min 56 dp. */

    /** A row: label (+ subtitle) on the left, a Switch on the right. */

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

    void selectMode(String mode) {
        boolean dex = "dex".equals(mode);
        if (dex && !DexSession.dexUsable()) return;
        if (DexSession.get().busy()) return;
        if (dex == Prefs.displayModeIsDex(this)) return;
        Prefs.setDisplayMode(this, mode);
        if (!dex) DexSession.get().stop();   // going back to apps stops the session
        refresh();
    }


    void openShizuku() {
        String pkg = Shell.manager();
        Intent i = pkg == null ? null : getPackageManager().getLaunchIntentForPackage(pkg);
        if (i != null) startActivity(i);
    }







    private int dp(float v) {
        return Ui.dp(this, v);
    }

    /**
     * The one setup checklist (spec items 3+4): Shizuku running, AnyAuto allowed in it,
     * DeX mode (when the phone has DeX), the car connected once. Returns {done, total};
     * the hub shows the attention card while done &lt; total.
     */

    /** The Finish-setup checklist as a category screen (same rows and actions as before). */


    /** Diagnostics (PRIV-73): what support needs without logcat, from Prefs and the live state. */



    /** The version, session, settings and persisted diagnostics, as one shareable text. */

    /** One tap: the report, on the clipboard (spec item 5). */

    /** One ACTION_SEND: the same report, as plain text, for any text app. */

    /**
     * What AnyAuto does with the shell rights (spec item 6): the user should be able to answer
     * "what is this app doing in Shizuku?" without reading the README.
     */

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
}
