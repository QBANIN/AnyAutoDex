# DeX audio path (PRIV-24)

Question: while a DeX session is active on the car screen, does sound from apps running
on the DeX desktop reach the car's speakers?

## Short answer

**In the default configuration the DeX desktop's audio travels in the WFD audio channel,
and AnyAutoDex currently discards it (drains it). So, by default, DeX desktop audio does
not reach the car's speakers — it is silent.** The local/phone path (phone audio stack
→ Bluetooth A2DP → car) only becomes the active path if the user sets DeX's
"Set default audio output" to the device's own speakers.

This determination is based on code analysis plus Samsung's documented DeX audio-output
behavior plus a One UI 7 field report. It has **not** been verified end-to-end on the
target device (no Samsung test device is available in this workflow). The on-device
verification steps are at the bottom.

## What the code does today

`Dex.java` (the WFD activator) owns the audio side of the fake WFD connection:

1. It allocates a free UDP port (`rtpAudioPort = allocatePort()`) and binds a
   `DatagramSocket` to it on `127.0.0.1` (`startDrain(rtpAudioPort)`).
2. During the RTSP handshake it advertises the audio capability to the system's WFD
   source: `wfd_audio_codecs: LPCM 00000003 00, AAC 0000000f 00`, and in the SETUP
   response it gives the source the port pair `client_port=<videoPort>-<audioPort>`
   telling it where to send the video **and** audio RTP.
3. The drain thread's only job is to `receive()` audio RTP packets and throw them away.
   Nothing is decoded and nothing is played. (`"drain" = keep the UDP buffer from
   filling; nothing decoded.`)

The video side, by contrast, is fully consumed: the phone's WFD source H.264-encodes the
DeX display and streams it over RTP to the app's video port, and `DexStream` decodes it
(MediaCodec) into the compositor's surface, which `Mirror` shows on the car screen. Audio
has no equivalent consumer — it is received and dropped.

So the audio question reduces to: **which of the two candidate paths actually carries the
DeX desktop's sound, and is the one that is active being consumed?**

## The two candidate paths

- **Path 1 — local stack.** The app's audio goes through the phone's normal audio stack
  (AudioFlinger / AudioManager). In the Android Auto context, media audio is routed to
  the car over Bluetooth A2DP, so it would reach the car's speakers. Under this path the
  WFD audio channel is just a redundant copy and draining it is correct.

- **Path 2 — WFD channel.** Samsung routes the DeX display's audio into the WFD audio RTP
  stream (the same channel that carries the video). Under this path the sound exists
  *only* in the RTP stream; if the app discards it, the result is silence on the car.

## Evidence for the determination

1. **Code.** The WFD audio RTP stream is bound, advertised, and continuously drained, but
   never decoded or played (see "What the code does today"). Whatever audio the phone's
   WFD source puts into that stream is thrown away.

2. **Samsung's documented DeX audio-output behavior.** Samsung documents a DeX setting,
   "Set default audio output", that switches the default speakers *from the device's
   speaker to the speakers of a TV, monitor, or audio device* — "After you change the
   default speakers, sound will play through the new default speakers whenever Samsung
   DeX mode is on." (Samsung support, "How to change the speakers on Samsung DeX mode".)
   The existence of this toggle, and its wording ("change *from* device *to* TV"),
   indicates that when DeX is connected to a sink the default audio output is the
   connected sink (the TV / WFD channel), not the phone. There is also a temporary
   switch (status-bar DeX icon → Audio output → pick device).

3. **One UI 7 field report (July 2025).** A user running DeX with a TV reports that with
   DeX connected, "the video plays on the phone screen, but the audio goes to the TV",
   and they have to change a setting to keep the audio on the phone. This confirms the
   observed default: with DeX attached to a sink, audio goes to the sink (WFD channel).

4. **The loopback makes our app the "TV".** In AnyAutoDex the fake WFD sink is the app
   process itself (the RTSP + RTP endpoints live on `127.0.0.1` inside our process). So
   the "sink speaker" that Samsung's default routes DeX audio to is *us*. DeX audio →
   WFD audio RTP → our `audioDrain` socket → discarded → **silence on the car**.

