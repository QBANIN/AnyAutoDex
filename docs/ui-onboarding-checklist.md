# Specyfikacja UI: checklist gotowości / onboarding pierwszego uruchomienia

Status: **propozycja do wdrożenia** (bez kodu produkcyjnego — to specyfikacja dla Android Developera).
Zakres: jeden zwijany panel na Home (telefon), który przy pierwszym uruchomieniu pokazuje w kolejności
5 (w trybie aplikacji: 4) sprawdzeń przed pierwszą jazdą, z jednym przyciskiem „Napraw” na punkt.
Nie blokuje przejścia do listy aplikacji. Zero nowych zależności, zero nowych aktywności.

## 1. Kontekst i miejsce w aplikacji

Start dziś wymaga 4 kroków opisanych tylko w `HelpActivity` (Shizuku po każdym reboot,
UnknownAuto, instalacja „z Play Store”, wybór aplikacji), a karty statusu w `MainActivity.refresh()`
pojawiają się tylko warunkowo — nowicjusz nie widzi całości ani kolejności. W `Prefs` nie ma stanu
„onboarding ukończony”.

Checklist jest więc **kolejnością istniejących kart**, nie nowym układem świata:

- Miejsce: `MainActivity`, w istniejącym `cards` (header `ListView`), **na samej górze** — przed
  kartą `On the car screen`, kartami Shell, kartą DeX, kartą aktualizacji, kartą instalacji
  do auta, notatką o ciemnym ekranie i paskiem DeX Start/Stop.
- Ocena: tylko w istniejącym `refresh()` — bez nowego wątku, timera, listenera i wywołań sieci.
  Źródła prawdy bez zmian: `Shell.state()`, `Shell.requestPermission()`, `Shell.managerLabel()`,
  `MainActivity.isUnknownAutoInstalled()`, `MainActivity.installedForCar()`,
  `MainActivity.unknownAutoLabel()`, `DexSession.get().state()/attentionReason()/actionLabel()/label()`,
  `Prefs.displayModeIsDex()`. Działanie „Napraw” = te same metody, co dziś: `openStore()`,
  `openShizuku()`, `openUnknownAuto()`, `DexSession.get().start()/stop()`.
- Checklist to **jeden kontener**, nie 5 kart. Pięć osobnych kart (jak `card()`) byłoby za wysokie
  i wyglądałoby jak 5 niespokrejonych alertów. Kontener ma ten sam wygląd co karta:
  padding `dp(16)`, tło `Ui.round(Ui.card(this), dp(16))`, marginesy `dp(16)` poziomo / `dp(12)`
  od góry — czyli kopiuj parametry `MainActivity.card()`, ale nie używaj `card()` na wiersze.
- Kiedy checklist jest rozwinięty, **nie dubluj** w nim reprezentowanych kart: ukryj kartę Shell
  (`READY`/`CONNECTING`/…) i kartę `Not installed for the car` oraz pasek DeX Start/Stop.
  Po zwinięciu checklisty `refresh()` wraca do zachowania 1:1 sprzed zmiany.
- Zostają zawsze: karta `On the car screen`, karta uwagi DeX, karta aktualizacji, notatka
  o ciemnym ekranie. `HelpActivity` bez zmian — to nadal referencja tekstowa.

### Widoczność (stan `Prefs`, §4)

| Stan | Co widać na Home |
|---|---|
| `pending` (domyślnie) i `Mirror.carShowing() == false` | Rozwinięty checklist na górze. |
| `pending` i `carShowing() == true` | Ukryty; na górze karta `On the car screen`. Ocena nie ustawia `done`. |
| `done` i wszystkie wymagane punkty OK | Nic — checklist znika całkowicie, bez slim-wiersza. |
| `done` i któryś wymagany punkt padł (np. Shizuku po reboot) | Rozwinięty checklist wraca; flaga `done` zostaje. |
| `skipped` | Slim-wiersz (jak `slim()`): „First-drive checklist skipped — Show checklist again”, przycisk text. |
| Reset w Settings (§4) | Wraca do `pending` przy następnym otwarciu Home. |

„Pomiń” nie może ustawiać `done` — inaczej przy pierwszym `refresh()` checklist od razu wróciłby,
bo wymagane punkty jeszcze nie są OK. Dlatego dwa odrębne stany, nie jeden boolean.

