# PRIV-298 — Hermes (DexVoice) settings screen — UI specification

Status: design only, no production code. Supersedes the raw
`LinearLayout`/`EditText`/`Button` screen in `DexVoiceActivity` at PR #105
head `0b1119e`. Implementer: Android Developer. Tester: Android Tester.

## 1. Context and scope

- Screen: `DexVoiceActivity` — Hermes connection settings for the
  "Hej Jarvis" voice loop (`DexVoiceService`, `DexVoiceBridge`, `Prefs`
  keys `dex_voice_*`). Entry: keep current launcher label / intent; no
  navigation change required by this spec.
- Preserved behaviour (do not change semantics): base URL, Bearer token
  (password field, empty default, no token in code/docs), STT / act / TTS /
  health paths (normalised on save: empty → default, leading `/` added),
  destructive-confirm toggle (default on, saved on change), Save,
  Test `/health` (saves first, runs on a background thread), Start/Stop
  listening (saves first, `RECORD_AUDIO` permission gate), live status
  refreshed in `onResume()`.
- Context: phone settings screen primarily; the same activity must remain
  usable when the phone display is the DeX virtual display (larger,
  landscape, pointer/touch). Android Auto itself shows no Hermes UI —
  driving safety rules therefore apply to touch targets, not to
  template restrictions (Car App Library templates are out of scope).
- Stack constraint: this project is plain Views + the `Ui` helper, **no
  Compose, no Material AAR**. Reuse `Ui.*` exactly; do not introduce
  Compose/Material3 dependencies for one screen.

## 2. Design tokens — reuse `Ui`, add nothing new

| Role | Source | Value / rule |
|---|---|---|
| Primary / onPrimary | `Ui.primary()` / `Ui.onPrimary()` | Day `#1F5FBF` / white; night `#ADC6FF` / `#002F67` (Material You system colours on API 31+, fixed fallbacks below it) |
| PrimaryContainer / onPrimaryContainer | `Ui.primaryContainer()` / `Ui.onPrimaryContainer()` | Day `#D8E3FF` / `#0B2D6B`; night `#274A80` / `#D8E3FF` |
| Surface / onSurface | `Ui.surface()` / `Ui.onSurface()` | System `neutral1_50`/`neutral1_800` fallback `#EEF0F6`/`#1E2024`; text from DayNight theme |
| SurfaceContainer | `Ui.surfaceContainer()` | Day `#E6E9F0`, night `#24272E` |
| SurfaceVariant text | `Ui.onSurfaceVariant()` (= `Ui.text2()`) | Secondary text only, never for required info alone |
| Error / ErrorContainer | `Ui.error()` / `Ui.errorContainer()` + `Ui.onErrorContainer()` | Day `#BA1A1A` / `#F9DEDC`; night `#FFB4AB` / `#601410` |
| Outline / OutlineVariant | `Ui.outline()` / `Ui.outlineVariant()` | Field borders / dividers |
| Type | `Ui.title()` 17sp medium, `Ui.body()` 14sp, `Ui.label()` 14sp medium, `Ui.caption()` 12sp | Headings 17sp medium; labels 14sp medium; hints/supporting 13–14sp regular; captions 12sp. All `sans-serif` / `sans-serif-medium`, no new typeface |
| Shapes | `Ui.round(color, radius)` | Cards 16dp, field containers 12dp, buttons pill 24dp (existing `Ui.filled`/`outlined`/`textButton`), icon containers 8dp (as `SettingsRows`) |
| Elevation | none (flat) | Cards distinguished by surface colour + 16dp radius, as `SettingsActivity` hub. No shadows / `elevation` |
| Spacing | 4dp grid | Screen padding 16dp; card inner padding 16dp; field gap 16dp; section gap 24dp; row min height 64dp (hub parity) |
| Buttons | `Ui.filled` / `Ui.outlined` / `Ui.textButton` | 48dp min height, 14sp medium, non-caps, 20dp horizontal padding — already in `Ui` |
| Motion | `Ui.fade()` (200ms) | Activity enter only; no-op under `Ui.reducedMotion()` |