Putting 2–4 together: in the default configuration the active path is **Path 2 (WFD
channel)**, and we drain it, so DeX desktop audio is silent on the car by default.

## Why Path 1 can still be what a user hears

If the user sets DeX's "Set default audio output" to the **device's speaker**, the audio
flows locally (Path 1). In the Android Auto context that local media audio is then routed
to the car over Bluetooth A2DP, so the user *would* hear DeX audio on the car's speakers.
This is likely why the behavior "probably works" for some users: it depends on that
per-device setting, which is exactly why it has never been pinned down.

## Media card (Android Auto)

Media control on the AA media card relies on MediaSessions. Apps on the DeX display are
still phone processes, so their MediaSessions are phone-level and should surface on the
AA media card. This assumption is also unverified end-to-end (see below).

## Fix required if silence is confirmed on device (Path 2)

Consume the WFD audio RTP instead of discarding it:

- Receive the audio RTP on `rtpAudioPort` (the socket already bound by `startDrain`).
- Strip the 12-byte RTP header with the same logic `DexStream` uses for video
  (handle the CSRC count in byte 0 and the padding count in the last header byte).
- Decode the payload per the codec the source actually chose:
  - **LPCM** = raw PCM, feed straight to an `AudioTrack` (2ch/16-bit is the likely
    format per the advertised `LPCM 00000003`, but the exact sample rate / channels /
    bit depth must be captured on device — the codec string does not state the rate).
  - **AAC** = decode with `MediaCodec` into PCM, then `AudioTrack`.
- Output via `AudioTrack` in the shell process (plain Java, no new dependencies, matching
  the existing code style).

Because the source picks the codec and its parameters, the on-device capture must record
which codec is used and the exact LPCM parameters before the `AudioTrack` can be
configured correctly (a wrong sample rate would play the audio at the wrong pitch/speed).

## Implementation (PRIV-27)

The WFD audio RTP is now consumed instead of drained. A new class `DexAudio`
(`src/pl/qbanin/anyautodex/DexAudio.java`) is started by `Dex.start()` on the allocated
audio port (the port that used to be bound and drained):

- Receives the RTP packets and strips the 12-byte header with the same rules
  `DexStream` uses for video (CSRC count in byte 0, padding count in the last header
  byte).
- Decides the codec from the first payload: an ADTS sync word (`0xFF` + a top nibble of
  `0xF`) means the source sends AAC — the frames are fed to `MediaCodec`
  (`audio/mp4a-latm`), with the sample rate read from the ADTS header (MPEG-4/MPEG-2
  frequency tables, 48000 Hz fallback). Any other first payload is treated as raw
  LPCM and written straight to `AudioTrack`, **assuming 16-bit stereo at 48000 Hz** —
  the advertised LPCM descriptor carries no rate/channels/bit-depth, so the on-device
  capture below should confirm that assumption.
- Output goes through the phone's audio stack (`USAGE_MEDIA` / `CONTENT_TYPE_MUSIC`),
  so during an Android Auto session the sound is routed to the car over Bluetooth
  A2DP — no change to DeX's "Set default audio output" is needed for the WFD channel
  to be audible.
- If initialization fails or five consecutive processing errors occur, `DexAudio`
  falls back to drain-only (drop payloads), so the audio side can never destabilize
  the session or the video path.

## On-device verification (to run on the Samsung test device)

1. Start a DeX session (Shizuku + the app) and play audio in an app on the DeX display
   (e.g. YouTube), with the car/AA connected (or a headless setup).
2. Count the bytes the `audioDrain` socket receives during playback. Non-zero ⇒ audio is
   flowing into the WFD channel (Path 2 is carrying the sound).
3. Check whether sound is audible on the car speakers / phone speakers.
4. Capture logcat around `Dex` / audio, and the actual RTP audio payload (codec + LPCM
   parameters) to configure the decode-and-play fix.

A non-zero byte count on the drain socket **and** silence on the car would confirm Path 2
is the active, currently-discarded path and that the fix above is required.