## 2. Struktura komponentów

Jeden kontener `LinearLayout` (VERTICAL), zbudowany w nowej prywatnej metodzie
`buildChecklist()` w `MainActivity` (zwraca `View` albo `null`, gdy ukryty). Pomocnicza metoda
`checklistRow(...)` buduje wiersz. Dane wiersza: prywatna statyczna klasa lub enum
`CheckItem { icon, title, hint, state, buttonLabel, action, contentDescription }`,
gdzie `state ∈ {OK, ACTION, WAITING, LOADING, RESOLVED}`. Ocena w osobnej metodzie
`evaluateChecklist()` zwracającej listę `CheckItem` — czysta względem UI, łatwa do przejrzenia
w review.

```
ChecklistCard (LinearLayout, VERTICAL, padding 16, Ui.round(Ui.card(), 16), margins 16/12)
├── Header (LinearLayout, HORIZONTAL, CENTER_VERTICAL)
│   ├── HeaderText (VERTICAL, weight 1)
│   │   ├── Title TextView — 16 sp, medium, Ui.text()          "Get ready"
│   │   └── Subtitle TextView — 14 sp, Ui.text2(), lineSpacing 1.15
│   │       "X of Y ready. Do these in order — or skip and come back later."
│   └── Skip Button — Ui.textButton(this, "Skip for now")     [48 dp, patrz §3]
├── Row × N (LinearLayout, VERTICAL, padding 0/8/0/8, minHeight 48)
│   ├── Top (LinearLayout, HORIZONTAL, CENTER_VERTICAL)
│   │   ├── Icon ImageView 24×24 dp (Ui.icon, tint Ui.text() albo Ui.accent() gdy OK;
│   │   │   IMPORTANT_FOR_ACCESSIBILITY_NO — status niesie też tekst, patrz §6)
│   │   └── RowText (VERTICAL, weight 1, padding-left 12)
│   │       ├── Title TextView — 14 sp, medium, Ui.text()      (treść z tabeli §2.1)
│   │       └── Hint TextView — 14 sp, Ui.text2(), max 2 linie (treść z tabeli §2.1)
│   └── Bottom (LinearLayout, HORIZONTAL, Gravity.END) — tylko gdy jest przycisk:
│       ├── Ui.filled(...) — przycisk Napraw, 48 dp (ACTION)   [etykieta z tabeli §2.1]
│       └── Ui.textButton(...) — drugorzędne wyjście          [RESOLVED: "Switch to apps"]
│   (OK / WAITING / LOADING nie mają dolnego wiersza; etykieta "Done" / "Waiting"
│    jest częścią RowText, ProgressBar indeterminate 20×20 dp — obok ikony, w Top.)
└── (brak dividerów — rozstęp 8 dp między wierszami + spójność z płaskim wyglądem kart)
```

Zasady wierszy:

- Wiersz **nie jest** jednym elementem klikalnym — tylko przycisk jest celem dotyku.
  Ikona i tekst nie przyjmują kliknięć ani focusu.
- Przycisk „Napraw” jest **zawsze** w osobnym dolnym wierszu wiersza (`Gravity.END`,
  min. wysokość 48 dp), nigdy obok tekstu. Bez pomiaru szerokości i bez ryzyka
  ucięcia etykiet typu „Open UnknownAuto” na 360 dp lub przy skali czcionki 1,3×
  (Home i tak scrolluje, więc dodatkowa wysokość wiersza nic nie kosztuje).
- Nie używaj `setOnClickListener` na ikonie, nie dawaj `alpha` całemu wierszowi —
  odróżnienie WAITING niesie etykieta „Waiting” i kolor `Ui.text2()`.

### 2.1 Punkty checklisty (kolejność = kolejność naprawiania)

