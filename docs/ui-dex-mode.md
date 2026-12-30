# Specyfikacja UI: tryb DeX w ustawieniach AnyAuto

Status: **propozycja do wdrożenia** (bez kodu produkcyjnego — to specyfikacja dla Android Developera).
Zakres: opcjonalny **tryb DeX** obok aktualnego trybu (aplikacje na ekranie AA — zostaje domyślny), opcje DeX (rozdzielczość, DPI, auto-start), indicator stanu sesji, przepływ włączania/wyłączania oraz layouty pod ekran auta i telefon.

## 1. Kontekst i miejsce w aplikacji

Dzisiaj konfiguracja AnyAuto mieszka w menu overflow ekranu głównego telefonu (przełączniki: Full screen, Stretch portrait, Keep phone on, Keyboard, Nav bar side, Pointer buttons, Auto-update) + karty statusu na home (Shizuku, update, instalacja do auta). Tryb DeX wymaga więcej miejsca niż pojedynczy toggle (opcje panelu, stany błędów, status sesji), dlatego:

- Powstaje **ekran Ustawień** (nowy, w Compose) z sekcjami; obecne przełączniki z menu wchodzą do niego jako sekcja „W pojeździe". W menu zostaje tylko skrót „Settings".
- Karta statusu sesji DeX pojawia się też na **home** (istniejący wzorzec kart statusu) — tylko gdy coś wymaga uwagi (sesja w błędzie, DeX wybrany a Shizuku zgasł).
- Ekran telefonu **Preview** pokazuje podgląd aktywnego trybu: w trybie DeX — stream DeX zamiast lustra aplikacji, z tym samym overlayem nawigacji co w aucie.

Nowe klucze `Prefs` (spójne z istniejącym płaskim `SharedPreferences("anyauto")`):

| Klucz | Typ | Domyślnie | Znaczenie |
|---|---|---|---|
| `display_mode` | String | `"apps"` | `"apps"` (aktualny tryb) / `"dex"` |
| `dex_w`, `dex_h` | Int | `1280`, `800` | wymiary displaya DeX |
| `dex_dpi` | Int | `240` | DPI displaya DeX |
| `dex_auto_start` | Boolean | `true` | „uruchom DeX po starcie AA" |

Stan sesji DeX jest **efemeryczny** (nie trwały) — wynika z życia procesu sesji; po restarcie aplikacji sesja = `OFF`.

## 2. Ekran Ustawień — struktura

Pionowa lista sekcji (jedna kolumna, działa też w wąskiej kolumnie auta). Nagłówek ekranu: `Settings` (TopAppBar, titleLarge). Sekcje w tej kolejności:

