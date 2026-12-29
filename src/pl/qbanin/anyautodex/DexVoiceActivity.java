package pl.qbanin.anyautodex;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.widget.*;

/** Settings for PRIV-298 voice: Hermes base URL, Bearer token (password
 *  field, empty default — no token in code/docs), editable /stt /dex/act
 *  /tts paths, destructive-confirm checkbox, Save + Test /health.
 *  Start/Stop reads Prefs, so saved values take effect immediately. */
public final class DexVoiceActivity extends Activity {
    private TextView status;
    private EditText url, token, sttPath, actPath, ttsPath, healthPath;
    private Button toggle;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(32, 32, 32, 32);
        TextView title = new TextView(this); title.setText("DexVoice — Hej Jarvis");
        root.addView(title);
        status = new TextView(this); status.setText("status: " + DexVoiceService.status);
        root.addView(status);
        url = field("Hermes URL (base)", Prefs.dexVoiceUrl(this), false); root.addView(url);
        token = field("Token Bearer (hasło)", Prefs.dexVoiceToken(this), true); root.addView(token);
        sttPath = field("Ścieżka STT", Prefs.dexVoiceSttPath(this), false); root.addView(sttPath);
        actPath = field("Ścieżka akcji", Prefs.dexVoiceActPath(this), false); root.addView(actPath);
        ttsPath = field("Ścieżka TTS", Prefs.dexVoiceTtsPath(this), false); root.addView(ttsPath);
        healthPath = field("Ścieżka zdrowia", Prefs.dexVoiceHealthPath(this), false); root.addView(healthPath);
        CheckBox confirm = new CheckBox(this); confirm.setText("Potwierdzaj destrukcyjne polecenia");
        confirm.setChecked(Prefs.dexVoiceConfirmDestructive(this));
        confirm.setOnCheckedChangeListener((v, on) -> Prefs.setDexVoiceConfirmDestructive(this, on));
        root.addView(confirm);
        Button save = new Button(this); save.setText("Zapisz");
        save.setOnClickListener(v -> { save(); status.setText("status: zapisano"); });
        root.addView(save);
        Button test = new Button(this); test.setText("Test połączenia (/health)");
        test.setOnClickListener(v -> {
            save();
            new Thread(() -> {
                String r = DexVoiceBridge.health(this);
                runOnUiThread(() -> status.setText("status: test: " + r));
            }).start();
        });
        root.addView(test);
        toggle = new Button(this); toggle.setText("Start słuchania");
        toggle.setOnClickListener(v -> {
            if (!"off".equals(DexVoiceService.status)) {
                stopService(new Intent(this, DexVoiceService.class));
                DexVoiceService.status = "off";
                toggle.setText("Start słuchania");
                status.setText("status: off");
                return;
            }
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 1);
                status.setText("status: zezwól na mikrofon");
                return;
            }
            save();
            startForegroundService(new Intent(this, DexVoiceService.class));
            toggle.setText("Stop"); status.setText("status: start…");
        });
        root.addView(toggle);
        setContentView(root);
    }

    private void save() {
        Prefs.setDexVoiceUrl(this, url.getText().toString().trim());
        Prefs.setDexVoiceToken(this, token.getText().toString().trim());
        Prefs.setDexVoicePaths(this, sttPath.getText().toString().trim(),
                actPath.getText().toString().trim(), ttsPath.getText().toString().trim(),
                healthPath.getText().toString().trim());
    }

    private EditText field(String hint, String value, boolean password) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value == null ? "" : value);
        if (password) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        return e;
    }

    @Override
    protected void onResume() {
        super.onResume();
        status.setText("status: " + DexVoiceService.status);
    }
}
