# AnyAutoDex

[![Download APK](https://img.shields.io/github/v/release/QBANIN/AnyAutoDex?label=download%20APK&logo=android&color=success)](https://github.com/QBANIN/AnyAutoDex/releases/latest)

<p align="center"><img src="docs/icon.svg" alt="AnyAutoDex icon" width="128"></p>

**AnyAutoDex** puts a **full Samsung DeX desktop on the Android Auto screen** — and, like its
parent project, ordinary phone apps on the car screen too. You don't change the apps: AnyAutoDex
runs them on a car-sized virtual display (or streams the DeX desktop to the car screen), and
draws the result where you can see it. Touch works as you'd expect; cars with a rotary knob or a
touchpad get a pointer.

AnyAutoDex is a fork of [AnyAuto](https://github.com/GitMag/AnyAuto) (GitMag, GPL-3.0). Same
foundation: [Shizuku](https://shizuku.rikka.app/), so no root and no computer in the car. No
account, no analytics; the only thing it does online is check GitHub for a new release when you
open it, and you can turn that off.

**[Download the APK](https://github.com/QBANIN/AnyAutoDex/releases)** from the latest release.

## What AnyAutoDex adds on top of AnyAuto

- **Samsung DeX desktop** as an optional display mode, alongside the classic app mode.
- **Starting DeX without a computer:** the Shizuku service runs ScrcpyDex's WFD/Miracast loopback in-process (see [How it works](#how-it-works)).
- **Input on DeX:** touch, knob pointer and the navigation bar on the car screen ([#7](https://github.com/QBANIN/AnyAutoDex/pull/7)).
- **CI-built, keystore-signed APKs** from [GitHub Releases](https://github.com/QBANIN/AnyAutoDex/releases); build & verify on every push/PR.
- **Own identity:** `pl.qbanin.anyautodex` (upstream AnyAuto is `com.mag.anyauto`).

Everything else — the virtual display, the navigation bar, the knob pointer, the options — comes
from AnyAuto and is kept in sync with upstream.

## Features

### In the car (shipped, inherited from AnyAuto)

- Any phone app with a launcher icon on a car-sized virtual display: a browser, a video app,
  Settings, or anything else.
- Touch screens: taps, drags, flings, pinch.
- Cars without a touch screen: a pointer ring for the rotary knob (such as BMW's iDrive) or
  touchpad, plus a **Pointer buttons** fallback for cars where Android Auto hides the pan button.
- A keyboard on the car screen (or on the phone, if you prefer).
- Edge-to-edge full screen, including beside the media card in Android Auto's split screen.
- Portrait-only apps stretched to fill the car screen on Android 15+ (per-app on 15).
- AnyAutoDex's navigation bar: Back, Apps, Keyboard, Close, Hide.

### Samsung DeX (this fork — current state)

- **DeX activator (shipped):** the Shizuku service starts a DeX session on the phone itself —
  no computer, no scrcpy. The phone's own Wi-Fi Display stack is looped back to itself, the WFD
  handshake is completed in-process, and `system_server` creates the DeX display, optionally
  resized to the requested dimensions.
- **DeX mode on non-Samsung phones (shipped):** without Samsung's DeX APIs (AOSP builds,
  emulators), the DeX mode runs a "DeX-like" desktop instead — the default launcher's home
  on AnyAutoDex's own virtual display, at the chosen resolution and DPI. Apps start and stay
  on that display, and touch in the phone's preview reaches it. Samsung devices keep the
  native DeX display; this fallback needs nothing but a virtual display and a launcher.
- **DeX on the car screen (in progress, [#7](https://github.com/QBANIN/AnyAutoDex/pull/7)):**
  decode the DeX WFD stream, draw it on the car screen, and forward touch/knob input to it.
- **DeX mode in the settings (in progress, [#6](https://github.com/QBANIN/AnyAutoDex/pull/6)):**
  an optional **Samsung DeX** display mode beside the default **Apps** mode, with options
  (resolution, DPI, auto-start) and a session state indicator. Spec:
  [docs/ui-dex-mode.md](docs/ui-dex-mode.md).

## Options

Settings live in the ⋮ menu on the phone (a dedicated Settings screen is coming with the DeX
mode). Current options:

| Option | What it does |
|---|---|
| Nav bar side | AnyAutoDex's bar on the left or right of the car screen |
| Full screen in the car | edge-to-edge; Android Auto's round button floats over the app and hides by itself |
| Stretch portrait apps | portrait-only apps fill the car screen (Android 15+; on 15 it's set per app, from the app's next start) |
| Keyboard | opens on the car screen or on the phone |
| Keep the phone's screen on | for phones where the car display needs the phone awake |
| Pointer buttons (knob) | for cars where Android Auto never shows the pan button (✥) |
| Check for updates automatically | check GitHub for a new release when AnyAutoDex is opened |

Planned with the DeX mode ([#6](https://github.com/QBANIN/AnyAutoDex/pull/6), spec in
[docs/ui-dex-mode.md](docs/ui-dex-mode.md)): a **Display mode** selector (Apps / Samsung DeX),
DeX **resolution** (default 1280×800), **DPI** (default 240), and **auto-start DeX** when
Android Auto starts.

## What you need

- An Android phone with Android 10 or newer. For the DeX mode: a Samsung phone with
  **Samsung DeX**.
- **[Shizuku](https://shizuku.rikka.app/)**, installed and running. On Android 11 and newer it
  starts on the phone itself; Android 10 needs a computer after every reboot. On a rooted phone
  with Android 13 or older, start Shizuku with Wireless debugging, not with root. Shizuku forks
  work too, also ones with their own package name such as
  [Shevery](https://github.com/HmnDev-Tech/shevery).
- **[UnknownAuto](https://github.com/GitMag/UnknownAuto)**. Android Auto only runs car apps
  installed from Google Play, and UnknownAuto installs AnyAutoDex so that it counts as one.

## Install and set up

1. Download **AnyAutoDex-&lt;version&gt;.apk** from the
   [latest release](https://github.com/QBANIN/AnyAutoDex/releases/latest) on the phone.
2. Open UnknownAuto, tap **Load APK or XAPK…**, pick the APK and tap **Install**.
3. Start Shizuku: follow *Set up Shizuku* in
   [UnknownAuto's README](https://github.com/GitMag/UnknownAuto#set-up-shizuku-once). No
   computer is needed, but Shizuku has to be started again after every reboot.
4. Open AnyAutoDex, tap **Allow** on the Shizuku card and choose **Allow all the time**.
5. Tap **Choose apps** and tick the apps you want in the car.
6. If AnyAutoDex isn't in Android Auto's launcher, add it under Android Auto settings →
   *Customize launcher*.

**Switching between builds:** AnyAutoDex is a separate build from GitMag's AnyAuto — different
signature, same package name. You can't update one over the other; uninstall the first one.

AnyAutoDex's home screen shows a card whenever something still needs doing.

**Updates:** when you open AnyAutoDex, it checks GitHub for a new release. The home screen then
shows *AnyAutoDex x.y is ready*: tap **Update**, then **Install** in UnknownAuto. To turn this
off, use ⋮ → **Check for updates automatically**.

## Use

**On the phone:** **Try** next to an app opens it at car size on the phone, so you can check it
before a drive. The ⋮ menu has the settings and **Help**.

**In the car:** open AnyAutoDex and pick an app. AnyAutoDex's navigation bar runs down the side
of the car screen:

- **Back:** the app's Back.
- **Apps:** pick another app.
- **Keyboard:** opens or closes the keyboard for the selected text field. Tapping a text field
  opens it too.
- **Close:** closes the app, like swiping it away in Recents.
- **Hide:** the app gets the whole width. Android Auto's round button at the top brings the bar
  back.

The app fills the car screen edge to edge, also beside the media card in Android Auto's split
screen. Android Auto's round button floats over it and hides by itself after a few seconds; to
keep it out of the app's way, turn off ⋮ → **Full screen in the car**.

On a high-resolution car display the apps can look soft. In Settings → In car, choose
**Display resolution** and a higher virtual resolution (such as 1080p): the apps then run at
that resolution and are scaled down to the car screen, staying sharp. Car native keeps the
car display's own resolution.

Apps made only for portrait (Amap, Bilibili and others) are stretched to fill the car screen on
Android 15 and newer. To have them upright in a column in the middle instead, turn off
⋮ → **Stretch portrait apps**. On Android 15 this is set app by app for the apps you chose, and
counts from the app's next start: if an app that was already open still stands in a column, tap
**Close** on the car screen and open it again.

### Cars without a touch screen

With a rotary knob (such as BMW's iDrive) or a touchpad, select Android Auto's pan button
(✥, bottom right) and press it. A ring appears on the app:

- **Move:** push the knob, or slide on the touchpad. Quick pushes the same way go further.
- **Click:** press the knob. For the next click, press the pan button again.
- **Scroll:** push past the top or bottom edge.
- **AnyAutoDex's bar:** push the ring into the bar and it lands on a button; up and down go from
  button to button.
- **Back:** the car's Back button. Android Auto's buttons at the top also get **Apps**.

After 10 seconds without the knob, the ring goes away. Pressing the pan button then clicks
nothing; press it again to get the ring back.

**No pan button?** Some wireless adapters tell Android Auto that the car has a touch screen, so
✥ never shows. Turn on ⋮ → **Pointer buttons (knob)** in AnyAutoDex. Android Auto's buttons at
the top then get **Pointer** (✥); push the knob up to reach them. Press Pointer, and they
become **Tap**, **Done** and four arrows: turn the knob to an arrow and press to move the ring
(quick presses go further), then press **Tap** to click there. An arrow at the edge scrolls, and
the ring goes into AnyAutoDex's bar like above. **Done** brings the usual buttons back. After
10 seconds without the knob, Android Auto puts the focus back on **Tap**.

## Good to know

- **The phone's screen:** on many phones the car screen runs on its own, and you can use the
  phone as usual. On some (Android 17 on a Pixel, for example) the car screen would sleep with
  the phone, so AnyAutoDex keeps the phone awake with its screen off. That's on purpose, and the
  phone goes back to normal when you leave AnyAutoDex. To use the phone meanwhile, turn on
  ⋮ → **Keep the phone's screen on**.
- **Apps on the car screen skip the phone's lock,** like Android Auto's own apps.
- **Some apps show black:** apps that protect their windows, such as banking apps, Netflix and
  other DRM video, and Chrome incognito tabs. YouTube works.
- **AnyAutoDex is listed as a navigation app** because only those get the whole car screen. It
  never starts navigation, so Google Maps keeps your directions.
- **GrapheneOS and some custom ROMs can't list AnyAutoDex.** Android Auto accepts a car app only
  when the install was started by Google's package installer
  (`com.google.android.packageinstaller`). These ROMs ship the AOSP installer
  (`com.android.packageinstaller`) instead, so the Google Play mark is ignored and
  *Unknown sources* doesn't cover this kind of app — AnyAutoDex never appears, and UnknownAuto
  can't fix it. Without root the only ways in are to put your own build on a Google Play
  internal testing track, or to use a developer head unit (such as AAWireless's developer mode).

**Drive safely.** AnyAutoDex doesn't lock anything while the car is moving. Use video and other
distracting apps only when the car is parked, and follow the traffic laws where you drive.

## How it works

```
Android Auto (car screen)                AnyAutoDex app process              Shizuku process (shell user)
 NavigationTemplate surface ──Surface──▶ MirrorScreen ─▶ Mirror ──AIDL──▶ DisplayService
 taps, drags, flings, pinches, knob ───▶ Touch / pointer → MotionEvents ─▶ inject into the display
                                                                                VirtualDisplay (trusted, public,
                                                                                always unlocked, own focus)
                                                                                └─ any app, started on it
 Compositor (GL): the display's frames → the visible part of the car surface
```

- **Shizuku** gives AnyAutoDex's `DisplayService` the shell user's rights, which it needs to make
  a *trusted* virtual display that other apps can start on, and to inject input into it (like
  scrcpy's `--new-display`).
- **No video encoding:** the display draws straight into Android Auto's surface, through OpenGL,
  into the part of the car screen you can see.
- **Input:** Android Auto gives a navigation app gestures, not raw touches (a tap point, scroll
  distances, flings and pinch steps), and AnyAutoDex turns them back into touches. A knob or
  touchpad only reaches the app in Android Auto's pan mode, so AnyAutoDex draws its own pointer
  there.
- **Keyboard:** the display's keyboard policy is *local*, so the keyboard opens on the car
  screen.
- **The phone's screen:** where the virtual display shares the phone's display group, AnyAutoDex
  keeps the phone awake and powers off only the phone's own panel.

### DeX mode (this fork)

`src/com/mag/anyauto/Dex.java` ports ScrcpyDex's `DexActivator` and `DisplayWatch` into the
Shizuku shell process, where the hidden Samsung APIs are ours. The phone's own Wi-Fi Display
(Miracast) stack is pointed at itself: a hidden Samsung method on the display service,
`connectWifiDisplayWithConfig`, starts the system's RemoteDisplay, which listens on
127.0.0.1:7236. The activator then completes the WFD RTSP handshake (OPTIONS, GET_PARAMETER
advertising the HIDC input capabilities, SETUP, PLAY), so `system_server` believes a wireless
DeX sink is connected and makes a DeX display. A display listener catches the display id as it
appears; if a size was requested, the display is resized to it. No scrcpy, no computer — all
Samsung- and hidden-API access is by reflection, so the code compiles against the plain SDK.
Audio: the WFD source also streams the DeX desktop's audio over RTP to a port the
activator allocates; the app currently drains (discards) that stream. Because Samsung
routes DeX audio to the connected sink by default, the desktop's sound reaches the car
only via the phone's local audio path when DeX's "default audio output" is set to the
device's speakers — see `docs/dex-audio.md`.

## Build

With the plain Android SDK tools (no Gradle; build-tools 35 and the android-35 platform):

```
./build.sh            # build anyautodex.apk
./build.sh install    # build, adb install -r, then open it (ANDROID_SERIAL picks the device)
```

The first build downloads the libraries into `libs/` and creates a signing key in `keys/`. An APK
you build yourself has your own key, so it can't update the release APK: uninstall that first.
The desktop head unit doesn't need UnknownAuto; a plain `adb install` is enough there.

**CI:** [`.github/workflows/build.yml`](.github/workflows/build.yml) builds and verifies the APK
on every push and pull request, signs it with the release keystore from the repo secrets
(`qbanin.keystore`), and publishes a release APK when a `v*` tag is pushed.

`src/pl/qbanin/anyautodex/` holds the phone app and the Shizuku service, `src/pl/qbanin/anyautodex/car/`
the Android Auto side. Logs: `adb logcat -s AnyAuto AnyAuto.shell AnyAuto.car`.

## Support

AnyAutoDex is a fork: if the original project got your apps into the car and you'd like to say
thanks, support [GitMag on Ko‑fi](https://ko-fi.com/forsblomdev). AnyAutoDex stays free too.

## License

Copyright (C) 2026 GitMag (AnyAuto); AnyAutoDex modifications: QBANIN (2026)

AnyAutoDex is free software: you can use, study, share and change it under the terms of the
[GNU General Public License, version 3](LICENSE). If you distribute AnyAutoDex or a modified
version of it, you must make its source code available under the same license.

The libraries built into the APK keep their own licenses: AndroidX and the Car App Library
(Apache-2.0), and the Shizuku API (Apache-2.0).