| # | Punkt (EN) | Ocena | Stan / przycisk „Napraw” (istniejąca akcja) |
|---|---|---|---|
| 1 | **Shizuku is working** | `Shell.state()` | `READY` → OK (wyjątek `Shell.rootOnOldAndroid()`: ACTION, treść i przycisk jak dziś w `refresh()` — „Open <shizuku>”, `openShizuku()`); `CONNECTING` → LOADING „Connecting to <shizuku>…”; `NO_SHIZUKU` → ACTION „Get Shizuku” (`openStore()`); `NOT_RUNNING` → ACTION „Open <shizuku>” (`openShizuku()`); `OLD_SHIZUKU` → ACTION „Update Shizuku” (`openStore()`). Podpis `<shizuku>` = `Shell.managerLabel()` (np. „Shevery” zamiast „Shizuku”). |
| 2 | **AnyAuto has permission** | `Shell.state()` | `NO_PERMISSION` → ACTION „Allow” (`Shell.requestPermission()`); `READY` → OK; wszystkie inne → WAITING, hint „First get Shizuku working.” |
| 3 | **UnknownAuto is installed** | `isUnknownAutoInstalled()` | `true` → OK; `false` → ACTION `unknownAutoLabel()` = „Get UnknownAuto” (`openUnknownAuto()`). |
| 4 | **AnyAuto is installed for the car** | `installedForCar()` | `true` → OK; `false` i punkt 3 nie-OK → WAITING, hint „First install UnknownAuto.”; `false` i punkt 3 OK → ACTION `unknownAutoLabel()` = „Open UnknownAuto” (`openUnknownAuto()`). Hint ACTION = dzisiejszy `INSTALL_BODY` (bez zmian). |
| 5 | **This phone supports DeX** — **tylko gdy `Prefs.displayModeIsDex()`** | `DexSession` | `ACTIVE` → OK; `STARTING` → LOADING („Starting DeX… may take ~30 s”); `OFF` → ACTION „Start DeX” (`DexSession.get().start(this)`); `ERROR` + `ERR_DEX_UNSUPPORTED` → RESOLVED (patrz niżej); inny `ERROR` → ACTION wg `DexSession.actionLabel()` / `label()` tak jak karta uwagi DeX (Open Shizuku / Allow / Retry). W trybie `apps` punkt **nie istnieje** — licznik liczy 4, nie 5. |

Punkt 5, `ERR_DEX_UNSUPPORTED`: nie ma przycisku naprawczego w aplikacji. Wiersz pokazuje
hint dzisiejszej karty (ustawienia telefonu: General management → Advanced features →
Samsung DeX) i drugorzędny przycisk text **„Switch to apps”** (`Prefs.setDisplayMode("apps")`,
potem `refresh()`). Liczy się jako ukończony dla zwinięcia checklisty — inaczej telefon
bez DeX nigdy nie zamknie onboardingu.

### 2.2 Nagłówek i licznik

- Tytuł: **„Get ready”** (16 sp, medium). Podtytuł z licznikiem dynamicznym:
  `“{done} of {total} ready. Do these in order — or skip and come back later.”`
  (total = 4 w trybie `apps`, 5 w trybie `dex`; `done` liczy tylko OK + RESOLVED).
- Przycisk **„Skip for now”** — `Ui.textButton()`, w nagłówku, `contentDescription`
  „Skip first-drive checklist”. Akcja: `Prefs.setOnboardingSkipped()`, potem `refresh()`.
- Gdy wszystkie wymagane punkty OK i stan to `pending` lub `done`: `Prefs.setOnboardingDone()`
  i checklist znika przy tym samym `refresh()` (bez animacji — Home już tak działa).
- Brak przycisku „Gotowe / zamknij” — checklist zwija się sam, gdy wszystko OK.

## 3. Tokeny M3 (mapowanie na istniejący `Ui.java`)

Aplikacja to klasyczne Views + DayNight + systemowe kolory Material You — **nie wprowadzaj
Compose, nie Material 3, nie `CardView`/`MaterialButton`**. Użyj wyłącznie helperów `Ui`:

