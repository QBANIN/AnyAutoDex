# AnyAutoDex — Samsung DeX desktop on Android Auto

Goal: a **full Samsung DeX desktop inside Android Auto** — not a mirror of the phone
screen. Interactive (touch/pointer), apps launch inside DeX, media works. The DeX
mode is **optional and selectable in the app settings**, next to the current
(apps-on-AA) mode, which stays the default.

This document records: (1) what AnyAuto 0.13 already does, (2) how ScrcpyDex
activates DeX without a computer, (3) what we port vs. reject, and (4) the
implementation plan.

## 1. Current architecture (AnyAuto 0.13, package `pl.qbanin.anyautodex`)

Flat Java source tree built with plain SDK tools (`./build.sh`: aapt2 → javac → d8 →
apksigner; no Gradle). Key components:

| File | Role |
|---|---|
| `DisplayService.java` (+ `IDisplayService.aidl`) | Service (bound via Shizuku) that owns the **car-sized VirtualDisplay** and hosts the chosen phone app on it |
| `Mirror.java` | Mirrors that display onto the Android Auto screen (androidx.car `ACCESS_SURFACE`), nav bar (Back/Apps/Keyboard/Close/Hide) |
| `Compositor.java` | EGL compositing: SurfaceTexture frames → GL → car surface |
| `Touch.java` | Maps car-screen touch/pointer input onto the virtual display |
| `car/` (`AnyAutoService`, `AnySession`, ...) | Android Auto `CarAppService` implementation |
| `Shell.java`, `PhonePower.java`, `Prefs.java`, `Apps.java` | Shizuku shell helpers, keep-screen-on, settings, app list |

Data flow: chosen app → AnyAuto's VirtualDisplay → EGL compositor → AA screen;
AA touch → `Touch` → VirtualDisplay input.

**Why this matters for DeX:** the entire "render a display onto the car screen +
send car input back" pipeline already exists and is device-agnostic. If the DeX
desktop ends up rendered on a display AnyAuto can attach to, the pipeline is reused
1:1.

## 2. How ScrcpyDex activates DeX (no computer)

Source: `Aureliano021/ScrcpyDex` — `.NET` client (Avalonia) + on-device Java server
(scrcpy-server fork). The on-device server is the interesting part; it runs as the
`shell` uid via ADB. Shizuku gives us the same uid, so the mechanism ports over.

`server/src/com/scrcpydex/server/`:

- **`DexActivator.java`** — DeX is triggered by **faking a Miracast/WiFi Display
  (WFD) connection**:
  1. `DisplayManagerService.disconnectWifiDisplay()` via reflection (cleanup).
  2. Build `com.samsung...SemWifiDisplayConfig` (Samsung private class) via
     reflection, with dynamically allocated RTP ports + dummy MAC.
  3. Dynamic proxy for `IWifiDisplayConnectionCallback`.
  4. `connectWifiDisplayWithConfig(config, callback)` — IPC into system_server's
     DisplayManagerService. This makes Android's `RemoteDisplay` open an RTSP
     socket on `127.0.0.1:7236`.
  5. Connect to that socket and run the WFD **source** handshake (INFO → SETUP →
     PLAY). The SETUP body advertises
     `wfd_uibc_capability: input_category_list=HIDC; hidc_cap_list=Keyboard/USB,
     Mouse/USB, MultiTouch/USB, Gesture/USB, RemoteControl/USB; port=none` — the
     HIDC line is how input reaches the DeX display.
  6. PLAY OK ⇒ Samsung DeX is active, rendering its desktop on the associated
     virtual display.
- **`DisplayWatch.java`** — event-driven (`DisplayManagerGlobal` +
  `DisplayManager$DisplayListener` via reflection) capture of the DeX display ID,
  matched by display name (`ScrcpyDeX` in that project).
- **`wrappers/DisplayManager.java`** — reflection wrappers around the private
  DisplayManager APIs.

The `.NET` client only drives scrcpy/ADB (pairing, settings, `--new-display`,
`--display-id`, `--mouse=uhid`). **None of the client is needed**: on the phone,
inside Shizuku, we do everything the on-device server did.

Tested on Galaxy S23 / One UI 7+ (the version where "Samsung DeX for PC" was
discontinued); non-DeX devices are out of scope (fallback = current AA mode).

## 3. Alternative approaches (and why the WFD-fake wins)

