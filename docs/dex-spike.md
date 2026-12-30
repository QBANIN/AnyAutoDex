# DeX voice spike (PRIV-298) — measured results

Phone: Samsung SM-S938B, Android 15 / One UI, `adb` over TCP
(`192.168.200.3:5555`, MCP `phone` was not installed in this runtime).
All commands below are `adb shell` (uid 2000) — the same privilege Shizuku
gives `DisplayService`. Re-run with `./tools/dex-spike.sh` (needs the DeX
keyguard unlocked on the phone for the drag/input checks).

Display map (measured, not assumed):

| id | name | size | role |
|---|---|---|---|
| 0 | built-in | 1440x3120 | phone |
| **2** | **AnyAutoDeX (WFD)** | **1920x1080, 240 dpi** | **DeX windows live here** |
| 22 | Desktop | 1600x900 | virtual, no windows |
| 33 | CarAppService | 1333x641 | AnyAuto car display |

## Results

| # | Question | Verdict | Evidence |
|---|---|---|---|
| 1a | Resize / move a DeX window without touch? | **PASS** | `cmd activity task resize 8925 400 100 1400 900` → bounds `400, 100 - 1400, 900` exactly, restored to `789, 0 - 1741, 1024`. Same API as `Dex.snapWindow`'s `resizeTask`/`setTaskBounds` reflection — now proven on device. |
| 1b | Caption `input swipe` moves the window? | **FAIL (under keyguard)** | Swipe `(1265, 20..40) → (965, …)`, 400–800 ms, `draganddrop` at y=8: bounds unchanged. The DeX keyguard (`DeX.Lockscreen`, pattern, "unlock in phone") was on top, so the gesture hit it, not the window. Re-test unlocked. |
| 1c | Corner drag resizes? | **FAIL (under keyguard)** | `draganddrop`/`swipe` from `(1735, 1018)` (inset 6 from `1741, 1024`) → `(1535, 918)`: unchanged, same caveat. |
| 2 | `input -d 2` / `injectInputEvent(displayId)` hits DeX, not the phone? | **PASS (dispatch)** | `am start --display 2` created the task on display 2 (`FocusedDisplayId: 2` in `dumpsys input`); `input -d 2 tap/text` exit 0 and dispatched to `DeX.Lockscreen` on display 2. `DisplayService.touch()` already injects with the DeX `uiDisplayId` via `InputManagerGlobal.injectInputEvent`. |
| 3 | `input text` in DeX? | **PARTIAL** | Exit 0, but the keyguard intercepted it — field content unproven. `input text` is ASCII-only (`%`→`%%`, space→`%s`): Polish letters (`zażółć`) fail. UHID (scrcpy) or Accessibility `ACTION_SET_TEXT` is needed for Polish. `DexSpikeAccessibilityService` (manifest + `res/xml/dex_spike_accessibility.xml`) is wired for the `ACTION_SET_TEXT` proof; not yet verified on device (needs the service enabled + a focused field). |

## What this means for the plan

- **Windows: use `resizeTask` (AIDL method), not drags.** Add
  `dexResizeWindow(taskId, bounds)` / `dexMoveWindow` to `IDisplayService`;
  caption/corner drags stay only as a fallback for unlocked devices, pending
  the re-test above.
- **Input: always target the DeX `uiDisplayId` (display 2 on this device;
  ids are not stable across devices/restarts — production must discover it
  via `Dex.uiDisplayId()`), never the default.**
  `input -d <id>` and Binder `injectInputEvent` both route correctly.
- **Text: two paths** — `input text` for ASCII, Accessibility
  `ACTION_SET_TEXT` for Polish (UHID keyboard as a third option).
- **Blocker for the voice loop:** the DeX keyguard (pattern) sits above
  every window; voice control must unlock DeX first (phone unlock / a
  keyguard-dismiss step in the bridge).

## Code (spike only)

- `DexSpike.java` — pure geometry/command builders + `Rect(l, t - r, b)`
  parsing; tests in `PureLogicTest.dexSpike()` (437 checks green).
- `DexSpikeAccessibilityService.java` + manifest/xml — `ACTION_SET_TEXT` proof,
  invoked by `am broadcast --receiver-foreground -n pl.qbanin.anyautodex/.DexSpikeReceiver -a pl.qbanin.anyautodex.DEX_SPIKE_SET_TEXT --es text 'zażółć'`
  via `DexSpikeReceiver` (live instance from `onServiceConnected()`).
  The receiver has no `android:permission` at all — a `normal` one still
  blocks `adb shell` uid 2000 (it cannot hold it), and a signature one
  blocks it too; `exported=true` alone is enough for the spike. It must go
  before any production merge.
- `tools/dex-spike.sh` — device driver, prints PASS/FAIL/INCONCLUSIVE.
- No `PhoneVoiceService`, no bridge, no UI, no AIDL change.