| Rola M3 | Źródło w `Ui.java` | Użycie w checklist |
|---|---|---|
| `primary` | `Ui.accent()` (`system_accent1_200/600`, fallback `0xFFADC6FF` / `0xFF1F5FBF`) | Ikony OK, tekst „Done”/status, tło przycisku wypełnionego. |
| `onPrimary` | `Ui.onAccent()` | Tekst przycisku `Ui.filled()`. |
| `surfaceContainer` | `Ui.card()` (`system_neutral1_50/800`) | Tło kontenera. |
| `onSurface` / `onSurfaceVariant` | `Ui.text()` / `Ui.text2()` (`textColorPrimary/Secondary`) | Tytuły / hinty i ikony nie-OK. |
| `onPrimaryContainer` | `Ui.onAccentContainer()` | Nie używane — zostaw, nie wymuszaj. |
| `errorContainer` | `Ui.errorContainer()` / `Ui.onErrorContainer()` | Nie używane w checklist (błędy DeX niosą tekst, nie kolor). |
| `outline` | `Ui.outline()` | Nie używane — brak dividerów i obramowań. |
| Przycisk główny | `Ui.filled()` — 48 dp, promień 24 dp, ripple | „Napraw” (jeden na wiersz). |
| Przycisk drugorzędny | `Ui.textButton()` — min. 48 dp | „Skip for now”, „Switch to apps”. |
| Typografia | `Ui.text(c, s, sp, medium, color)` (SP) | Nagłówek 16 medium, wiersze 14 medium + 14 regular, hinty 14 regular. Przyciski 14 medium (z `baseButton`). |

- **Kształt:** kontener promień 16 dp (jak `card()`), przyciski 24 dp (jak `Ui.filled()`).
- **Elevacja: 0 dp.** Aplikacja jest płaska (GradientDrawable, bez cienia) — nie dodawaj
  `setElevation` ani `CardView` z cieniem. Separacja: marginesy 16 dp poziomo / 12 dp od góry.
- **Dark theme / Dynamic color:** nic do zrobienia specjalnie — `Ui.accent()`/`Ui.card()`
  przełączają się przez `Ui.night()` i kolory systemowe; fallbacki Android 10/11 już istnieją.
  Zweryfikuj tylko wizualnie w obu motywach (patrz §7).
- **Nowy kolor / nowy typ / nowa ikona: zero.** Ikony: `ic_shell` (punkty 1–2), `ic_car`
  (punkty 3–4), `ic_phone_alert` (punkt 5), `ic_check` z tintem `Ui.accent()` (stany OK).
  Ikony punktowe tint `Ui.text()` (jak `card()`), OK tint `Ui.accent()` (jak `slim()`).

## 4. Stan w `Prefs` (nowe klucze)

Jeden klucz, zgodnie z płaskim stylem `SharedPreferences("anyauto")`:

| Klucz | Typ | Domyślnie | Znaczenie |
|---|---|---|---|
| `onboarding_state` | String | `"pending"` | `"pending"` / `"done"` / `"skipped"`. |

API w `Prefs.java` (nazewnictwo jak `installCardHidden`/`hideInstallCard`):

```java
static String onboardingState(Context c);            // "pending" | "done" | "skipped"
static void setOnboardingDone(Context c);            // -> "done"
static void setOnboardingSkipped(Context c);         // -> "skipped"
static void resetOnboarding(Context c);              // -> "pending"
```

Reguły:

- `done` **nie** zamyka checklisty na stałe: widoczność = `state == pending`
  albo (jakikolwiek wymagany punkt nie-OK, w tym po `done`).
- `skipped` jest lepkie — checklist wraca tylko po tapnięciu slim-wiersza „Show checklist again”
  (→ `pending`) lub resetu w Settings.
- Upgrade wersji **nie** otwiera checklisty ponownie (unlike `installCardHidden`, który jest
  wersjowy) — celowo: dokuczanie przy każdej wersji to strata. Reset jest manualny.
- Zapisz stan w `refresh()` (gdy wszystkie OK), nie w listenerze przycisku — `refresh()` jest
  jedynym miejscem, w którym ocena jest świeża.

**Reset w Settings:** w `refreshUpdates()` (karta „Updates & support”), po wierszu „Help”,
dodaj `optionRow("Show the first-drive checklist again",
"Reset the readiness checklist shown on Home.", null, v -> { Prefs.resetOnboarding(this);
Toast.makeText(this, "Checklist will show on Home.", Toast.LENGTH_SHORT).show(); })`.
Żadnej innej zmiany w Settings.

## 5. Stany interakcji

