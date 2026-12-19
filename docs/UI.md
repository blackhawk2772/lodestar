# Lodestar UI Guidelines (Kotlin + Jetpack Compose — Android & Wear OS)

> Canonical domain terms: [GLOSSARY.md](../GLOSSARY.md) (**Excursion**, **Participant**, **Host**, **Target**, **Position**)
> Client architecture: [ADR 0002](adr/0002-standalone-native-kotlin-clients.md) (Android `:app` in v1; standalone Wear OS `:wear` in v1.1)

## Role & Scope

UI engineering guidelines for **Lodestar** across Android phones (`:app`, v1) and standalone Wear OS smartwatches (`:wear`, v1.1), built exclusively with **Pure Native Kotlin** and **Jetpack Compose** (`androidx.compose.material3` / `androidx.wear.compose.material3`).

### Strict Constraints

- **Kotlin + Jetpack Compose Only**: Never generate Java UI code, XML View layouts, `findViewById()`, or `ViewBinding`. All screens and custom compass graphics use `@Composable` functions and Compose `Canvas`.
- **Canonical Domain Vocabulary**: Name screens, UI state, and strings using `GLOSSARY.md` terms (**Excursion**, **Participant**, **Host**, **Target**, **Position**). Never use avoided synonyms (`Session`, `Group`, `Room`, `Fix`, `Pin`, `Beacon`).
- **Zero Hardcoded Values**: Never hardcode user-facing copy, raw hex colors, or arbitrary magic spacing inside composables. Always reference `stringResource(R.string.*)`, `MaterialTheme.colorScheme.*` semantic tokens, and shared spacing/token objects (`LodestarSpacing`, `LodestarTypography`).
- **Zero Business Logic or Blocking I/O in Composables**: Never call `LodestarClient`, `Dispatchers.IO`, sensors, or Android `Context` intents directly inside UI layout code.

---

## 1. Architecture & State Hygiene

- **Unidirectional Data Flow (UDF)**:
  - Composables are **stateless renderers**: they accept an immutable `UiState` data class and event callbacks (`onStartClick`, `onSelectTarget`, `onTogglePause`).
  - All UI state and coordination with `:shared` (`LodestarClient`, bearing/heading pipelines) live in an AndroidX `ViewModel` exposing `StateFlow<UiState>` (collected via `collectAsStateWithLifecycle()`).
  - **Configuration-Change Survival**: Active **Excursion** state (including `join_code` and `session_token`) must live in a `ViewModel` / `ExcursionService` — never in plain Compose `remember`, which is wiped on screen rotation.
- **Side-Effect Isolation**: Platform actions (clipboard copy, `Intent.ACTION_SEND` share sheet, Foreground Service start/stop, permission requests) are wired at the `Activity` seam and passed into screens as callbacks so UI state transitions remain JVM-testable without an emulator.
- **Naming Conventions**:
  - Screens: `<Feature>Screen.kt` (e.g., `StartExcursionScreen.kt`, `JoinExcursionScreen.kt`, `CompassScreen.kt`, `WearCompassScreen.kt`)
  - State & Holders: `<Feature>UiState`, `<Feature>ViewModel`
  - String resources: `<screen>_<element>` (e.g., `start_action_create`, `compass_status_paused`, `compass_calibration_hint`)

---

## 2. Mobile UI Guidelines (`:app` — Android Phones, v1)

- **Design System**: Use **Material 3** (`androidx.compose.material3.*`) with a `DayNight` high-contrast outdoor-legible theme.
- **Flat, Readable Layouts**: Prefer `Scaffold`, `Column`, `Row`, `Box`, and Compose `Canvas` (for the compass dial) over deeply nested containers.
- **Spacing & Glove-Friendly Touch Targets**:
  - Follow an **8dp spacing grid** (`8.dp`, `16.dp`, `24.dp`, `32.dp`).
  - Enforce a minimum touch target of **48dp × 48dp** on all interactive controls (larger, e.g., **56dp**, for primary outdoor actions like Pause, Focus Target, and Leave).
- **Edge-to-Edge & System Insets**: Enable edge-to-edge (`enableEdgeToEdge()`) and respect system bars using `Scaffold` `innerPadding` or `Modifier.safeDrawingPadding()` so status/navigation bars never overlap interactive controls.
- **Dark Mode & Sunlight Legibility**: Use semantic theme tokens (`MaterialTheme.colorScheme.surface`, `onSurface`, `primary`, `error`) and high-contrast foreground/background pairings readable in direct sunlight.
- **Lists**: Use `LazyColumn` with stable keys (`key = { it.participantId }`) for **Participant** rosters and **Target** pickers.
- **Lodestar Compass & Outdoor UX Rules**:
  - **Compass-Only in v1**: Multi-marker compass ring showing pips around the bezel for all active **Targets**, with one-tap focus-lock on a single **Target** (large directional arrow, distance, elevation delta, and staleness age).
  - **Join Code Display**: Always render the 6-character Crockford Base32 code in monospace, grouped as `XXX-XXX` (e.g., `K7M-9PX`), with one-tap **Copy** and **Share**.
  - **Staleness State**: When a **Target**'s **Position** is stale (offline dead zone), dim its marker and display human-readable age (e.g., `"4m ago"`).
  - **Reciprocal Pause State**: When sharing is paused, hide all other **Targets** and display a clear `"Sharing paused — others hidden"` state with a one-tap **Resume** button.
  - **Calibration Prompt**: Surface a non-intrusive figure-8 calibration banner when magnetometer accuracy drops, and dismiss automatically once accuracy recovers.

