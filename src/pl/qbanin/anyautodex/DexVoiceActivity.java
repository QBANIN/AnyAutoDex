package pl.qbanin.anyautodex;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.*;

/** Minimal DexVoice control: toggle listening, Hermes URL/token, status. */
public final class DexVoiceActivity extends Activity {
    private TextView status;
    private EditText url, token;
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
        url = new EditText(this); url.setHint("Hermes URL"); url.setText(Prefs.dexVoiceUrl(this));
        root.addView(url);
        token = new EditText(this); token.setHint("token (opcjonalnie)"); token.setText(Prefs.dexVoiceToken(this));
        root.addView(token);
        CheckBox confirm = new CheckBox(this); confirm.setText("Potwierdzaj destrukcyjne polecenia");
        confirm.setChecked(Prefs.dexVoiceConfirmDestructive(this));
        confirm.setOnCheckedChangeListener((v, on) -> Prefs.setDexVoiceConfirmDestructive(this, on));
        root.addView(confirm);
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
            Prefs.setDexVoiceUrl(this, url.getText().toString().trim());
            Prefs.setDexVoiceToken(this, token.getText().toString().trim());
            startForegroundService(new Intent(this, DexVoiceService.class));
            toggle.setText("Stop"); status.setText("status: start…");
        });
        root.addView(toggle);
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        status.setText("status: " + DexVoiceService.status);
    }
}