1. **Display mode** — sekcja trybu (patrz §3).
2. **DeX session** — status sesji + błędy (patrz §5).
3. **DeX options** — widoczna tylko gdy `mode == DEX` (patrz §4).
4. **In the car** — istniejące przełączniki przeniesione z menu.
5. **Updates** — istniejące (auto-update, „Check now").

Reguła widoczności `DeX options`: panel renderuje się tylko dla `mode == DEX`; przejście `APPS → DEX` otwiera panel z animacją wysokości (200 ms, easing standardowy), `DEX → APPS` zamyka. Przy `reduceMotion` — bez animacji.

## 3. Sekcja „Display mode"

Komponent: `SegmentedSingleChoiceButton` (M3) z dwoma segmentami:

| Segment | UI copy | Stan |
|---|---|---|
| Aktualny tryb | `Apps` | domyślny, zaznaczony na starcie |
| Tryb DeX | `Samsung DeX` | zaznaczony gdy `display_mode == "dex"` |

Stany komponentu:

| Stan | Wygląd | Zachowanie |
|---|---|---|
| **enabled** (oba tryby dostępne) | segmenty w kolorach `surface`/`onSurface`, zaznaczony: `secondaryContainer`/`onSecondaryContainer` | tap = zmiana trybu (wstrzymuje/uruchamia sesję wg przepływu §6) |
| **unsupported** (urządzenie bez DeX) | segment `Samsung DeX` wyblakły (`outline` + `onSurfaceVariant`, `disabled`), pod sekcją tekst: `Requires a Samsung phone with Samsung DeX` (bodyMedium, `onSurfaceVariant`) | tap bezskuteczny; panel opcji niewidoczny |
| **transition** (sesja `STARTING` lub stop w toku) | oba segmenty `disabled` | zmiana trybu zablokowana do końca operacji |
| **focus** | ring 4 dp, `primary` @ 40% opacity, na zewnątrz segmentu | nawigacja klawiaturą/pointerem |

Zasada zmiany trybu: `APPS → DEX` tylko ustawia tryb (`display_mode`) — nie uruchamia od razu sesji; sesja startuje przy połączeniu z Android Auto (gdy `dex_auto_start` WŁ) albo ręcznie przyciskiem „Start DeX" na karcie „DeX session"; `DEX → APPS` zatrzymuje sesję. Wybór trwa (`display_mode`). Przy połączeniu z AA w trybie `dex` z włączonym `dex_auto_start`: `AnySession` wczytuje stan po stronie usługi (`DexSession.ensureRunning`), a jeśli sesja nie należy do bieżącego procesu (jej port wideo zginął ze starym procesem), restartuje ją.

## 4. Panel „DeX options"

Pojedyncza kolumna `ListItem`-ów (ikonka 18 dp + label + wartość/control po prawej), wewnątrz karty M3 (`surface`, zaokrąglenie 12 dp, wewnętrzne padding 16 dp).

| Wiersz | Control | Walidacja |
|---|---|---|
| `Resolution` | `ExposedMenu`: `1280 × 800`, `1600 × 900`, `Custom` | wybór presetu zapisuje `dex_w`/`dex_h`; `Custom` otwiera dwa pola poniżej |
| `Custom width` / `Custom height` | `OutlinedTextField` (numeric, ime number) — widoczne tylko dla `Custom` | W: 480–3840, H: 320–2160, `W > H` (landscape), oba podzielne przez 2; błąd → `error` pod polem + zapis blokowany; wartość poza zakresem po stracie focus koryguje się do najbliższego dozwolonego (assist text) |
| `DPI` | `ExposedMenu`: `160`, `213`, `240`, `320` | zapis do `dex_dpi`; brak walidacji (zamknięta lista) |
| `Start DeX with Android Auto` | `Switch` M3 | zapis do `dex_auto_start`; działa tylko przy `mode == DEX` (panel i tak widoczny tylko w DEX) |

Zmiana `Resolution`/`DPI`, gdy sesja `ACTIVE`: `Snackbar` („DeX will restart") → sesja restartuje się z nowymi parametrami (stop → start, stan `STARTING`). Zmiana, gdy sesja `OFF`: zapis bez restartu (aplikuje się przy kolejnym starcie).

## 5. Indicator stanu sesji (karta „DeX session")

Wiersz statusu (ikonka 18 dp + tekst labelLarge + opcjonalne działanie text button po prawej):

| Stan sesji | Ikona | Tekst | Działanie |
|---|---|---|---|
| `OFF` | `ic_shell` (neutralne) | `DeX off` | — |
| `STARTING` | indeterminate `CircularProgressIndicator` 24 dp | `Starting DeX…` | — (wszystkie kontrole trybu disabled) |
| `ACTIVE` | `ic_car` w `primary` | `DeX running` | — |
| `ERROR(NoShizuku)` | `ic_phone_alert` w `error` | `Shizuku isn't running` | `Open Shizuku` |
| `ERROR(ShizukuNotAllowed)` | `ic_phone_alert` | `Allow AnyAuto in Shizuku` | `Open Shizuku` |
| `ERROR(DexUnsupported)` | `ic_phone_alert` | `This phone has no Samsung DeX` + podpowiedź tekstowa `Enable DeX in phone Settings (General management → Advanced features → Samsung DeX)` (bodyMedium) | brak przycisku (decyzja: wariant B) |
| `ERROR(Timeout)` | `ic_phone_alert` | `DeX didn't start (20 s)` | `Retry` |
| `ERROR(StreamFailed)` | `ic_phone_alert` | `DeX video stream failed` | `Retry` |

Timeout = brak pierwszej klatki streamu w 20 s od startu. Karta błędu używa kontenera `errorContainer` z tekstem `onErrorContainer` (wariant na całej karcie) — czytelne z odległości, w aucie i na telefonie.

Karta statusu na **home** pokazuje ten sam stan tylko dla stanów wymagających uwagi: `ERROR(*)` i `mode == DEX` z Shizuku zgasłym. Po rozwiązaniu (sesja `ACTIVE` lub tryb `APPS`) znika — spójnie z istniejącym wzorcem kart „tylko gdy coś trzeba zrobić".

**Pole „Type into DeX"** (telefon, widoczne tylko gdy sesja `ACTIVE`): poniżej wiersza statusu na karcie „DeX session" — jedno-liniowe pole tekstowe (`bodyLarge`, target ≥ 48 dp, role kolorów z §9). Tekst wpisany na telefonie jest wysyłany **na żywo** do displaya DeX: każdy znak przez istniejące `IDisplayService.keyChar(int)`, Backspace jako `KEYCODE_DEL`, akcja Enter jako `KEYCODE_ENTER`; `DisplayService.inputTarget()` routuje input do displaya DeX, gdy sesja jest aktywna. Semantyka: telefon zachowuje się jak fizyczna klawiatura podpięta do desktopa DeX — znaki lądują w **polu z focus** na ekranie DeX (widoczne na ekranie auta), niezależnie od tego, czy DeX pokazuje własną klawiaturę ekranową (obie drogi wpisują do tego samego polu — brak konfliktu). W stanach `OFF`/`STARTING`/`ERROR(*)` pole nie jest rysowane (wzorzec karty „tylko gdy coś trzeba zrobić"). Etykieta: `Type into DeX`, hint: `Text goes to the focused field on the DeX screen`. Szczegóły rozstrzygnięcia: §14, pkt 3.

## 6. Przepływ (diagram)

```mermaid
flowchart TD
    A[Ustawienia: wybór trybu] -->|Samsung DeX| B{Urządzenie wspiera DeX?}
    B -->|nie| C[Segment disabled + opis 'Requires Samsung DeX']
    B -->|tak| M[Tryb ustawiony (display_mode=dex), sesja OFF]
    M -->|przycisk „Start DeX" albo start AA + dex_auto_start WŁ| D{Shizuku gotowe?}
    D -->|brak / zgasł / niezaufane| E[Karta błędu + Open Shizuku]
    E -->|użytkownik naprawia Shizuku| D
    D -->|tak| F[Sesja: STARTING]
    F -->|pierwsza klatka ≤ 20 s| G[Sesja: ACTIVE — ekran AA pokazuje DeX]
    F -->|timeout / błąd streamu| H[Karta błędu + Retry]
    H -->|Retry| F
    G -->|Ustawienia: wybór 'Apps'| I[Zatrzymanie streamu + zamknięcie DeX]
    I --> J[Sesja: OFF — ekran AA z siatką aplikacji]
    J -->|start AA + mode=Dex + dex_auto_start WŁ| D
```

Warianty:

- **Uruchamianie w tle**: przy starcie sesji AA w trybie `dex` z włączonym `dex_auto_start` sesja jest zapewniana (gałąź `D`); wynik błędu trafia do karty statusu (bez dźwięku — to samochód).
- **Utrata DeX w locie** (np. OTA usunęła DeX): sesja `ERROR(DexUnsupported)`, ekran auta automatycznie wraca do siatki aplikacji + banner §7.
- **Przerwana sesja** (telefon wylogowany/Shizuku zgasł): tożsame z `NoShizuku`.

## 7. Ekran auta w trybie DeX

- **Powierzchnia**: pełny, full-bleed stream DeX (scrcpy/MediaCodec) zamiast siatki aplikacji — tak samo, jak `MirrorScreen` robi to dziś dla lustra.
- **Nawigacja AnyAuto** (istniejący pionowy pasek; domyślnie lewa krawędź): przy wejściu do aktywnej sesji DeX pasek jest **automatycznie ukrywany** (stream DeX dostaje pełną szerokość, bez rezerwowanych 72 dp) — ukrycie jest jednorazowe na wejście, bez zapisu do prefa `navBar`; ręczne pokazanie przyciskiem Android Auto (`Mirror.toggleNav()`) w tej samej sesji działa i nie jest przy kolejnych syncach chowane, przycisk `Hide` chowa go z powrotem. Po wyjściu z DeX pasek wraca do stanu z prefa sprzed wejścia (chyba że zmieniono go ręcznie w trakcie DeX). Gdy pasek jest ręcznie pokazany, rysuje 5 ikon (`Back`, `Apps`, `Keyboard`, `Close`, `Hide`) — geometria paska jest stała między trybami, pozycje ikon nie przeskakują (rozstrzygnięcie §14, pkt 2). W trybie DeX znaczenie przycisków:
  | Przycisk | Znaczenie w trybie DeX |
  |---|---|
  | `Back` | `KEYCODE_BACK` na displayu DeX |
  | `Apps` | `KEYCODE_HOME` na displayu DeX → launcher DeX |
  | `Keyboard` | nieaktywne (no-op) — IME należy do displaya DeX (pokazuje się w streamie przy polu z focus) |
  | `Close` | wyjście z trybu DeX: `mode=apps` + stop sesji DeX + relayout |
  | `Hide` | ukrycie paska (jak w trybie apps) |
  **Zmiana trybu (DEX ⇄ APPS) tylko z telefonu** (ekran Ustawień) — na nawigacji auta nie ma przełącznika `Mode` (decyzja zespołu); `Close` w trybie DeX to akcja zamykania, nie przełącznik trybu (§14, pkt 2).
- **Banner sesji**: gdy `mode == DEX`, ale sesja `!= ACTIVE` (np. po restarcie): wąski pasek na górze powierzchni, `surfaceContainerHigh`, tekst `DeX off — start it from the phone` + text button `Start`. Wysokość 56 dp, tap ≥ 48 dp.
- Stany interakcji elementów nawigacji: `hover`/`pressed` = state layer `primary` @ 8%/12%, `focus` = ring 4 dp.

## 8. Kompatybilność layoutów

| Cel | Zasady |
|---|---|
| **Ekran auta** (wąska kolumna, odległość oglądania) | jedna kolumna, brak layoutów side-by-side; min. target **56 dp** (nawigacja), 48 dp (pozostałe); typografia minimum `titleMedium` (16/24) dla tekstu interaktywnego, statusy `labelLarge`; kolory z §9 — wysokie kontrasty; brak treści zależnej od koloru |
| **Telefon** (ustawienia + podgląd) | standard M3: grid 4 dp, padding ekranu 16 dp, min. target **48 dp**, typografia wg §9; podgląd DeX skaluje stream do kształtu ostatniego auta (`car_w`/`car_h`) z zachowaniem proporcji (letterbox `surface`) |
| **Foldable/tablet** (telefon) | sekcje ustawień w jednej kolumnie, maksymalna szerokość treści 640 dp, wyśrodkowana |
| **Dark theme** | role kolorów §9 (brak hexów w komponentach) — motyw dark generowany z tych samych ról |
| **Dynamic color (Material You)** | opcjonalny seed z `#2E74F2` (kolor aplikacji) dla Android < 13 i fallbacku; na 12+ standardowe dynamic color |

## 9. Tokeny Material 3

Użycie ról M3 przez `Ui.java` (aliasy `primary`/`surface`/`error` itd. nad systemowymi kolorami
Material You na API 31+, stałe hex fallbacki na API 30–31 — patrz tabela poniżej), bez wartości ad-hoc
poza `Ui.java`.

**Kolor — role używane w tym ekranie:**

| Rola | Zastosowanie |
|---|---|
| `primary`, `onPrimary` | przyciski filled, akcenty aktywnego stanu, `ic_car` w `ACTIVE` |
| `primaryContainer` | podświetlenie wybranego wiersza opcji (tło) |
| `secondaryContainer`, `onSecondaryContainer` | zaznaczony segment trybu |
| `surface`, `surfaceVariant`, `surfaceContainerHigh` | tła ekranu, kart, banneru auta |
| `onSurface`, `onSurfaceVariant` | tytuły/wartości, opisy pomocnicze |
| `outline`, `outlineVariant` | obramowania, separatory, disabled segmentu |
| `error`, `errorContainer`, `onErrorContainer` | karty błędów |

**Hex fallbacki (`Ui.java`, API < 31 / noc):** akcent dzień `#1F5FBF`, noc `#ADC6FF`;
`onAccent` dzień `#FFFFFF`, noc `#002F67`; `primaryContainer` dzień `#D8E3FF`, noc `#274A80`;
`error` dzień `#BA1A1A`, noc `#FFB4AB`; `errorContainer` dzień `#F9DEDC`, noc `#601410`;
`surface` dzień `#EEF0F6`, noc `#1E2024`; `outline` dzień `#C5C6CC`, noc `#44474F`.
Pasek auta: tło `#16171A`, tryb słońca `#F2F2F2` (tekst `#000000` / `#333333`).
| State layer: `primary` @ 8% (hover) / 12% (pressed) / 10% (selected); focus ring: `primary` @ 40%, 4 dp |

**Typografia (skala M3):**

| Token | Rozmiar/interlinia | Gdzie |
|---|---|---|
| `titleLarge` 22/28 | nagłówek ekranu `Settings` |
| `titleMedium` 16/24 | tytuły sekcji (`Display mode`, `DeX session`, …), statusy na aucie |
| `bodyLarge` 16/24 | wartości opcji, body kart |
| `bodyMedium` 14/20 | opisy („Requires Samsung DeX", assist text) |
| `labelLarge` 14/20 | wiersze opcji, tekst statusu sesji, przyciski |
| `labelMedium` 12/16 | metryki (np. `1280 × 800`, `240 dpi`) |

**Kształt:** karty sekcji 12 dp (`shape.medium`), segmenty 8 dp, przyciski full (pill), banner auta 8 dp.
**Elevacja:** domyślnie 0 (płaszczyzny rozróżniane kolorem); nawigacja auta `level 3` (6 dp) nad streamem.
**Odstępy:** grid 4 dp; wiersz opcji min. 56 dp (48 na telefonie); sekcje oddzielone 24 dp; listy 16 dp wewnątrz kart.

## 10. Stany interakcji — konspekt na komponent

| Komponent | enabled | disabled/unsupported | loading | focus | error |
|---|---|---|---|---|---|
| Segment trybu | pełna paleta ról | wyblakły + opis | — (oba disabled przy `STARTING`) | ring 4 dp | — |
| Wiersz opcji (Resolution/DPI) | tap otwiera menu | wyblakły (gdy sesja `STARTING`) | — | ring 4 dp | — (błędy walidacji w polach custom) |
| Pola custom W/H | normalne | — | — | ring 4 dp | `error` pod polem, zapis zablokowany |
| Switch auto-start | normalny | — | — | ring 4 dp | — |
| Karta sesji | tekst/ikona wg §5 | — | spinner + `Starting DeX…` | ring na działaniu | kontener `errorContainer` + akcja |
| Nawigacja auta | state layers | — | — | ring 4 dp | — |
| Banner `DeX off` | `Start` filled | — | spinner po `Start` | ring 4 dp | — |

Pusty stan ekranu ustawień nie istnieje (sekcje są statyczne); jedyny „pusty" stan = `DeX off` w karcie sesji.

## 11. Dostępność (WCAG 2.1 AA)

- Kontrast: tekst do tła ≥ 4.5:1 (`onSurface`/`surface`, `onErrorContainer`/`errorContainer`), elementy graficzne/UI ≥ 3:1 (`outline`, ikony).
- Targety ≥ 48 dp (telefon) / 56 dp (auto) — łącznie z `Switch` i segmentami.
- Stan sesji niesiony **tekstem + ikoną** (nigdy samym kolorem); zmiany stanu ogłaszane przez `LiveRegion` (np. „Starting DeX", „DeX running").
- `SegmentedSingleChoiceButton`: `contentDescription` = „Display mode, current: Apps / Samsung DeX"; przełącznik klawiatura + pointer w kolejności wizualnej, widoczny ring focus.
- Ikony dekoracyjne `aria-hidden` (statusy mają tekst).
- Animacje (otwieranie panelu, spinner) honorują `reduceMotion`; spinner startu ma tekstowy odpowiednik.
- Skalowanie tekstu do 200% bez utraty treści (layout nie ma stałych wysokości na wiersze tekstu).

## 12. Struktura komponentów View (wdrożenie — nie Compose)

Status wdrożenia: UI jest czystym **View** (`setContentView`, bez Compose i bez AAR Material 3).
Poniższa struktura jest odwzorowaniem wdrożonych klas; Compose nie jest używany.

```
SettingsActivity (hub + 8 kategorii)
├── SettingsScreens.refreshDex()            // Display mode, DeX session, display, snap, input
├── SettingsDexChoices                      // dialogi: resolution / DPI / auto-scale / quality
├── SettingsRows                            // switchRow / optionRow / card / segment (View)
├── Ui                                      // tokeny M3 (role + hex fallbacki), przyciski, typografia
├── MainActivity                            // home, karty statusu
└── PreviewActivity                         // podgląd (ramka "car", 1/8 marginesu na pasek)
Car: AnyAutoService -> AnySession -> MirrorScreen (SurfaceContainer) / AppsScreen (GridTemplate)
     Mirror -> Compositor (GL) + Touch + MirrorSync
```


Tokeny hex (fallbacki `Ui`, Android 10/11; na 12+ kolory systemowe M3):

| Token | Hex | Użycie |
|---|---|---|
| primary | `#1F5FBF` (dzień) / `#ADC6FF` (noc) | focus ring 2 dp, akcenty |
| onSurface | `#1C1B1F` | tekst główny |
| surface | `#EEF0F6` (dzień) / `#1E2024` (noc) | tła kart / pasek |
| disabled bg | 38 % alpha powierzchni | tła przycisków disabled |
| NAV_BG | `#16171A` | pasek nawigacji DeX |
| dim (pasek) | `0x99FFFFFF` | przygaszony przycisk (~6,3:1) |
| press (Keyboard w DeX) | `0x99FFFFFF` | highlight naciśnięcia |
| taskbar | `#CC101418` | pasek zadań DeX (48 dp) |

Typografia: `Ui.headline` (20 sp medium) / `Ui.bodyLarge` (16 sp) / `Ui.label` (14 sp medium).
Pasek zadań DeX (`Compositor.taskbar`): miniatura 48 dp + nazwa + Close, tylko gdy DeX ACTIVE;
Resume: hint na overlay IDLE (`car_resume_hint`), tap otwiera ostatnią aplikację.
Model stanów wdrożony: `DexSession` (OFF / STARTING / ACTIVE / ERROR z powodami w `DexLabels`),
`Prefs.displayMode` (apps / dex), `Mirror` (sesja auta). Brak `StateFlow` — stan sesji jest
efemeryczny, per proces, ogłaszany listenerami `DexSession`.
Zdarzenia: `SelectMode(mode)`, `SelectResolution(preset|custom)`, `SelectDpi(v)`, `ToggleAutoStart(b)`, `RetrySession()`, `OpenShizuku()`, `StartFromCar()`.

## 13. Rozstrzygnięte pytania

- **Domyślne DPI = 240** — potwierdzone (decyzja Qba, 2026-12-01).
- **Zmiana trybu: tylko z telefonu** — brak przełącznika `Mode` na nawigacji auta (decyzja Qba, 2026-12-01).

## 14. Rozstrzygnięte pytania (dalsze)

1. **Akcja w błędzie `DexUnsupported`** — wariant B: brak przycisku, tylko podpowiedź tekstowa „Enable DeX in phone Settings (General management → Advanced features → Samsung DeX)" (decyzja Qba, 2026-12-01).
2. **Nawigacja auta w trybie DeX — spójność spec vs implementacja (PRIV-21)** — implementacja na mainie (`Mirror.navTap()`, `Compositor.NAV_ICONS`) zostaje jako źródło prawdy, bez zmian kodu (Android Designer, 2026-12-02):
   - `Apps` → `KEYCODE_HOME` (launcher DeX): **zostaje** — skrót do „domu" DeX; pasek zachowuje stałą geometrię 5 slotów między trybami.
   - `Close` → wyjście z trybu DeX (`mode=apps` + `DexSession.stop()`): **zostaje** — jedyna droga powrotu do siatki aplikacji z ekranu auta bez sięgania po telefon; to akcja zamykania, nie przełącznik `Mode`, więc §13 (brak przełącznika trybu na nawigacji auta) zostaje zachowane.
   - `Keyboard` = no-op w trybie DeX: **akceptowalne bez wizualnego „disabled"** — IME jest po stronie displaya DeX i widoczne w streamie; stała geometria paska ważniejsza niż wprowadzanie pierwszego stanu disabled do tego paska.
   - Etykiety pod ikonami (`NAV_LABELS`): **bez zmian** — w trybie DeX `Apps` wskazuje launcher DeX (tam „mieszkają" aplikacje DeX), a `Close` zamyka otwarty tryb; obie etykiety pozostają prawdziwe bez per-trybowych wariantów.
3. **Klawiatura telefonu → display DeX (wniosek Qba, 2026-12-02)** — „klawiatura w telefonie ma emulować klawiaturę USB (lub inny lepszy sposób)", aby tekst z telefonu był widoczny na ekranie DeX. Rozstrzygnięcie (Android Designer, 2026-12-02):
   - **Mechanizm: iniekcja zdarzeń klawiszy do displaya DeX** — nie dosłowna emulacja USB HID: desktop DeX jest lokalny dla telefonu (wirtualny display tego samego SoC), więc USB HID z portu telefonu celowałoby w zewnętrzny host, a nie w InputManager własnego telefonu. Istniejąca ścieżka `IDisplayService.keyChar(int)` + `DisplayService.inputTarget()` daje dokładnie semantykę „klawiatury USB podpiętej do DeX": znaki lądują w polu z focus na DeX.
   - **Powierzchnia: pole „Type into DeX" na karcie „DeX session"** (§5, telefon), widoczne tylko gdy sesja `ACTIVE`; forwardowanie na żywo znak po znaku, tekst widoczny lokalnie w polu jako feedback (bez automatycznego czyszczenia).
   - **Bez zmian** w pasku nawigacji auta: `Keyboard` w trybie DeX pozostaje no-op (§14, pkt 2) — ten wniosek dotyczy wejścia po stronie telefonu.