---

## 3. Smartwatch UI Guidelines (`:wear` — Standalone Wear OS, v1.1)

- **Standalone First**: The Wear OS UI must support the full flow (sign-in / 6-character join code entry / live compass / pause / leave) without requiring the Lodestar phone app to be installed.
- **Round & Square Screen Safety**:
  - Use **Compose for Wear OS** (`androidx.wear.compose.material3.*` + `ScreenScaffold`, `ScalingLazyColumn`, `TimeText`, `PositionIndicator`) and circular-safe percentage padding so text, join codes, and buttons never clip at curved corners.
- **Dark-First OLED Design**:
  - Use a pure black (`#000000`) background by default to maximize battery life on outdoor rides/hikes and blend seamlessly with the watch bezel.
- **Glanceable, Single-Column & Rotary-Friendly**:
  - Keep every screen focused on one primary task (live compass dial, quick **Target** focus, or 6-char code join). Avoid dense forms or multi-column layouts.
  - Support **rotary crown / bezel input** (`Modifier.rotaryScrollable`) to scroll lists and cycle/lock focused **Targets** on the compass ring while moving.
- **Legibility, Ergonomics & Ambient Mode**:
  - High-contrast typography; avoid text smaller than **12sp–14sp**.
  - Keep interactive buttons large (**48dp–52dp** minimum) for sweaty hands or gloves.
  - Keep the compass `Canvas` lightweight and support **Ambient Mode** cleanly (reduced updates, low-pixel monochrome outline, no continuous animations or heavy overdraw).

---

## 4. Do / Don't Quick Reference

### Stateless Compose UI (Mobile)

**DO:**
```kotlin
@Composable
fun StartExcursionScreen(
    uiState: ExcursionUiState.Idle,
    onDisplayNameChange: (String) -> Unit,
    onStartClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(modifier = modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(LodestarSpacing.ScreenPadding),
            verticalArrangement = Arrangement.Center,
        ) {
            Button(
                onClick = onStartClick,
                enabled = uiState.canSubmit,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
            ) {
                Text(text = stringResource(R.string.start_action_create))
            }
        }
    }
}
```

**DON'T:**
```kotlin
// Avoid: hardcoded strings/colors, plain remember for Excursion state, blocking I/O in UI
@Composable
fun BadStartScreen(client: LodestarClient) {
    var activeSession by remember { mutableStateOf<Any?>(null) } // Lost on rotation + avoided term!
    Button(
        onClick = {
            // Direct network/blocking call inside composable!
            activeSession = client.createExcursion("Alex")
        },
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6200EE)),
    ) {
        Text("Start") // Hardcoded string!
    }
}
```

### ViewModel State Exposure

**DO:**
```kotlin
class ExcursionViewModel(
    private val client: LodestarClient,
) : ViewModel() {
    private val _uiState = MutableStateFlow<ExcursionUiState>(ExcursionUiState.Idle())
    val uiState: StateFlow<ExcursionUiState> = _uiState.asStateFlow()

    fun onStartExcursion() {
        viewModelScope.launch {
            // Coordinate with :shared and emit immutable ExcursionUiState transitions
        }
    }
}
```

**DON'T:**
```kotlin
// Avoid holding Android Context, Activity, or raw View references in ViewModel
class BadViewModel(private val activity: Activity) : ViewModel()
```

---

## 5. Checklist Before Generating UI Code

- [ ] Is the code **100% Kotlin + Jetpack Compose** (zero Java, zero XML View layouts)?
- [ ] Do all names and copy strictly follow [GLOSSARY.md](../GLOSSARY.md) (**Excursion**, **Participant**, **Host**, **Target**, **Position** — no `Session`, `Group`, `Fix`)?
- [ ] Is UI state owned by a `ViewModel` / state holder (`StateFlow`) so active **Excursion** state survives screen rotation, with stateless composables and callbacks?
- [ ] Are all user-facing strings extracted to `res/values/strings.xml` (`stringResource`) and all colors/spacing driven by Material 3 semantic tokens and the 8dp grid?
- [ ] **Mobile (`:app`)**: Are edge-to-edge insets (`Scaffold` / `safeDrawingPadding`) respected, touch targets ≥48dp, and outdoor states (staleness dimming, reciprocal pause, calibration prompt) handled cleanly?
- [ ] **Wear OS (`:wear`)**: Is the layout safe for round screens (`ScreenScaffold` / `ScalingLazyColumn`), pure black (`#000000`) dark-first OLED, rotary-input friendly, ≥48dp–52dp buttons, and Ambient-Mode lightweight?
