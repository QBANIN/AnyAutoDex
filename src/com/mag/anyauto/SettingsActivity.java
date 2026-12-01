package com.mag.anyauto;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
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
        refreshMode();
        refreshSession();
        if (Prefs.displayModeIsDex(this)) refreshOptions();
        refreshInCar();
        refreshUpdates();
        // a state change shouldn't lose the scroll position (the rebuild during STARTING)
        scroll.post(() -> scroll.scrollTo(0, sy));
    }

    private void refreshMode() {
        content.addView(header("Display mode", true));
        boolean dexMode = Prefs.displayModeIsDex(this);
        boolean supported = DexSession.dexSupported();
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
        styleSegment(dex, dexMode, busy || !supported);

        TextView note = null;
        if (!supported) {
            note = Ui.text(this, "Requires a Samsung phone with Samsung DeX", 14, false, Ui.text2(this));
            note.setPadding(0, dp(8), 0, 0);
            content.addView(note);
        }
    }

    private void refreshSession() {
        content.addView(header("DeX session", false));
        int state = DexSession.get().state();
        int reason = DexSession.get().errorReason();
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

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        card.setBackground(Ui.round(bg, dp(12)));
        card.setLayoutParams(margins(dp(16), dp(8)));
        card.addView(row);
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
        if (dex && !DexSession.dexSupported()) return;
        if (DexSession.get().busy()) return;
        if (dex == Prefs.displayModeIsDex(this)) return;
        Prefs.setDisplayMode(this, mode);
        if (dex) DexSession.get().start(this);   // choosing DeX starts the session (spec §3)
        else DexSession.get().stop();            // going back stops it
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
        String[] items = {"Auto (car screen)", "1280 × 800", "1600 × 900", "Custom"};
        int current = Prefs.dexResolutionAuto(this) ? 0
                : w == 1280 && h == 800 ? 1 : w == 1600 && h == 900 ? 2 : 3;
        new AlertDialog.Builder(this)
                .setTitle("Resolution")
                .setSingleChoiceItems(items, current, (d, which) -> {
                    if (which == 0) {
                        // Auto: at DeX start the display is sized to the car screen
                        Prefs.setDexResolutionAuto(this, true);
                        Prefs.setDexCustom(this, false);
                        refresh();
                    } else if (which == 1) {
                        Prefs.setDexResolutionAuto(this, false);
                        Prefs.setDexCustom(this, false);
                        applyDexSize(1280, 800);
                    } else if (which == 2) {
                        Prefs.setDexResolutionAuto(this, false);
                        Prefs.setDexCustom(this, false);
                        applyDexSize(1600, 900);
                    } else {
                        // Custom: keep the current values, show the two rows below
                        Prefs.setDexResolutionAuto(this, false);
                        Prefs.setDexCustom(this, true);
                        refresh();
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
}