Dark theme and Dynamic Colour: inherit automatically — every colour above
goes through `Ui`/`android.R.color.system_*`; **no hard-coded hex in the
new code** (tests: grep the diff for `0xFF` / `#` colour literals in
`DexVoiceActivity` and helpers).

## 3. Layout

Single scrollable column (`ScrollView`, no nested scrolling), top app bar
like `SettingsActivity` category screens: back arrow (`ic_back`, tinted
`onSurface`) + title **„Hermes — głos"** (17sp medium), 1dp
`outlineVariant` divider below. Content max width 720dp, centred
(`ScrollView` + `ConstraintLayout`-free `LinearLayout` with
`MATCH_CONSTRAINT`-equivalent weight-0 wrap and a 720dp cap via
`LayoutParams` max width on API 26+); full width below 720dp.

### 3.1 Status card (first, always visible)

`primaryContainer` background, 16dp radius, 16dp padding, row min 64dp:

- Left: 40dp icon container (8dp radius, `Ui.surface()` tile with
  `primary` icon, as hub `iconContainer`) with icon by state: mic (`ic_mic`, 24dp) when
  listening, check (`ic_check`) when stopped/idle, error (`ic_close`)
  when error.
- Title 14sp medium `onPrimaryContainer`: `Słuchanie` / `Wyłączone` /
  `Błąd` / `Start…` / `Zezwól na mikrofon`.
- Subtitle 13sp `onPrimaryContainer`: one line, e.g. last test result or
  `Hermes: <host>` — never the token.
- Right: the Start/Stop toggle as `Ui.filled` (primary action of the
  screen). It lives here, not at the bottom.
- `contentDescription` on the row: `„Stan: <title>. <subtitle>"`
  (hub parity, `SettingsActivity.categoryRow`).

### 3.2 Card 1 — „Połączenie" (connection)

`Ui.surface()` card, 16dp radius, 16dp padding, section title 14sp medium
+ optional caption. Fields, each a labelled text field (§4):

1. Adres Hermes (base URL) — `http://192.168.10.100:8080`, URL keyboard.
2. Token Bearer — password, visibility toggle, hint
   `pusty = bez tokenu`.

Action under the fields (one `Ui.outlined` button, 48dp):

- **Test połączenia** — runs `health()` on a background thread; while
  running, disabled + label `Testowanie…` + `ProgressBar` (indeterminate,
  `onSurfaceVariant`) inline in the status card; result written to the
  status card, not to a separate text view. Save happens silently
  before Test and Start (existing behaviour); the visible Save is the
  sticky footer (§3.5).

### 3.3 Card 2 — „Ścieżki" (endpoints)

Same card style, four labelled fields in a 2-column grid on ≥600dp
width (DeX/tablet/landscape), single column below:

- Ścieżka STT (`/stt`), Ścieżka akcji (`/dex/act`),
  Ścieżka TTS (`/tts`), Ścieżka zdrowia (`/health`).

Each field shows its **default** as supporting text under the label when
the field is empty (`„domyślnie /stt"`), and a caption above the card:
`Puste pole = wartość domyślna; brak „/" zostanie dodany.` Path keyboard
(`TYPE_TEXT_FLAG_NO_SUGGESTIONS`), no auto-capitalisation.

### 3.4 Card 3 — „Bezpieczeństwo" (safety)

One switch row, 64dp min height, matching hub rows:

- Switch (Material switch, `Ui.primary()` track when on, `onSurfaceVariant`
  thumb when off) + title 14sp medium `Potwierdzaj destrukcyjne polecenia`
  + subtitle 13sp `„Zamknij / wszystko zamknij wymaga „tak""`.
- Saved on change (existing behaviour), not deferred to Save.
- Switch `contentDescription` = title; state announced by TalkBack
  automatically.

### 3.5 Sticky footer

Pinned below the `ScrollView` (not scrolling away): one full-width
`Ui.filled` **Zapisz** (48dp) + a dirty-dot indicator (8dp
`Ui.primary()` dot before the label) when any field differs from the
saved `Prefs` values. On save: dot clears, status card subtitle shows
`Zapisano` for 3s (or until next event), and the footer button briefly
shows a check icon. Footer is `imePadding`-aware so the keyboard does
not cover it.

