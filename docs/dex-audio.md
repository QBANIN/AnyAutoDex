# DeX audio path (PRIV-24)

Question: while a DeX session is active on the car screen, does sound from apps running
on the DeX desktop reach the car's speakers?

## Short answer

**In the default configuration the DeX desktop's audio travels in the WFD audio channel**
(Samsung routes DeX audio to the connected sink by default, and in AnyAutoDex the "sink"
is our own process). AnyAutoDex **now consumes and plays that channel**: `Dex.java`
receives the audio RTP on the loopback port, decodes it per the codec the source chose
from what we advertised (raw LPCM straight through, or AAC via `MediaCodec`), and plays
the resulting PCM through an `AudioTrack` (`STREAM_MUSIC`). In the Android Auto context
that media stream is routed to the car over Bluetooth A2DP, so DeX desktop audio should
now reach the car's speakers — final confirmation requires the on-device verification at
the bottom.

The local/phone path (phone audio stack → Bluetooth A2DP → car) also reaches the car,
but it is only the active path when the user sets DeX's "Set default audio output" to
the device's own speakers.

The determination below is based on code analysis plus Samsung's documented DeX
audio-output behavior plus a One UI 7 field report. It has **not** been verified
end-to-end on the target device (no Samsung test device is available in this workflow).
The on-device verification steps are at the bottom.

## What the code does today

`Dex.java` (the WFD activator) owns the audio side of the fake WFD connection:

1. It allocates a free UDP port (`rtpAudioPort = allocatePort()`) and binds a
   `DatagramSocket` to it on `127.0.0.1` (`startAudio(rtpAudioPort)`).
2. During the RTSP handshake it advertises the audio capability to the system's WFD
   source: `wfd_audio_codecs: LPCM 00000003 00, AAC 0000000f 00`, and in the SETUP
   response it gives the source the port pair `client_port=<videoPort>-<audioPort>`
   telling it where to send the video **and** audio RTP.
3. The audio thread (`audioLoop`) receives the audio RTP packets, strips the RTP header
   (base header plus the CSRC list it claims, plus the padding count when the P bit is
   set — the same logic family `DexStream` uses for video), and hands each payload to
   the `AudioOut` player:
   - **Codec detection from the first payload.** An ADTS sync word (`0xFF` followed by
     a byte whose high nibble is `0xF`) means the source chose AAC in ADTS frames →
     `MediaCodec("audio/adts")` decodes to PCM. Anything else is treated as raw LPCM →
     played directly.
   - **LPCM path.** The payload is written straight to an `AudioTrack` assumed to be
     **16-bit stereo at 48 kHz** (`AudioOut.LPCM_RATE_HZ`) — the WFD codec string does
     not state the sample rate, so this is an assumption (see "The fix (implemented)").
   - **AAC path.** `MediaCodec` decodes the ADTS frames to PCM; the `AudioTrack` is
     created at the sample rate / channel count the codec reports for its output
     format, the first time it produces output.
   - The decision and parameters are logged once each (`dex audio: lpcm 16-bit stereo
     48000hz (assumed rate)` / `dex audio: aac (adts) over rtp` followed by
     `dex audio: aac pcm out <rate>hz, <n>ch`) — the on-device verification below reads
     exactly those lines.

The video side is consumed the same way and was always fully wired: the phone's WFD
source H.264-encodes the DeX display and streams it over RTP to the app's video port,
and `DexStream` decodes it (MediaCodec) into the compositor's surface, which `Mirror`
shows on the car screen. Audio now has its equivalent consumer.

## The two candidate paths

- **Path 1 — local stack.** The app's audio goes through the phone's normal audio stack
  (AudioFlinger / AudioManager). In the Android Auto context, media audio is routed to
  the car over Bluetooth A2DP, so it reaches the car's speakers. Under this path the
  WFD audio channel is just a redundant copy.