| Stan | Wygląd | Zachowanie |
|---|---|---|
| OK | `ic_check`, tint accent; po prawej tekst „Done” (14, `text2`). | Brak przycisku; wiersz nieklikany. |
| ACTION | Ikona punktu, tint `text`; po prawej `Ui.filled()` „Napraw”. | Tap → istniejąca akcja; `refresh()` po powrocie (już działa przez `onResume`/listener). |
| WAITING | Ikona punktu, tint `text2`; po prawej tekst „Waiting”. | Brak przycisku. Wskazuje, że najpierw trzeba ukończyć wcześniejszy punkt. |
| LOADING | `ProgressBar` indeterminate 20×20 dp (jak `slim()` przy `CONNECTING`). | Brak przycisku; tekst stanu w hintie (np. „Connecting to Shizuku…”). |
| RESOLVED (DeX unsupported) | Ikona `ic_phone_alert`; po prawej `Ui.textButton()` „Switch to apps”. | Hint: gdzie w telefonie włączyć DeX. Liczy się jako ukończony. |
| Header — Skip | `Ui.textButton()` „Skip for now”. | Zawsze dostępny w nagłówku; `skipped` + slim-wiersz. |
| Skupienie (keyboard/D-pad) | Ripple z `Ui.filled()`/`Ui.textButton()` (jak dziś). | Kolejność focusu: Skip → wiersze 1..N (przyciski). Każdy cel ≥ 48×48 dp. Nie zmieniaj `Ui.baseButton` (`stateListAnimator = null` zostaje). |
| Pusty stan | — | Checklist nie ma własnego stanu pustego: gdy wszystko OK, znika; gdy nie ma wybranym aplikacji, istniejący empty state („No apps in the car yet”) zostaje poniżej bez zmian. |
| Błąd | — | Brak osobnych komunikatów błędu: błąd = stan ACTION/LOADING w wierszu, z hintem z `DexSession.label()`/`Shell.state()`. |
| Wyłączony | WAITING to jedyny „wyłączony” wiersz — nie ma przycisku, nie jest przyciemniony alpha. | — |
| Hover | Brak — aplikacja telefonowa, dotyk; ripple na przyciskach jak wszędzie. | — |

## 6. Dostępność (WCAG 2.1 AA)

- **Kontrast:** tekst 14 sp wymaga ≥ 4,5:1. Hinty tylko w `Ui.text2()` (secondary), ikony
  24 dp ≥ 3:1. Fallbacki dnia/nocy z `Ui` (`#1F5FBF` na `#EEF0F6`, `#ADC6FF` na `#1E2024`)
  te progi spełniają; nie używaj `accent` na mały tekst hintu — tylko na ikony OK i przyciski.
- **Nie kolor/ikona tylko:** każdy stan ma tekst — „Done” / „Waiting” / hint z opisem stanu.
  Ikony dekoracyjne: `IMPORTANT_FOR_ACCESSIBILITY_NO` (jak pasek DeX w `refresh()`).
  Przycisk „Napraw”: `contentDescription = "Fix: <tytuł punktu>"` (np. „Fix: Shizuku is working”),
  widoczna etykieta zostaje krótka („Open Shizuku”). Slim-wiersz i nagłówek: `contentDescription`
  nagłówka „First-drive checklist, {done} of {total} ready”.
- **Cele dotyku ≥ 48×48 dp** — gwarantowane przez `Ui.filled()`/`Ui.textButton()`
  (`minHeight` 48 dp + padding poziomy 20 dp). Wiersz bez przycisku nie jest celem.
- **Skala czcionki 1,3× / 1,5×:** tekst w sp, wiersze `WRAP_CONTENT`, brak stałych wysokości
  wierszy; przy 1,3× przycisk może zejść pod tekst (§2) — nic nie może zostać ucięte.
- **Ruch:** zero animacji zwijania/rozwińcia — `refresh()` przebudowuje `cards` od razu
  (jak dziś). `prefers-reduced-motion` nic nie zmienia — to cecha, nie ograniczenie.
- **TalkBack:** kolejność odczytu = kolejność wizualna (nagłówek → licznik → wiersze 1..N).
  Nie grupuj przycisków w osobną nawigację.

## 7. Adaptacja layoutu

- **Telefon, portrait (główny przypadek):** jedna kolumna, checklist na górze `cards`,
  scroll przez istniejący `ListView`. Po zwinięciu (wszystko OK) scroll wraca do normalnego
  zachowania; istniejąca logika scroll-into-view dla empty state (`refresh()`, `post(...)`)
  działa na podstawie zmierzonej pozycji — nie modyfikuj jej.