## 4. Text fields (the core fix)

Replace bare `EditText` with a labelled field group, built once as a
helper (e.g. `DexVoiceFields.field(...)` or a private factory in
`DexVoiceActivity` — Developer chooses, one place only):

- Container: `surfaceContainer` fill, 1dp `outlineVariant` stroke,
  12dp radius, min height 56dp, 16dp horizontal padding. Focused:
  stroke becomes `primary`, 2dp; background stays `surfaceContainer`.
  Error: stroke `error` 2dp, background `errorContainer` tint.
- Label: 14sp medium `onSurface`, **above** the container (not a hint
  inside the field — hints inside fields are lost once filled).
- Supporting text: 12sp `onSurfaceVariant` under the container
  (default value / format example / error message).
- Input: 16sp regular `onSurface` (≥16sp prevents iOS-style zoom and
  improves legibility at a glance), single line, `ellipsize=END`,
  `maxLines=1` for paths, URL truncated from the left is forbidden —
  truncate middle for URL display only if needed.
- Token: password transformation + trailing visibility `ImageButton`
  (24dp icon, 48dp touch target, `ic_visibility`/`ic_visibility_off`
  — new drawables, same vector style as `ic_*`), `contentDescription`
  `„Pokaż token"` / `„Ukryj token"`. Token value never appears in any
  `contentDescription`, log, or status text.
- Keyboard types: URL → `TYPE_CLASS_TEXT | TYPE_TEXT_VARIATION_URI`,
  no suggestions for paths, password for token, `imeOptions=DONE` on
  the last field, `next` elsewhere.
- Filled/empty: empty field shows supporting text (default or example);
  filled field hides the example, keeps the default caption only for
  path fields when value ≠ default.
- Error state (validation, §5): red stroke + supporting text in
  `error` colour + `isError` on the field + TalkBack announcement.

## 5. States

| State | Trigger | Visual / behaviour |
|---|---|---|
| Empty (first run) | no saved values | URL pre-filled with default `http://192.168.10.100:8080`; token empty; paths pre-filled with defaults (`/stt` etc. — keep current `Prefs` getters); supporting captions show defaults |
| Filled / dirty | user edits | dirty dot in footer; fields show entered values; Save enabled (always enabled, but dot indicates unsaved) |
| Saved | Save tapped | footer dot clears, check flash, status subtitle `Zapisano` |
| Test in progress | Test tapped | Test + Start + Save disabled (alpha 0.38, as `SettingsDialogs.styleSegment`); indeterminate progress in status card; field focus lost |
| Test OK | `health()` → `ok` | status card `primaryContainer`, check icon, subtitle `Połączono: <host> (<path>)` |
| Test failed | any other `health()` result | status card `errorContainer`/`onErrorContainer`, subtitle `Nie połączono: <reason>`; field errors if URL empty/invalid |
| Validation error | Save/Test/Start with empty URL or URL without scheme/host | URL field error state; status subtitle `Podaj adres Hermes`; focus moves to URL field; no network call |
| Listening | service running | status `Słuchanie`; toggle label `Stop`; card icon mic |
| Permission needed | `RECORD_AUDIO` denied at Start | status subtitle `Zezwól na mikrofon`; system permission dialog; no service start |
| Starting | Start tapped, permission granted | status `Start…`, toggle disabled 500ms or until `onResume` |

No dead `status: …` text view: all status goes through the status card
(§3.1). The raw `status: zapisano` / `status: test: …` strings are
removed.

## 6. Accessibility — WCAG 2.1 AA

- Contrast: all `Ui` pairs already pass AA on both themes (verified
  pairs: primary/onPrimary, onPrimaryContainer/primaryContainer,
  onSurface/surface, onSurfaceVariant/surfaceContainer, error/
  errorContainer). Do not introduce custom colours. Disabled buttons
  (alpha 0.38) are exempt from 4.5:1 but must not be the only signal
  (label changes to `Testowanie…`).
