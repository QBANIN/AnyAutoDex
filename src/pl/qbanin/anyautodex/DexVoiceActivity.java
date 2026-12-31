package pl.qbanin.anyautodex;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.method.HideReturnsTransformationMethod;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** Hermes settings for PRIV-298 (spec docs/priv-298-hermes-settings-spec.md):
 *  status card, connection card (URL + password token), endpoint paths,
 *  destructive-confirm switch, sticky Save footer. Semantics preserved vs
 *  0b1119e: same Prefs keys/defaults, path normalisation on save, health()
 *  on a background thread, Start/Stop via DexVoiceService, status refresh
 *  in onResume(). Plain Views + Ui only; all strings via R.string.dex_voice_*. */
public final class DexVoiceActivity extends Activity {
    private LinearLayout statusCard, statusIconBox;
    private ImageView statusIcon;
    private TextView statusTitle, statusSub;
    private ProgressBar statusProgress;
    private Button toggle, testBtn, saveBtn;
    private View dirtyDot;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Runnable savedFlash;
    private String lastSub = "";

    private static final class Field {
        EditText edit;
        TextView support;
        LinearLayout box;
        GradientDrawable stroke;
        String defaultValue;
        boolean isPath;
        boolean error;
    }

    private Field urlF, tokenF, sttF, actF, ttsF, healthF;
    private String savedUrl = "", savedToken = "", savedStt = "", savedAct = "",
            savedTts = "", savedHealth = "";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.fade(this);
        snapshotSaved();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        root.addView(topBar());
        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        scroll.setFillViewport(true);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16));
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        int innerWidth = Math.min(getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 32),
                Ui.dp(this, 720));
        inner.setLayoutParams(new LinearLayout.LayoutParams(innerWidth, LinearLayout.LayoutParams.WRAP_CONTENT));
        content.addView(inner);
        scroll.addView(content);
        root.addView(scroll);
        root.addView(footer());
        setContentView(root);

        inner.addView(statusCard(), cardParams());
        inner.addView(connectionCard(), cardParams());
        inner.addView(pathsCard(), cardParams());
        inner.addView(safetyCard(), cardParams());
        refreshStatus();
    }

    private LinearLayout.LayoutParams cardParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 24);
        return p;
    }

    private LinearLayout topBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        ImageButton back = new ImageButton(this);
        back.setImageDrawable(Ui.icon(this, R.drawable.ic_back, Ui.onSurface(this)));
        back.setBackground(new RippleDrawable(
                android.content.res.ColorStateList.valueOf(android.graphics.Color.argb(26, 255, 255, 255)),
                null, Ui.round(android.graphics.Color.TRANSPARENT, Ui.dp(this, 24))));
        back.setMinimumWidth(Ui.dp(this, 48));
        back.setMinimumHeight(Ui.dp(this, 48));
        back.setContentDescription(getString(R.string.common_back));
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        TextView title = Ui.title(this, getString(R.string.dex_voice_title));
        title.setPadding(Ui.dp(this, 8), 0, 0, 0);
        bar.addView(title);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 1));
        View divider = new View(this);
        divider.setBackgroundColor(Ui.outlineVariant(this));
        divider.setLayoutParams(p);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        wrap.addView(bar);
        wrap.addView(divider);
        return wrap;
    }

    private LinearLayout statusCard() {
        statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.HORIZONTAL);
        statusCard.setGravity(Gravity.CENTER_VERTICAL);
        statusCard.setMinimumHeight(Ui.dp(this, 64));
        statusCard.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16));
        statusCard.setBackground(Ui.round(Ui.primaryContainer(this), Ui.dp(this, 16)));
        statusIconBox = SettingsRows.iconContainer(this, R.drawable.ic_check,
                Ui.surface(this), Ui.primary(this));
        statusIcon = (ImageView) statusIconBox.getChildAt(0);
        statusCard.addView(statusIconBox);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tp.leftMargin = Ui.dp(this, 16);
        texts.setLayoutParams(tp);
        statusTitle = Ui.text(this, "", 14, true, Ui.onPrimaryContainer(this));
        statusSub = Ui.text(this, "", 13, false, Ui.onPrimaryContainer(this));
        texts.addView(statusTitle);
        texts.addView(statusSub);
        statusCard.addView(texts);
        statusProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        statusProgress.setIndeterminate(true);
        statusProgress.setVisibility(View.GONE);
        statusProgress.setLayoutParams(new LinearLayout.LayoutParams(
                Ui.dp(this, 24), Ui.dp(this, 24)));
        statusCard.addView(statusProgress);
        toggle = Ui.filled(this, getString(R.string.dex_voice_start_listening));
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        op.leftMargin = Ui.dp(this, 16);
        toggle.setLayoutParams(op);
        toggle.setOnClickListener(v -> onToggle());
        statusCard.addView(toggle);
        return statusCard;
    }

    private LinearLayout card(int titleRes) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16));
        c.setBackground(Ui.round(Ui.surface(this), Ui.dp(this, 16)));
        TextView h = Ui.label(this, getString(titleRes));
        h.setPadding(0, 0, 0, Ui.dp(this, 16));
        c.addView(h);
        return c;
    }

    private LinearLayout connectionCard() {
        LinearLayout c = card(R.string.dex_voice_connection);
        urlF = field(c, R.string.dex_voice_url_label, Prefs.dexVoiceUrl(this),
                R.string.dex_voice_url_hint, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                EditorInfo.IME_ACTION_NEXT, false, null);
        tokenF = field(c, R.string.dex_voice_token_label, Prefs.dexVoiceToken(this),
                R.string.dex_voice_token_hint, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD,
                EditorInfo.IME_ACTION_NEXT, true, null);
        testBtn = Ui.outlined(this, getString(R.string.dex_voice_test));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, 16);
        testBtn.setLayoutParams(p);
        testBtn.setOnClickListener(v -> onTest());
        c.addView(testBtn);
        return c;
    }

    private LinearLayout pathsCard() {
        LinearLayout c = card(R.string.dex_voice_paths);
        TextView caption = Ui.caption(this, getString(R.string.dex_voice_paths_caption));
        caption.setPadding(0, 0, 0, Ui.dp(this, 16));
        c.addView(caption);
        boolean wide = getResources().getDisplayMetrics().widthPixels
                >= Ui.dp(this, 600);
        if (wide) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout col1 = new LinearLayout(this);
            col1.setOrientation(LinearLayout.VERTICAL);
            col1.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout col2 = new LinearLayout(this);
            col2.setOrientation(LinearLayout.VERTICAL);
            col2.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            col2.setPadding(Ui.dp(this, 16), 0, 0, 0);
            c.addView(row);
            row.addView(col1);
            row.addView(col2);
            sttF = field(col1, R.string.dex_voice_stt_label, Prefs.dexVoiceSttPath(this),
                    R.string.dex_voice_stt_default, pathType(), EditorInfo.IME_ACTION_NEXT, false, "/stt");
            actF = field(col1, R.string.dex_voice_act_label, Prefs.dexVoiceActPath(this),
                    R.string.dex_voice_act_default, pathType(), EditorInfo.IME_ACTION_NEXT, false, "/dex/act");
            ttsF = field(col2, R.string.dex_voice_tts_label, Prefs.dexVoiceTtsPath(this),
                    R.string.dex_voice_tts_default, pathType(), EditorInfo.IME_ACTION_NEXT, false, "/tts");
            healthF = field(col2, R.string.dex_voice_health_label, Prefs.dexVoiceHealthPath(this),
                    R.string.dex_voice_health_default, pathType(), EditorInfo.IME_ACTION_DONE, false, "/health");
        } else {
            sttF = field(c, R.string.dex_voice_stt_label, Prefs.dexVoiceSttPath(this),
                    R.string.dex_voice_stt_default, pathType(), EditorInfo.IME_ACTION_NEXT, false, "/stt");
            actF = field(c, R.string.dex_voice_act_label, Prefs.dexVoiceActPath(this),
                    R.string.dex_voice_act_default, pathType(), EditorInfo.IME_ACTION_NEXT, false, "/dex/act");
            ttsF = field(c, R.string.dex_voice_tts_label, Prefs.dexVoiceTtsPath(this),
                    R.string.dex_voice_tts_default, pathType(), EditorInfo.IME_ACTION_NEXT, false, "/tts");
            healthF = field(c, R.string.dex_voice_health_label, Prefs.dexVoiceHealthPath(this),
                    R.string.dex_voice_health_default, pathType(), EditorInfo.IME_ACTION_DONE, false, "/health");
        }
        return c;
    }

    private static int pathType() {
        return InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
    }

    private LinearLayout safetyCard() {
        LinearLayout c = card(R.string.dex_voice_safety);
        Switch sw = new Switch(this);
        sw.setChecked(Prefs.dexVoiceConfirmDestructive(this));
        sw.setContentDescription(getString(R.string.dex_voice_confirm_title));
        sw.setText(null);
        sw.setMinimumWidth(Ui.dp(this, 48));
        sw.setMinimumHeight(Ui.dp(this, 48));
        sw.setOnCheckedChangeListener((v, on) -> Prefs.setDexVoiceConfirmDestructive(this, on));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(this, 64));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        texts.addView(Ui.label(this, getString(R.string.dex_voice_confirm_title)));
        texts.addView(Ui.text(this, getString(R.string.dex_voice_confirm_subtitle), 13, false, Ui.onSurfaceVariant(this)));
        row.addView(texts);
        row.addView(sw);
        c.addView(row);
        return c;
    }

    private LinearLayout footer() {
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.HORIZONTAL);
        f.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        f.setGravity(Gravity.CENTER_VERTICAL);
        f.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        dirtyDot = new View(this);
        dirtyDot.setBackground(Ui.round(Ui.primary(this), Ui.dp(this, 4)));
        dirtyDot.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 8), Ui.dp(this, 8)));
        dirtyDot.setVisibility(View.GONE);
        f.addView(dirtyDot);
        saveBtn = Ui.filled(this, getString(R.string.common_save));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p.leftMargin = Ui.dp(this, 12);
        saveBtn.setLayoutParams(p);
        saveBtn.setOnClickListener(v -> onSave());
        f.addView(saveBtn);
        return f;
    }

    /** Labelled field group (spec §4): label above, outlined container,
     *  supporting text below. One factory for every field. */
    private Field field(LinearLayout parent, int labelRes, String value, int supportRes,
                        int inputType, int imeAction, boolean password, String defaultValue) {
        Field f = new Field();
        f.defaultValue = defaultValue;
        f.isPath = defaultValue != null;
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        if (parent.getChildCount() > 0) {
            group.setPadding(0, Ui.dp(this, 16), 0, 0);
        }
        TextView label = Ui.label(this, getString(labelRes));
        label.setPadding(0, 0, 0, Ui.dp(this, 8));
        group.addView(label);
        f.box = new LinearLayout(this);
        f.box.setOrientation(LinearLayout.HORIZONTAL);
        f.box.setGravity(Gravity.CENTER_VERTICAL);
        f.box.setMinimumHeight(Ui.dp(this, 56));
        f.box.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 8), 0);
        f.stroke = Ui.round(Ui.surfaceContainer(this), Ui.dp(this, 12));
        f.stroke.setStroke(Ui.dp(this, 1), Ui.outlineVariant(this));
        f.box.setBackground(f.stroke);
        f.edit = new EditText(this);
        f.edit.setText(value == null ? "" : value);
        f.edit.setHint(getString(labelRes));
        f.edit.setSingleLine(true);
        f.edit.setEllipsize(android.text.TextUtils.TruncateAt.END);
        f.edit.setTextSize(16);
        f.edit.setTextColor(Ui.onSurface(this));
        f.edit.setInputType(inputType);
        f.edit.setImeOptions(imeAction);
        f.edit.setBackground(null);
        f.edit.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        f.box.addView(f.edit);
        if (password) {
            ImageButton eye = new ImageButton(this);
            eye.setImageDrawable(Ui.icon(this, R.drawable.ic_visibility, Ui.onSurfaceVariant(this)));
            eye.setMinimumWidth(Ui.dp(this, 48));
            eye.setMinimumHeight(Ui.dp(this, 48));
            eye.setContentDescription(getString(R.string.dex_voice_show_token));
            boolean[] shown = {false};
            eye.setOnClickListener(v -> {
                shown[0] = !shown[0];
                f.edit.setTransformationMethod(shown[0]
                        ? HideReturnsTransformationMethod.getInstance()
                        : PasswordTransformationMethod.getInstance());
                f.edit.setSelection(f.edit.getText().length());
                eye.setImageDrawable(Ui.icon(this, shown[0] ? R.drawable.ic_visibility_off : R.drawable.ic_visibility,
                        Ui.onSurfaceVariant(this)));
                eye.setContentDescription(getString(shown[0]
                        ? R.string.dex_voice_hide_token : R.string.dex_voice_show_token));
            });
            f.box.addView(eye);
        }
        group.addView(f.box);
        f.support = Ui.caption(this, getString(supportRes));
        f.support.setPadding(0, Ui.dp(this, 8), 0, 0);
        group.addView(f.support);
        updateSupport(f);
        f.edit.setOnFocusChangeListener((v, hasFocus) -> {
            if (!f.error) {
                f.stroke.setStroke(Ui.dp(this, hasFocus ? 2 : 1),
                        hasFocus ? Ui.primary(this) : Ui.outlineVariant(this));
                f.box.setBackground(f.stroke);
            }
        });
        f.edit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                if (!f.error) updateSupport(f);
                updateDirty();
            }
        });
        parent.addView(group);
        return f;
    }

    private void updateSupport(Field f) {
        if (f.error) return;
        boolean empty = f.edit.getText().toString().trim().isEmpty();
        if (f.isPath) {
            String v = f.edit.getText().toString().trim();
            f.support.setText(getString(R.string.dex_voice_path_default, f.defaultValue));
            f.support.setVisibility((empty || !v.equals(f.defaultValue)) ? View.VISIBLE : View.GONE);
            f.support.setTextColor(Ui.onSurfaceVariant(this));
        } else if (empty) {
            f.support.setVisibility(View.VISIBLE);
            f.support.setTextColor(Ui.onSurfaceVariant(this));
        } else {
            f.support.setVisibility(View.GONE);
        }
    }

    private void setFieldError(Field f, String msg) {
        f.error = true;
        f.stroke.setStroke(Ui.dp(this, 2), Ui.error(this));
        f.box.setBackground(f.stroke);
        f.support.setVisibility(View.VISIBLE);
        f.support.setText(msg);
        f.support.setTextColor(Ui.error(this));
        f.edit.announceForAccessibility(msg);
    }

    private void clearFieldError(Field f) {
        f.error = false;
        f.stroke.setStroke(Ui.dp(this, 1), Ui.outlineVariant(this));
        f.box.setBackground(f.stroke);
        updateSupport(f);
    }

    private void snapshotSaved() {
        savedUrl = Prefs.dexVoiceUrl(this);
        savedToken = Prefs.dexVoiceToken(this);
        savedStt = Prefs.dexVoiceSttPath(this);
        savedAct = Prefs.dexVoiceActPath(this);
        savedTts = Prefs.dexVoiceTtsPath(this);
        savedHealth = Prefs.dexVoiceHealthPath(this);
    }

    private boolean isDirty() {
        return !urlF.edit.getText().toString().equals(savedUrl)
                || !tokenF.edit.getText().toString().equals(savedToken)
                || !sttF.edit.getText().toString().equals(savedStt)
                || !actF.edit.getText().toString().equals(savedAct)
                || !ttsF.edit.getText().toString().equals(savedTts)
                || !healthF.edit.getText().toString().equals(savedHealth);
    }

    private void updateDirty() {
        if (dirtyDot != null) dirtyDot.setVisibility(isDirty() ? View.VISIBLE : View.GONE);
    }

    private boolean validateUrl() {
        if (DexVoice.validUrl(urlF.edit.getText().toString())) {
            clearFieldError(urlF);
            return true;
        }
        setFieldError(urlF, getString(R.string.dex_voice_url_error));
        setStatus(getString(R.string.dex_voice_status_idle),
                getString(R.string.dex_voice_url_error), R.drawable.ic_close, false);
        urlF.edit.requestFocus();
        return false;
    }

    private static void trim(Field f) {
        String v = f.edit.getText().toString().trim();
        if (!v.equals(f.edit.getText().toString())) f.edit.setText(v);
    }
    private void save() {
        // Trim the fields themselves so isDirty() (raw text vs saved) clears.
        trim(urlF); trim(tokenF); trim(sttF); trim(actF); trim(ttsF); trim(healthF);
        Prefs.setDexVoiceUrl(this, urlF.edit.getText().toString());
        Prefs.setDexVoiceToken(this, tokenF.edit.getText().toString().trim());
        Prefs.setDexVoicePaths(this, sttF.edit.getText().toString().trim(),
                actF.edit.getText().toString().trim(), ttsF.edit.getText().toString().trim(),
                healthF.edit.getText().toString().trim());
        snapshotSaved();
        updateDirty();
    }

    private void onSave() {
        if (!validateUrl()) return;
        save();
        saveBtn.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_check, 0, 0, 0);
        setStatus(getString(R.string.dex_voice_status_idle),
                getString(R.string.dex_voice_saved), R.drawable.ic_check, false);
        if (savedFlash != null) main.removeCallbacks(savedFlash);
        savedFlash = () -> {
            saveBtn.setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, 0);
            lastSub = "";
            refreshStatus();
        };
        main.postDelayed(savedFlash, 3000);
    }

    private void onTest() {
        if (!validateUrl()) return;
        save();
        setBusy(true);
        String rawPath = healthF.edit.getText().toString().trim();
        final String testedPath = rawPath.startsWith("/") ? rawPath : "/" + rawPath;
        setStatus(getString(R.string.dex_voice_testing),
                getString(R.string.dex_voice_status_idle), R.drawable.ic_mic, false);
        new Thread(() -> {
            String r = DexVoiceBridge.health(this);
            runOnUiThread(() -> {
                setBusy(false);
                if ("ok".equals(r)) {
                    setStatus(getString(R.string.dex_voice_status_idle),
                            getString(R.string.dex_voice_connected, hostOf(), testedPath),
                            R.drawable.ic_check, false);
                } else {
                    setStatus(getString(R.string.dex_voice_status_error),
                            getString(R.string.dex_voice_not_connected, r),
                            R.drawable.ic_close, true);
                }
            });
        }).start();
    }

    private String hostOf() {
        String h = DexVoice.hostOf(Prefs.dexVoiceUrl(this));
        return h == null ? "" : h;
    }

    private void setBusy(boolean busy) {
        if (busy) {
            for (Field f : new Field[]{urlF, tokenF, sttF, actF, ttsF, healthF}) f.edit.clearFocus();
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), 0);
        }
        testBtn.setEnabled(!busy);
        toggle.setEnabled(!busy);
        saveBtn.setEnabled(!busy);
        float alpha = busy ? 0.38f : 1f;
        testBtn.setAlpha(alpha);
        toggle.setAlpha(alpha);
        saveBtn.setAlpha(alpha);
        statusProgress.setVisibility(busy ? View.VISIBLE : View.GONE);
        testBtn.setText(getString(busy ? R.string.dex_voice_testing : R.string.dex_voice_test));
    }

    private void onToggle() {
        if (!"off".equals(DexVoiceService.status)) {
            stopService(new Intent(this, DexVoiceService.class));
            DexVoiceService.status = "off";
            toggle.setText(getString(R.string.dex_voice_start_listening));
            setStatus(getString(R.string.dex_voice_status_idle),
                    getString(R.string.dex_voice_hermes, hostOf()), R.drawable.ic_check, false);
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 1);
            setStatus(getString(R.string.dex_voice_status_idle),
                    getString(R.string.dex_voice_allow_mic), R.drawable.ic_mic, false);
            return;
        }
        if (!validateUrl()) return;
        save();
        startForegroundService(new Intent(this, DexVoiceService.class));
        toggle.setText(getString(R.string.dex_voice_stop));
        setStatus(getString(R.string.dex_voice_starting),
                getString(R.string.dex_voice_hermes, hostOf()), R.drawable.ic_mic, false);
    }

    private void setStatus(String title, String sub, int iconRes, boolean error) {
        statusTitle.setText(title);
        statusSub.setText(sub);
        lastSub = sub;
        statusIcon.setImageDrawable(Ui.icon(this, iconRes, error ? Ui.error(this) : Ui.primary(this)));
        statusCard.setBackground(Ui.round(error ? Ui.errorContainer(this) : Ui.primaryContainer(this),
                Ui.dp(this, 16)));
        statusTitle.setTextColor(error ? Ui.onErrorContainer(this) : Ui.onPrimaryContainer(this));
        statusSub.setTextColor(error ? Ui.onErrorContainer(this) : Ui.onPrimaryContainer(this));
        statusCard.setContentDescription(getString(R.string.dex_voice_status_desc, title, sub));
    }

    private void refreshStatus() {
        String s = DexVoiceService.status;
        if (!"off".equals(s)) {
            toggle.setText(getString(R.string.dex_voice_stop));
            if (s.startsWith(DexVoiceService.STATUS_ERROR)) {
                setStatus(getString(R.string.dex_voice_status_error), s, R.drawable.ic_close, true);
            } else {
                setStatus(getString(R.string.dex_voice_status_listening), s, R.drawable.ic_mic, false);
            }
        } else {
            toggle.setText(getString(R.string.dex_voice_start_listening));
            setStatus(getString(R.string.dex_voice_status_idle),
                    lastSub.isEmpty() ? getString(R.string.dex_voice_hermes, hostOf()) : lastSub,
                    R.drawable.ic_check, false);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }
}