- **Wąski ekran (< 360 dp) / landscape telefonu:** jedna kolumna, przycisk pod tekstem (§2).
  Checklist jest w headerze listy, więc w landscape scrolluje razem z listą — nie wyjmuj jej
  poza `cards`.
- **Tablet / foldable (szerokość ≥ 600 dp):** nadal jedna kolumna, ta sama kolejność i
  cele ≥ 48 dp. Opcjonalnie: kontener ograniczony do max. 640 dp i wycentrowany (wrapper
  `LinearLayout` HORIZONTAL z `Gravity.CENTER_HORIZONTAL`) — **nieblokujące**, nie rób
  dwóch kolumn wierszy (licznik „X of Y” i kolejność „najpierw to” tracą sens przy siatce).
- **Ekran auta:** checklist jest **tylko** na Home telefonu. Nigdy nie renderuj jej w
  `car/*` ani w template’ach Android Auto; nie wywołuj `openStore()`/`openUnknownAuto()`
  bez tapnięcia.
- **Dark theme:** patrz §3 — tokeny `Ui` już przełączają motyw.

## 8. Pliki do zmiany (Developer)

1. `src/pl/qbanin/anyautodex/Prefs.java` — klucz `onboarding_state` + 4 metody z §4.
2. `src/pl/qbanin/anyautodex/MainActivity.java` — `evaluateChecklist()` / `buildChecklist()` /
   `checklistRow(...)`, tłumienie duplikatów kart w `refresh()`, slim-wiersz dla `skipped`.
3. `src/pl/qbanin/anyautodex/SettingsActivity.java` — jeden `optionRow` resetu w `refreshUpdates()`.

Bez zmian: `Ui.java`, `HelpActivity.java`, `Shell.java`, `DexSession.java`, `res/values/*`,
żaden nowy drawable. Wszystkie nowe napisy **hardkodowane po angielsku** w `MainActivity`
(jak reszta Home; `strings.xml` ma tylko `app_name`) — polska wersja czeka na PRIV-74.

**Nie rób:** karuzeli onboardingowej, ilustracji, nowego screena, automatycznego startu
Shizuku, timera/pollingu, punktu „wybierz aplikacje” (jest już pusty stan + przycisk
„Choose apps” na dolnym pasku), liczenia „aplikacja w samochodzie” jako wyboru aplikacji.

## 9. Kryteria akceptacji (Tester)

1. Świeża instalacja (clear data): checklist jest **pierwsza** na Home, przed kartami
   statusu; 4 punkty w trybie `apps` / 5 w trybie `dex`, w kolejności z §2.1; licznik
   „0 of 4 ready” (odpowiednio 5).
2. Każdy „Napraw” prowadzi do istniejącego celu (Play Store / Shizuku / UnknownAuto /
   Retry / Start DeX) i po powrocie wiersz przelicza się bez restartu.
3. Punkt 2 jest „Waiting”, dopóki punkt 1 nie jest OK; punkt 4 jest „Waiting”, dopóki
   UnknownAuto nie jest zainstalowany. Punkt 5 nie istnieje w trybie `apps`.
4. Po spełnieniu wszystkich punktów checklist znika; ponowne otwarcie jej nie pokazuje.
   Zabicie Shizuku (reboot) → checklist wraca, z punktem 1 w stanie ACTION.
5. „Skip for now” → slim-wiersz; „Show checklist again” → rozwinięty checklist.
   Settings → „Show the first-drive checklist again” → checklist przy następnym otwarciu Home.
6. Telefon bez DeX (tryb `dex`): punkt 5 RESOLVED z „Switch to apps” → tryb `apps`,
   checklist znika (jeśli reszta OK).
7. `carShowing() == true`: checklist ukryty, karta `On the car screen` na górze.
8. Po zwinięciu checklisty wygląd Home (karty statusu, pasek DeX, empty state, dolny pasek)
   identyczny jak przed zmianą.
9. 360 dp + skala czcionki 1,3×: nic ucięte, cele ≥ 48 dp; TalkBack odczytuje licznik
   i „Fix: …” w kolejności 1..N; dark theme bez utraty kontrastu.
10. `./build.sh` i `./build.sh verify` przechodzą; `git grep` nie pokazuje nowych zależności.