- Touch targets: every interactive element ≥48×48dp (fields 56dp,
  buttons 48dp, visibility toggle 48dp, switch row 64dp, back 48dp).
- Text: body ≥14sp, input 16sp; layout survives 200% font scale
  (fields wrap, cards scroll, no fixed heights except min heights).
- TalkBack: labels above fields are read via `hint`/`contentDescription`
  on the field (label text as `contentDescription` prefix is not enough
  — set `android:hint` to the label and keep the visible label as a
  separate `TextView`); error announced via
  `AccessibilityEvent.TYPE_ANNOUNCEMENT` / `announceForAccessibility`;
  switch and buttons use standard roles; status card row has one
  combined `contentDescription` (hub parity).
- Focus: visible 2dp primary ring on focused fields (stroke change
  §4); D-pad / keyboard order = visual order: back → status toggle →
  URL → token (+visibility) → paths → switch → Test → footer Save.
- Motion: `Ui.fade()` only; respect `Ui.reducedMotion()`; no pulsing
  mic animation unless reduced-motion disables it (keep static mic icon
  — simpler and safe).
- Token privacy: password masking default, no token in descriptions.

## 7. Adaptive layout

- Phone portrait (<600dp): single column, full-width cards, stacked
  Test/Save actions under 360dp width.
- Phone landscape / foldable unfolded / DeX virtual display (≥600dp
  width): two-column path grid (§3.3); connection card fields keep
  single column (URL + token are long); content capped at 720dp and
  centred, cards never stretch full-bleed on a DeX display.
- Density: all sizes in dp/sp via `Ui.dp()`; no px.
- Keyboard open: `ScrollView` + `imePadding` on the footer; focused
  field scrolled into view (`requestRectangleOnScreen` behaviour of
  `ScrollView` is sufficient).

## 8. Strings and resources

- Move all hard-coded Polish literals out of `DexVoiceActivity` into
  `res/values/strings.xml` + `res/values-pl/strings.xml` (existing
  convention), prefixed `dex_voice_`. No new colour resources.
- New drawables only: `ic_mic`, `ic_visibility`, `ic_visibility_off`
  (24×24 vector, same stroke style as `ic_check`/`ic_back`).
- Keep `DexVoiceActivity` label `DexVoice` in the manifest (no change).

## 9. Acceptance criteria

Developer (PR on `QBANIN/AnyAutoDex`, `--repo QBANIN/AnyAutoDex`):

1. `DexVoiceActivity` uses only `Ui.*` tokens, `Ui.filled`/`outlined`/
   `textButton`, 16dp cards, 12dp fields, 48dp+ targets; no bare
   `EditText`/`Button`/`CheckBox`/`LinearLayout`-only screen, no
   hard-coded hex colours or Polish literals in the activity.
2. All §3 sections present in order: status card → Połączenie →
   Ścieżki → Bezpieczeństwo → sticky footer; Start/Stop in the status
   card; Save in the footer (plus silent save before Test/Start).
3. Token field: password + visibility toggle; paths grid ≥600dp;
   switch row (not `CheckBox`) saved on change.
4. States §5 demonstrable: empty/filled/dirty/saved, test progress
   (disabled + spinner), test OK/error, URL validation error,
   permission-needed, listening/stopped.
5. Behaviour unchanged vs `0b1119e`: same `Prefs` keys/defaults,
   normalisation, `DexVoiceBridge.health()` on a background thread,
   `DexVoiceService` start/stop, `onResume` status refresh.
6. `./tools/test.sh` green (455+ checks, add field-validation unit
   tests if validation is factored out — e.g. URL emptiness/scheme).

Tester (after Reviewer PASS):

1. Phone portrait + DeX virtual display (landscape, ≥600dp): layout,
   path grid, footer visible with keyboard open.
2. TalkBack pass: field labels, errors, switch, status card.
3. Dark + light theme screenshots; 200% font scale no overlap.
4. End-to-end: save → Test OK against a live Hermes (or stub),
   Test error with Hermes off, Start/Stop with mic permission
   granted/denied, destructive-confirm switch persists.
