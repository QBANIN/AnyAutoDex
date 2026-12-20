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
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Settings (spec: docs/ui-dex-mode.md): display mode (apps / Samsung DeX), the DeX session's
 * state and options, the in-car toggles that used to live in the phone's overflow menu, and
 * updates. Sections: Display mode, DeX session, DeX options (visible in DeX mode only),
 * In the car, Updates.
 */
public final class SettingsActivity extends Activity {
    private ScrollView scroll;
    private LinearLayout content;
    // the session state already announced for screen readers (spec item 11), -1 = none yet
    private int announcedSession = -1;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Shell.init(this);
        setTitle("Settings");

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
        DexSession.get().addListener(this::refresh);
        DexSession.get().sync();
    }

    @Override
    protected void onPause() {
        DexSession.get().removeListener(this::refresh);
        super.onPause();
    }

    // ------------------------------------------------------------------ sections

    private void refresh() {
        int sy = scroll.getScrollY();
        content.removeAllViews();
        refreshSetup();
        refreshMode();
        refreshSession();
        if (Prefs.displayModeIsDex(this)) refreshOptions();
        refreshInCar();
        refreshTrust();
        refreshUpdates();
        // a state change shouldn't lose the scroll position (the rebuild during STARTING)
        scroll.post(() -> scroll.scrollTo(0, sy));
    }

    private void refreshMode() {
        content.addView(header("Display mode", true));
        boolean dexMode = Prefs.displayModeIsDex(this);
        boolean supported = DexSession.dexSupported();
        boolean usable = DexSession.dexUsable();
        boolean busy = DexSession.get().busy();

        LinearLayout segs = new LinearLayout(this);
        segs.setOrientation(LinearLayout.HORIZONTAL);
        segs.setPadding(0, dp(8), 0, 0);
        Button apps = segment("Apps", "apps");
        Button dex = segment("Samsung DeX", "dex");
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
            note = Ui.text(this, "Requires a Samsung phone with Samsung DeX", 14, false, Ui.text2(this));
            note.setPadding(0, dp(8), 0, 0);
            content.addView(note);
        } else if (!supported) {
            // no samsung dex api here: the service runs a "DeX-like" desktop on its own
            // virtual display instead (DisplayService.aospDex)
            note = Ui.text(this, "No Samsung DeX here: a DeX-like desktop runs on the virtual display", 14, false, Ui.text2(this));
            note.setPadding(0, dp(8), 0, 0);
            content.addView(note);
        }
    }

    private void refreshSession() {
        content.addView(header("DeX session", false));
        int state = DexSession.get().state();
        int reason = DexSession.get().errorReason();
        // a screen reader should hear a state change, once per change (spec item 11)
        if (announcedSession != state) {
            announcedSession = state;
            content.announceForAccessibility(DexSession.label(state, reason));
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
        TextView t = Ui.text(this, DexSession.label(state, reason), 14, true, fg);
        t.setPadding(dp(12), 0, 0, 0);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        String action = DexSession.actionLabel(state, reason);
        if (action != null) {
            Button ab = Ui.textButton(this, action);
            ab.setOnClickListener(v -> onSessionAction(reason));
            row.addView(ab);
        }
        if (state == DexSession.ACTIVE) {
            // an explicit stop, independent of the mode and auto-start settings
            Button stopB = Ui.textButton(this, "Stop DeX");
            stopB.setOnClickListener(v -> DexSession.get().stop());
            row.addView(stopB);
        }
        if (state == DexSession.OFF && Prefs.displayModeIsDex(this)) {
            // DeX is the mode but the session is off: start it right here (review n2)
            Button startB = Ui.textButton(this, "Start DeX");
            startB.setOnClickListener(v -> DexSession.get().start(this));
            row.addView(startB);
        }
        if (state == DexSession.ACTIVE) {
            // the app that is on the DeX display now, back with one tap (spec item 7)
            Button lastB = Ui.textButton(this, "Last app");
            lastB.setOnClickListener(v -> launchLastDexApp());
            row.addView(lastB);
        }

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        card.setBackground(Ui.round(bg, dp(12)));
        card.setLayoutParams(margins(dp(16), dp(8)));
        card.addView(row);
        // "Type into DeX" (spec §5): typing here lands in the focused field on the DeX
        // desktop (keyChar per char, DEL on delete, ENTER on the IME action); drawn only
        // while the session is ACTIVE, like the "Stop DeX" button above
        if (state == DexSession.ACTIVE) {
            TextView typeLabel = Ui.text(this, "Type into DeX", 14, true, fg);
            typeLabel.setPadding(0, dp(12), 0, dp(4));
            card.addView(typeLabel);

            EditText et = new EditText(this);
            et.setHint("Text goes to the focused field on the DeX screen");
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
                TextView detailsToggle = Ui.text(this, "Details", 14, false, Ui.accent(this));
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
                    "Enable DeX in phone Settings (General management → Advanced features → Samsung DeX)",
                    14, false, fg);
            hint.setPadding(0, dp(8), 0, 0);
            card.addView(hint);
        }
        content.addView(card);
    }

    private void refreshOptions() {
        content.addView(header("DeX options", false));
        LinearLayout card = card();
        int w = Prefs.dexW(this), h = Prefs.dexH(this);
        card.addView(optionRow("Resolution", Prefs.dexResolutionAuto(this) ? "Auto (car screen)" : w + " × " + h, v -> chooseResolution()));
        if (Prefs.dexCustom(this)) {
            card.addView(optionRow("Custom width", String.valueOf(w), v -> chooseCustomDim(true)));
            card.addView(optionRow("Custom height", String.valueOf(h), v -> chooseCustomDim(false)));
        }
        card.addView(optionRow("DPI", String.valueOf(Prefs.dexDpi(this)), v -> chooseDpi()));
        card.addView(switchRow("Start DeX with Android Auto", Prefs.dexAutoStart(this),
                (sw, on) -> Prefs.setDexAutoStart(this, on)));
        content.addView(card);
    }

    private void refreshInCar() {
        content.addView(header("In the car", false));
        LinearLayout card = card();
        if (Prefs.last(this) == null) {
            // nothing has run on the car screen yet: say where to go (spec item 4)
            TextView first = Ui.text(this,
                    "Not connected to Android Auto yet: connect the phone to the car and choose AnyAuto for it.",
                    14, false, Ui.text2(this));
            first.setPadding(0, dp(8), 0, dp(4));
            card.addView(first);
        }
        card.addView(switchRow("Full screen in the car", Prefs.fullScreen(this),
                (sw, on) -> {
                    Prefs.setFullScreen(this, on);
                    Mirror.settingsChanged();
                }));
        if (Stretch.available()) {
            card.addView(switchRow("Stretch portrait apps", Prefs.stretchPortrait(this),
                    (sw, on) -> {
                        Prefs.setStretchPortrait(this, on);
                        Mirror.settingsChanged();
                        Stretch.syncLater(this);
                    }));
        }
        card.addView(switchRow("Keep the phone's screen on", Prefs.keepPhoneOn(this),
                (sw, on) -> {
                    Prefs.setKeepPhoneOn(this, on);
                    Mirror.settingsChanged();
                }));
        card.addView(switchRow("Stop DeX when Android Auto ends", Prefs.dexStopOnDisconnect(this),
                (sw, on) -> Prefs.setDexStopOnDisconnect(this, on)));
        card.addView(switchRow("Pointer buttons (knob)", Prefs.pointerButtons(this), (sw, on) -> {
            Prefs.setPointerButtons(this, on);
            Mirror.settingsChanged();
            if (on) tellPointer();
        }));
        card.addView(valueRow("Keyboard", Prefs.keyboardOnCar(this)
                ? "On the car screen" : "On the phone (its screen then stays on)", v -> {
            String[] choices = {"On the car screen", "On the phone (its screen then stays on)"};
            new AlertDialog.Builder(this)
                    .setTitle("Where the keyboard opens")
                    .setSingleChoiceItems(choices, Prefs.keyboardOnCar(this) ? 0 : 1, (d, which) -> {
                        Prefs.setKeyboardOnCar(this, which == 0);
                        Mirror.settingsChanged();
                        refresh();
                        d.dismiss();
                    })
                    .setNegativeButton("Close", null)
                    .show();
        }));

        card.addView(optionRow("Touchpad + keyboard on the phone", null,
                v -> startActivity(new Intent(this, ControlModeActivity.class))));
        card.addView(valueRow("Touchpad sensitivity", Prefs.touchpadSensitivity(this) + "×", v -> {
            String[] choices = {"0.5×", "0.75×", "1.0×", "1.25×", "1.5×", "1.75×", "2.0×"};
            float[] values = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f};
            int current = 0;
            for (int i = 0; i < values.length; i++) {
                if (Math.abs(values[i] - Prefs.touchpadSensitivity(this)) < 0.01f) current = i;
            }
            new AlertDialog.Builder(this)
                    .setTitle("Touchpad sensitivity")
                    .setSingleChoiceItems(choices, current, (d, which) -> {
                        Prefs.setTouchpadSensitivity(this, values[which]);
                        refresh();
                        d.dismiss();
                    })
                    .setNegativeButton("Close", null)
                    .show();
        }));
        card.addView(valueRow("Navigation bar side", Prefs.navRight(this) ? "Right" : "Left", v -> {
            String[] choices = {"Left", "Right"};
            new AlertDialog.Builder(this)
                    .setTitle("Navigation bar on the car screen")
                    .setSingleChoiceItems(choices, Prefs.navRight(this) ? 1 : 0, (d, which) -> {
                        Prefs.setNavRight(this, which == 1);
                        Mirror.settingsChanged();
                        refresh();
                        d.dismiss();
                    })
                    .setNegativeButton("Close", null)
                    .show();
        }));
        content.addView(card);
    }

    private void refreshUpdates() {
        content.addView(header("Updates", false));
        LinearLayout card = card();
        card.addView(switchRow("Check for updates automatically", Prefs.autoUpdate(this),
                (sw, on) -> Prefs.setAutoUpdate(this, on)));
        card.addView(valueRow("Copy diagnostic report", null, v -> copyReport()));
        card.addView(valueRow("Check for updates now", null, v -> {
            Toast.makeText(this, "Checking for updates…", Toast.LENGTH_SHORT).show();
            Updater.check(this, true, r -> {
                String m = r.error != null ? "Couldn't check for updates: " + r.error
                        : r.version != null ? "AnyAuto " + r.version + " is ready to install"
                        : "AnyAuto is up to date";
                Toast.makeText(this, m, Toast.LENGTH_LONG).show();
            });
        }));
        content.addView(card);

        Button help = Ui.textButton(this, "Help");
        help.setGravity(Gravity.START);
        help.setOnClickListener(v -> startActivity(new Intent(this, HelpActivity.class)));
        content.addView(help, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }


    // ------------------------------------------------------------------ building blocks

    private TextView header(String label, boolean first) {
        TextView h = Ui.text(this, label, 14, true, Ui.accent(this));
        h.setPadding(0, first ? dp(8) : dp(24), 0, 0);
        return h;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(4), dp(16), dp(4));
        c.setBackground(Ui.round(Ui.card(this), dp(12)));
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
            b.setTextColor(Ui.onAccentContainer(this));
            b.setBackground(Ui.round(Ui.accentContainer(this), dp(8)));
        } else {
            b.setTextColor(Ui.text(this));
            b.setBackground(Ui.round(Ui.card(this), dp(8)));
        }
    }

    /** A row: label, an optional right-aligned value, an optional tap action. Min 56 dp. */
    private LinearLayout optionRow(String label, String value, View.OnClickListener tap) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        row.setPadding(dp(8), dp(8), dp(8), dp(8));
        TextView l = Ui.text(this, label, 14, false, Ui.text(this));
        row.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (value != null) {
            TextView v = Ui.text(this, value, 12, false, Ui.text2(this));
            row.addView(v);
        }
        if (tap != null) row.setOnClickListener(tap);
        return row;
    }

    /** A row: label on the left, a Switch on the right. */
    private LinearLayout switchRow(String label, boolean on, Switch.OnCheckedChangeListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        row.setPadding(dp(8), dp(8), dp(8), dp(8));
        TextView lbl = Ui.text(this, label, 14, false, Ui.text(this));
        row.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = new Switch(this);
        sw.setChecked(on);
        sw.setOnCheckedChangeListener(l);
        row.addView(sw);
        return row;
    }

    // valueRow = optionRow with no value
    private LinearLayout valueRow(String label, String value, View.OnClickListener tap) {
        return optionRow(label, value, tap);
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

    private void chooseResolution() {
        int w = Prefs.dexW(this), h = Prefs.dexH(this);
        // fixed presets, no manual entry needed: w < 0 = Auto (car screen), w == 0 = Custom
        int[][] presets = {
                {-1, -1}, {1280, 720}, {1280, 800}, {1600, 900},
                {1920, 1080}, {1920, 1200}, {2560, 1440}, {0, 0}};
        String[] items = new String[presets.length];
        for (int i = 0; i < presets.length; i++) {
            items[i] = presets[i][0] < 0 ? "Auto (car screen)"
                    : presets[i][0] == 0 ? "Custom" : presets[i][0] + " × " + presets[i][1];
        }
        int current = Prefs.dexResolutionAuto(this) ? 0 : presets.length - 1;
        if (!Prefs.dexResolutionAuto(this) && !Prefs.dexCustom(this)) {
            for (int i = 0; i < presets.length; i++) {
                if (presets[i][0] == w && presets[i][1] == h) { current = i; break; }
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("Resolution")
                .setSingleChoiceItems(items, current, (d, which) -> {
                    if (presets[which][0] < 0) {
                        // Auto: at DeX start the display is sized to the car screen
                        boolean wasAuto = Prefs.dexResolutionAuto(this);
                        Prefs.setDexResolutionAuto(this, true);
                        Prefs.setDexCustom(this, false);
                        if (!wasAuto && DexSession.get().state() == DexSession.ACTIVE) {
                            Toast.makeText(this, "DeX will restart", Toast.LENGTH_SHORT).show();
                            DexSession.get().restart(this);
                        }
                        refresh();
                    } else if (presets[which][0] == 0) {
                        // Custom: keep the current values, show the two rows below
                        Prefs.setDexResolutionAuto(this, false);
                        Prefs.setDexCustom(this, true);
                        refresh();
                    } else {
                        Prefs.setDexResolutionAuto(this, false);
                        Prefs.setDexCustom(this, false);
                        applyDexSize(presets[which][0], presets[which][1]);
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void chooseCustomDim(boolean width) {
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(String.valueOf(width ? Prefs.dexW(this) : Prefs.dexH(this)));
        et.setSelection(et.length());
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(width ? "Custom width" : "Custom height")
                .setView(et)
                .setPositiveButton("Save", null)
                .setNegativeButton("Cancel", null)
                .create();
        d.setOnShowListener(dlg -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String s = et.getText().toString().trim();
            int n;
            try {
                n = Integer.parseInt(s);
            } catch (NumberFormatException e) {
                et.setError("A number, in pixels");
                return;
            }
            int min = width ? 480 : 320, max = width ? 3840 : 2160;
            if (n < min || n > max) {
                et.setError(min + "–" + max);
                return;
            }
            if (n % 2 != 0) {
                et.setError("Must be even");
                return;
            }
            int w = width ? n : Prefs.dexW(this), h = width ? Prefs.dexH(this) : n;
            if (w <= h) {
                et.setError("Width must be greater than height");
                return;
            }
            applyDexSize(w, h);
            d.dismiss();
        }));
        d.show();
    }

    private void applyDexSize(int w, int h) {
        Prefs.setDexSize(this, w, h);
        if (DexSession.get().state() == DexSession.ACTIVE) {
            Toast.makeText(this, "DeX will restart", Toast.LENGTH_SHORT).show();
            DexSession.get().restart(this);
        }
        refresh();
    }

    private void chooseDpi() {
        int dpi = Prefs.dexDpi(this);
        int[] values = {160, 213, 240, 320};
        String[] items = {"160", "213", "240", "320"};
        int current = 0;
        for (int i = 0; i < values.length; i++) if (values[i] == dpi) current = i;
        new AlertDialog.Builder(this)
                .setTitle("DPI")
                .setSingleChoiceItems(items, current, (d, which) -> {
                    Prefs.setDexDpi(this, values[which]);
                    if (DexSession.get().state() == DexSession.ACTIVE) {
                        Toast.makeText(this, "DeX will restart", Toast.LENGTH_SHORT).show();
                        DexSession.get().restart(this);
                    }
                    d.dismiss();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void tellPointer() {
        new AlertDialog.Builder(this)
                .setTitle("Pointer buttons")
                .setMessage("For cars with a knob where Android Auto shows no pan button (✥). "
                        + "Android Auto's buttons on the car screen get Pointer: press it, then use the arrows "
                        + "to move the ring and Tap to click there. Done brings the usual buttons back.")
                .setPositiveButton("OK", null)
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
        content.addView(header("Finish setup", false));
        LinearLayout card = card();
        setupRow(card, "Shizuku",
                running ? "Running" : shell == Shell.State.NO_SHIZUKU ? "Not installed" : "Not running",
                running ? null : v -> openShizuku());
        setupRow(card, "AnyAuto in Shizuku", allowed ? "Allowed" : "Not allowed",
                allowed ? null : v -> openShizuku());
        if (dexSupported)
            setupRow(card, "DeX mode", dexOn ? "On" : "Off", dexOn ? null : v -> selectMode("dex"));
        setupRow(card, "Connected to Android Auto", carEver ? "Yes" : "Not yet", null);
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

    /** One tap: the version, session and the settings, on the clipboard (spec item 5). */
    private void copyReport() {
        String version;
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            version = pi.versionName + " (code " + pi.versionCode + ")";
        } catch (Exception e) {
            version = "unknown";
        }
        DexSession session = DexSession.get();
        StringBuilder sb = new StringBuilder("AnyAuto report\n");
        sb.append("App: ").append(version).append('\n');
        sb.append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        sb.append("Shizuku: ").append(Shell.state()).append('\n');
        sb.append("DeX session: ").append(DexSession.label(session.state(), session.errorReason()));
        String detail = session.lastErrorDetail();
        if (detail != null && !detail.isEmpty()) sb.append('\n').append("Last error: ").append(detail);
        sb.append("\nMode: ").append(Prefs.displayModeIsDex(this) ? "DeX" : "apps").append('\n');
        sb.append("Resolution: ").append(Prefs.dexResolutionAuto(this)
                        ? "auto (" + Prefs.dexW(this) + " x " + Prefs.dexH(this) + ")"
                        : Prefs.dexW(this) + " x " + Prefs.dexH(this))
                .append(", DPI ").append(Prefs.dexDpi(this)).append('\n');
        sb.append("Start DeX with Android Auto: ").append(Prefs.dexAutoStart(this) ? "on" : "off").append('\n');
        sb.append("Stop DeX on disconnect: ").append(Prefs.dexStopOnDisconnect(this) ? "on" : "off").append('\n');
        android.content.ClipboardManager cm =
                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(android.content.ClipData.newPlainText("AnyAuto report", sb));
        Toast.makeText(this, "Report copied", Toast.LENGTH_SHORT).show();
    }

    /**
     * What AnyAuto does with the shell rights (spec item 6): the user should be able to answer
     * "what is this app doing in Shizuku?" without reading the README.
     */
    private void refreshTrust() {
        content.addView(header("What AnyAuto does via Shizuku", false));
        LinearLayout card = card();
        String[] lines = {
                "One service with the shell user's rights",
                "One virtual display, the size of the car screen",
                "DeX video over the local loopback (127.0.0.1)",
                "No data leaves the phone",
        };
        for (String l : lines) {
            TextView t = Ui.text(this, "• " + l, 13, false, Ui.text2(this));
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
                Toast.makeText(this, "Shizuku service unavailable", Toast.LENGTH_SHORT).show();
                return;
            }
            String component = s.dexTopApp();
            if (component == null || component.isEmpty() || component.contains("launcher")) {
                Toast.makeText(this, "No app open in DeX", Toast.LENGTH_SHORT).show();
                return;
            }
            String result = s.launchDexApp(component);
            Toast.makeText(this, "ok".equals(result) ? "Opened " + component.split("/")[0] : result,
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