- **Path 2 — WFD channel.** Samsung routes the DeX display's audio into the WFD audio RTP
  stream (the same channel that carries the video). Under this path the sound exists
  *only* in the RTP stream; if the app discarded it, the result would be silence on the
  car. **This is the default path**, and AnyAutoDex now consumes it (see "What the code
  does today"), so the sound reaches the `AudioTrack` and from there the car.

## Evidence for the determination

1. **Code.** The WFD audio RTP stream is bound and advertised during the handshake
   (`wfd_audio_codecs`, `client_port` pair), so whatever audio the phone's WFD source
   puts into that stream arrives on our loopback socket. Before the fix implemented
   here, the stream was received and thrown away — nothing decoded, nothing played.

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
   the "sink speaker" that Samsung's default routes DeX audio to is *us*: DeX audio →
   WFD audio RTP → our socket → (pre-fix: discarded = silence; post-fix: decoded and
   played).

Putting 2–4 together: in the default configuration the active path is **Path 2 (WFD
channel)**. It used to be drained (silent on the car); it is now consumed and played.

## Why Path 1 can still be what a user hears

If the user sets DeX's "Set default audio output" to the **device's speaker**, the audio
flows locally (Path 1). In the Android Auto context that local media audio is then routed
to the car over Bluetooth A2DP, so the user *would* hear DeX audio on the car's speakers
even without the WFD channel being consumed. That setting is per-device, which is exactly
why the behavior had never been pinned down before this determination.

## Media card (Android Auto)

Media control on the AA media card relies on MediaSessions. Apps on the DeX display are
still phone processes, so their MediaSessions are phone-level and should surface on the
AA media card. This assumption is also unverified end-to-end (see below).

## The fix (implemented)

Consume the WFD audio RTP instead of discarding it. What the code does now:

- Receive the audio RTP on `rtpAudioPort` (the socket bound by `startAudio`).
- Strip the RTP header (byte 0 gives the CSRC count → header length; the P bit's padding
  count comes from the last byte of the packet when set).
- Detect the codec from the first payload (ADTS sync word → AAC, otherwise raw LPCM),
  then:
  - **LPCM** = raw PCM, fed straight to an `AudioTrack`.
  - **AAC** = ADTS frames decoded by `MediaCodec("audio/adts")` into PCM, then
    `AudioTrack`.
- Output via `AudioTrack` in `STREAM_MUSIC` from the shell process (plain Java, no new
  dependencies, matching the existing code style).

**The LPCM sample rate is assumed, not known.** The WFD codec string
(`LPCM 00000003 00`) does not state the rate, so the code assumes **48 kHz** stereo
16-bit (`AudioOut.LPCM_RATE_HZ`). If the on-device audio plays at the wrong pitch or
speed, adjust that constant to the rate the phone's mixer actually uses (44100 Hz is
the other likely candidate). The AAC path does not have this problem: the sample rate
and channel count come from the codec's own output format.

## On-device verification (to run on the Samsung test device)

1. Start a DeX session (Shizuku + the app) and play audio in an app on the DeX display
   (e.g. YouTube), with the car/AA connected (or a headless setup).
2. Check logcat (tag `AnyAuto.shell`) for the decision lines:
   - `dex audio: lpcm 16-bit stereo 48000hz (assumed rate)` ⇒ the source chose LPCM.
     Listen for correct pitch/speed; if it is off, adjust `LPCM_RATE_HZ` (44100 is the
     other likely candidate) and rebuild.
   - `dex audio: aac (adts) over rtp` followed by `dex audio: aac pcm out <rate>hz,
     <n>ch` ⇒ the source chose AAC; the parameters come from the codec's own report and
     should already be correct.
3. Check whether the sound is audible on the car speakers.
4. If logcat shows a decision line but the car is silent, re-check the phone's DeX
   "Set default audio output" (sink vs device) and capture the actual RTP audio payload
   to see what the source is putting into the stream.
