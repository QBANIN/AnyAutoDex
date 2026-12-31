package pl.qbanin.anyautodex;

import android.content.Context;
import android.os.Build;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * HTTP bridge to Hermes at home (PRIV-298): STT, tool action and TTS.
 * Hermes owns STT/TTS and the LLM; the phone only sends audio / text and
 * executes the returned action through the Shizuku {@link IDisplayService}.
 * Endpoints: POST /stt (WAV bytes, returns {"text": "..."}),
 * POST /dex/act ({"text": "..."}, returns {"action": "launch|close|close_all|type|move_left|move_right|resize_small|resize_big|back", "arg": "...", "reply": "..."}),
 * POST /tts ({"text": "...", "lang": "pl"}, returns WAV bytes).
 */
public final class DexVoiceBridge {
    private DexVoiceBridge() {}

    public static String stt(Context c, byte[] wav) throws IOException {
        HttpURLConnection h = open(c, Prefs.dexVoiceSttPath(c));
        h.setRequestMethod("POST");
        h.setRequestProperty("Content-Type", "audio/wav");
        h.setDoOutput(true);
        try (OutputStream o = h.getOutputStream()) { o.write(wav); }
        return DexVoice.jsonString(read(h), "text");
    }

    public static String[] act(Context c, String text) throws IOException {
        HttpURLConnection h = open(c, Prefs.dexVoiceActPath(c));
        h.setRequestMethod("POST");
        h.setRequestProperty("Content-Type", "application/json");
        h.setDoOutput(true);
        try (OutputStream o = h.getOutputStream()) {
            o.write(("{\"text\":\"" + DexVoice.jsonEscape(text) + "\"}").getBytes(StandardCharsets.UTF_8));
        }
        String body = read(h);
        return new String[]{DexVoice.jsonString(body, "action"), DexVoice.jsonString(body, "arg"),
                DexVoice.jsonString(body, "reply")};
    }

    public static byte[] tts(Context c, String text) throws IOException {
        HttpURLConnection h = open(c, Prefs.dexVoiceTtsPath(c));
        h.setRequestMethod("POST");
        h.setRequestProperty("Content-Type", "application/json");
        h.setDoOutput(true);
        try (OutputStream o = h.getOutputStream()) {
            o.write(("{\"text\":\"" + DexVoice.jsonEscape(text) + "\",\"lang\":\"pl\"}")
                    .getBytes(StandardCharsets.UTF_8));
        }
        if (h.getResponseCode() != 200) throw new IOException("tts " + h.getResponseCode());
        try (InputStream in = h.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            in.transferTo(out);
            return out.toByteArray();
        } finally { h.disconnect(); }
    }

    /** GET health path with Bearer (UI "Test połączenia"). Returns "ok" or reason. */
    public static String health(Context c) {
        HttpURLConnection h = null;
        try {
            h = open(c, Prefs.dexVoiceHealthPath(c));
            h.setRequestMethod("GET");
            return h.getResponseCode() == 200 ? "ok" : "HTTP " + h.getResponseCode();
        } catch (Exception e) {
            return e.getMessage();
        } finally {
            if (h != null) h.disconnect();
        }
    }

    private static HttpURLConnection open(Context c, String path) throws IOException {
        String base = Prefs.dexVoiceUrl(c);
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        HttpURLConnection h = (HttpURLConnection) new URL(base + path).openConnection();
        String token = Prefs.dexVoiceToken(c);
        if (token != null && !token.isEmpty()) h.setRequestProperty("Authorization", "Bearer " + token);
        h.setConnectTimeout(3000);
        h.setReadTimeout(5000);
        return h;
    }

    private static String read(HttpURLConnection h) throws IOException {
        if (h.getResponseCode() != 200) throw new IOException("http " + h.getResponseCode());
        try (InputStream in = h.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            in.transferTo(out);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally { h.disconnect(); }
    }
}
