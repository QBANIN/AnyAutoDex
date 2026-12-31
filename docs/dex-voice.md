# PRIV-298 — Voice (Hej Jarvis)

Full implementation on the spike (PR #104). Hermes at home owns STT/TTS
and the LLM; the phone only records audio, executes actions and plays
replies. No local STT/TTS.

## Flow

1. `DexVoiceService` (foreground, microphone) — on-device `SpeechRecognizer`
   (pl-PL, partial results) waits for "Hej Jarvis" / "hej dżarwis"
   (`DexVoice.isWake`). New wake word during TTS stops playback (barge-in).
2. Capture 3 s `AudioRecord` 16 kHz mono → WAV (`DexVoice.wavHeader`) →
   `POST {dexVoiceUrl}/stt` → text.
3. `POST /dex/act {"text": ...}` → Hermes returns
   `{"action": "launch|close|close_all|type|move_left|move_right|resize_small|resize_big|back", "arg": "...", "reply": "..."}`.
   Fallback (pure `DexVoice.parseUtterance`) covers "otwórz X",
   "zamknij X", "napisz X", "wszystko zamknij", "w lewo/w prawo",
   "mniejsze/większe", "wróć", "tak/nie".
4. Execute via Shizuku `IDisplayService` v22 (AIDL 32–38, all targeting
   the DeX display id):
   - `dexLaunch` / `dexTap` / `dexSwipe` / `dexResizeWindow` / `dexTasks` —
     shell `am`/`input -d`/`cmd activity task resize` (proven in the spike).
   - `dexTypeText` — ASCII via `input -d <id> text`, Polish via
     Accessibility `ACTION_SET_TEXT` (spike receiver, explicit `-n` +
     `--receiver-foreground`).
   - `dexCloseApp` — `am force-stop` ("*" = every freeform DeX task).
   - State read: `dexForeground` (39, resumed activity), `dexTasks` (32),
     Accessibility tree (spike service) — read before move/resize actions.
   - Default URL is cleartext `http://…:8080` with a Bearer token — LAN-only;
     use https when Hermes leaves the home network.
5. `POST /tts {"text": reply, "lang": "pl"}` → WAV → `MediaPlayer`.
   Destructive actions (close / close_all) ask first ("Potwierdzić?
   Powiedz tak.") and run only on a following "tak" (Prefs toggle, default on).
   Errors are spoken too ("Błąd: …").

## Setup

`DexVoiceActivity` (label DexVoice): Hermes base URL (default
`http://192.168.10.100:8080`), Bearer token as a password field (empty
default — **no token in code or docs**), editable `/stt`, `/dex/act`,
`/tts` paths, health path, confirmation toggle, Save and Test `/health`.
Paths are normalized on save: empty → default, missing leading `/` → added.
Grant `RECORD_AUDIO` + enable the spike Accessibility service before use.

## Acceptance (Manager)

- Command < 3 s from end of utterance (capture is fixed 3 s — measure on
  device; silence timeout can shorten it).
- Hits the DeX display (all AIDL calls use `dexDisplayId()`).
- Voice reply, spoken errors, no regression (`./tools/test.sh`: 455 checks).
- Full duplex wake-word loop needs a live Hermes + car audio — Tester.
