package pl.qbanin.anyautodex;

import android.app.*;
import android.content.*;
import android.media.*;
import android.os.*;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * PRIV-298 voice loop: wake word "Hej Jarvis" (pl-PL SpeechRecognizer) ->
 * record -> Hermes STT -> Hermes action -> execute via IDisplayService ->
 * Hermes TTS reply. Destructive actions (close / close_all) ask first
 * ("Potwierdzić? Powiedz tak.") and run only on a following "tak".
 * New wake word during TTS stops playback (barge-in).
 */
public final class DexVoiceService extends Service {
    private static final String TAG = "DexVoice";
    public static volatile String status = "off";
    /** Status prefix for an error state ("błąd …"). */
    public static final String STATUS_ERROR = "błąd";
    private static final int SR = 16000;
    private HandlerThread worker;
    private Handler h;
    private Handler mainHandler = new Handler(Looper.getMainLooper());
    private SpeechRecognizer rec;
    private MediaPlayer player;
    private int[] pending; // {action} awaiting confirmation; pendingArg holds the arg
    private String pendingArg = "";

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(2998, notification());
        if (worker == null) {
            worker = new HandlerThread("dex-voice");
            worker.start();
            h = new Handler(worker.getLooper());
            mainHandler.post(this::listen);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (worker != null) worker.quitSafely();
        if (rec != null) rec.destroy();
        if (player != null) player.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private Notification notification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
                new NotificationChannel("dex-voice", "DexVoice", NotificationManager.IMPORTANCE_LOW));
        return new Notification.Builder(this, "dex-voice")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("DexVoice: Hej Jarvis").setContentText(status).build();
    }

    private void listen() {
        status = "słucha";
        SpeechRecognizer r;
        if (rec != null) { try { rec.destroy(); } catch (Exception ignored) {} }
        r = SpeechRecognizer.createSpeechRecognizer(this);
        rec = r;
        r.setRecognitionListener(new RecognitionListener() {
            public void onReadyForSpeech(Bundle p) {}
            public void onBeginningOfSpeech() {}
            public void onRmsChanged(float r) {}
            public void onBufferReceived(byte[] b) {}
            public void onPartialResults(Bundle p) {
                java.util.List<String> r = p.getStringArrayList(RecognizerIntent.EXTRA_RESULTS);
                if (r == null) return;
                for (String s : r) {
                    if (DexVoice.isWake(s)) { stopTts(); if (rec != null) rec.stopListening(); h.post(DexVoiceService.this::capture); break; }
                }
            }
            public void onResults(Bundle p) { mainHandler.post(DexVoiceService.this::listen); }
            public void onError(int e) { mainHandler.postDelayed(DexVoiceService.this::listen, 500); }
            public void onEndOfSpeech() {}
            public void onEvent(int t, Bundle p) {}
        });
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pl-PL");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500);
        r.startListening(i);
    }

    private void capture() {
        status = "nagrywa";
        try {
            AudioRecord ar = new AudioRecord(MediaRecorder.AudioSource.MIC, SR,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, SR * 3);
            byte[] buf = new byte[SR * 2];
            ByteArrayOutputStream pcm = new ByteArrayOutputStream();
            ar.startRecording();
            long end = System.currentTimeMillis() + 3000;
            while (System.currentTimeMillis() < end) {
                int n = ar.read(buf, 0, buf.length);
                if (n > 0) pcm.write(buf, 0, n);
            }
            ar.stop(); ar.release();
            byte[] wav = new byte[DexVoice.wavHeader(new byte[0], SR).length + pcm.size()];
            System.arraycopy(DexVoice.wavHeader(pcm.toByteArray(), SR), 0, wav, 0, 44);
            System.arraycopy(pcm.toByteArray(), 0, wav, 44, pcm.size());
            h.post(() -> handle(wav));
        } catch (Exception e) {
            speak("Nie udało się nagrać");
            mainHandler.postDelayed(this::listen, 500);
        }
    }

    private void handle(byte[] wav) {
        try {
            String text = DexVoiceBridge.stt(this, wav);
            if (text == null || text.isEmpty()) { speak("Nie słyszałem"); mainHandler.postDelayed(this::listen, 300); return; }
            if (pending != null) {
                int[] p = DexVoice.parseUtterance(text);
                if (p[0] == DexVoice.CONFIRM) { execute(pending[0], pendingArg, null); }
                else speak("Anulowano");
                pending = null; mainHandler.postDelayed(this::listen, 300); return;
            }
            String[] a = DexVoiceBridge.act(this, text);
            String[] r = DexVoice.resolve(a[0], a[1], text);
            int action = Integer.parseInt(r[0]);
            String arg = r[1];
            if (DexVoice.isDestructive(action) && Prefs.dexVoiceConfirmDestructive(this)) {
                pending = new int[]{action}; pendingArg = arg;
                speak("Potwierdzić? Powiedz tak."); mainHandler.postDelayed(this::listen, 300); return;
            }
            execute(action, arg, a[2]);
        } catch (Exception e) {
            Log.w(TAG, e.toString());
            speak("Błąd: " + e.getMessage());
            mainHandler.postDelayed(this::listen, 500);
        }
    }

    private void execute(int action, String arg, String reply) {
        IDisplayService svc = Shell.service();
        String result = "brak DeX";
        if (svc != null) {
            try {
                switch (action) {
                    case DexVoice.LAUNCH: result = svc.launchDexApp(resolveComponent(arg)); break;
                    case DexVoice.CLOSE: result = svc.dexCloseApp(arg); break;
                    case DexVoice.CLOSE_ALL: result = svc.dexCloseApp("*"); break;
                    case DexVoice.TYPE: result = svc.dexTypeText(arg); break;
                    case DexVoice.BACK: svc.key(4); result = "ok"; break;
                    case DexVoice.MOVE_LEFT: case DexVoice.MOVE_RIGHT:
                        result = moveWindow(action == DexVoice.MOVE_LEFT ? -200 : 200); break;
                    case DexVoice.RESIZE_SMALL: result = resizeWindow(0.8f); break;
                    case DexVoice.RESIZE_BIG: result = resizeWindow(1.2f); break;
                    default: result = "nieznane";
                }
            } catch (Exception e) { result = e.toString(); }
        }
        speak(reply != null && !reply.isEmpty() ? reply : result);
        mainHandler.postDelayed(this::listen, 300);
    }

    /** "firefox" -> first launcher activity whose label/package matches; a
     *  "pkg/.Activity" arg passes through unchanged. */
    private String resolveComponent(String arg) {
        if (arg == null || arg.isEmpty() || arg.contains("/")) return arg == null ? "" : arg;
        try {
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            for (android.content.pm.ResolveInfo ri : getPackageManager().queryIntentActivities(i, 0)) {
                if (ri.activityInfo == null) continue;
                String label = ri.loadLabel(getPackageManager()).toString().toLowerCase(java.util.Locale.ROOT);
                if (label.contains(arg.toLowerCase(java.util.Locale.ROOT))
                        || ri.activityInfo.packageName.toLowerCase(java.util.Locale.ROOT).contains(arg.toLowerCase(java.util.Locale.ROOT))) {
                    return ri.activityInfo.packageName + "/" + ri.activityInfo.name;
                }
            }
        } catch (Exception ignored) {}
        return arg;
    }

    private String moveWindow(int dx) throws Exception {
        String fg = Shell.service().dexForeground(); // state read before acting
        if (fg.isEmpty()) fg = Shell.service().dexTasks();
        String b = Shell.service().dexWindowBounds();
        if (b.isEmpty()) return "no window";
        int[] p = DexSpike.parseBounds(b);
        if (p == null) return "bad bounds";
        return Shell.service().dexResizeWindow(p[0] + dx, p[1], p[2] + dx, p[3]);
    }

    private String resizeWindow(float f) throws Exception {
        Shell.service().dexTasks(); // state read before acting
        String b = Shell.service().dexWindowBounds();
        int[] p = DexSpike.parseBounds(b);
        if (p == null) return "no window";
        int cx = (p[0] + p[2]) / 2, cy = (p[1] + p[3]) / 2;
        int w = Math.round((p[2] - p[0]) * f), h = Math.round((p[3] - p[1]) * f);
        return Shell.service().dexResizeWindow(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
    }

    private void speak(String text) {
        status = "odpowiada: " + text;
        try {
            byte[] wav = DexVoiceBridge.tts(this, text);
            stopTts();
            java.io.File f = new java.io.File(getCacheDir(), "tts.wav");
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { o.write(wav); }
            player = new MediaPlayer();
            player.setDataSource(f.getAbsolutePath());
            player.setOnCompletionListener(p -> { p.release(); if (player == p) player = null; });
            player.prepare(); player.start();
        } catch (Exception e) {
            Log.w(TAG, "tts: " + e.toString());
            status = "błąd TTS";
        }
    }

    private void stopTts() {
        if (player != null) {
            try { if (player.isPlaying()) player.stop(); } catch (Exception ignored) {}
            player.release(); player = null;
        }
    }
}