| Approach | Verdict |
|---|---|
| **WFD/Miracast fake (ScrcpyDex), ported to Shizuku** | ✅ Chosen. DeX is designed to render onto an *external* display; faking the external display is the native trigger. Input is handled by the system natively (DeX display receives events). No ADB, no computer, no root. Works from the phone's own Shizuku context (shell uid). |
| `scrcpy --new-display` + DeX on phone screen | ❌ DeX on the phone screen means the phone is unusable while driving; also needs scrcpy/PC to stream. `--new-display` alone does not trigger DeX — the WFD connection does. |
| Launch DeX activity directly on AnyAuto's VirtualDisplay (`ActivityOptions.setLaunchDisplayId`) | ⚠️ Not viable on its own: the DeX UI is not a plain activity you can re-target; the Samsung DeX session is tied to the WFD/RemoteDisplay flow (verified by ScrcpyDex needing the full handshake). May still be used *after* the WFD fake to steer where DeX renders — see risk R1. |
| `MediaProjection` capture of the phone display with DeX on it | ❌ Read-only stream; input would have to be injected via `input` shell commands (laggy, no multi-touch quality, keyboard pain). Also hijacks the phone display. |
| NativeDex (Shizuku + Virtual Display unlock) | ⚠️ Exists (unlocks DeX on built-in screen / external monitor via Shizuku+VD); useful as a second data point that Shizuku+VD is the right privilege level. Investigate during implementation for its display-targeting trick. |

## 4. Implementation plan

Work is tracked in Multica (project "AnyAutoDex — Samsung DeX w Android Auto"):

| Issue | Task | Owner | Stage |
|---|---|---|---|
| PRIV-2 | **DeX Activator** — port `DexActivator` + `DisplayWatch` + DisplayManager wrappers into the Shizuku service context; AIDL: `startDeX(w,h,dpi)`, `stopDeX()`, session state, display ID; error taxonomy (non-Samsung, no DeX, One UI < 7, handshake timeout, port busy) | Android Developer | 1 |
| PRIV-4 | **UI spec** — settings section "Display mode" with (current mode / DeX mode) toggle, DeX options (resolution, DPI), session status states, unsupported-device state; M3 tokens; car + phone layouts; deliverable: `docs/ui-dex-mode.md` | Android Designer | 1 |
| PRIV-3 | **DeX on the AA screen** — attach the DeX display to Mirror/Compositor (verify display-targeting hypothesis on S23, see R1); touch/pointer mapping incl. DPI/scaling; AA nav bar compatibility | Android Developer | 2 (needs PRIV-2) |
| PRIV-5 | **Settings UI** — implement PRIV-4 spec: mode selector (DeX optional, default = current mode), options, status badge; persist in `Prefs`; start/stop session on mode change and on AA start | Android Developer | 2 (needs PRIV-2, PRIV-4) |

Milestone order: PRIV-2 + PRIV-4 (parallel) → PRIV-3 → PRIV-5.

### Hardware & environment assumptions
- Target phone: Samsung Galaxy with DeX, One UI 7+ (S23 as reference).
- Shizuku running (as in current AnyAuto requirements).
- Build: `./build.sh` (package `pl.qbanin.anyautodex`); install on the car via
  UnknownAuto as today.

### Verification spike (first PR of PRIV-2/PRIV-3)
On the S23: after the WFD handshake, `adb shell dumpsys display` — record **which
display the DeX desktop actually renders on** (RemoteDisplay VD vs. AnyAuto's VD).
This decides the capture path for PRIV-3 (own VD = reuse pipeline; system VD =
MediaProjection-with-displayId / SurfaceControl capture). Document the outcome in
the PR description.

## 5. Risks

| # | Risk | Mitigation |
|---|---|---|
| R1 | DeX may render on the RemoteDisplay's own virtual display, not on AnyAuto's VD — the compositor path then needs a capture API for a display we don't own | Spike above; fallback: `MediaProjection` with displayId (Android 14+) or Shizuku `SurfaceControl` capture; worst case, create the VD *as* the WFD display if SemWifiDisplayConfig allows a display hint |
| R2 | Samsung private APIs (`SemWifiDisplayConfig`, `connectWifiDisplayWithConfig`) differ across One UI versions | Port ScrcpyDex's reflection wrappers with version guards; fail with a clear "unsupported One UI" state; test on S23 first |
| R3 | WFD handshake race (RTSP port 7236 busy, stale session) | ScrcpyDex already solves it (waitForPortFree, cleanup on start/stop) — keep the same lifecycle |
| R4 | Frame-rate/latency of DeX-on-AA below the current app-mirror experience | Profile Compositor path; DeX is a desktop UI (low motion) — 30 FPS target is generous; revisit if it fails |
| R5 | Input: DeX expects a full HID device (keyboard/mouse); AA provides touch + optional knob | Map AA touch → DeX display coordinates via `Touch`; knob/pointer path already exists for the app mode; keyboard via AA keyboard button (existing) |
