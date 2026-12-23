# Technical Specification: Lodestar v1.1 — Standalone Wear OS Watch App

**Status:** ready-for-agent

## Problem Statement

Cyclists, trail runners, and hikers often leave their phone in a jersey pocket or backpack — or go on phone-free runs with an LTE Wear OS smartwatch. Pulling out and unlocking a phone at every trail fork slows the group down and exposes the phone to weather. They need a standalone Wear OS compass app that joins or starts an **Excursion** directly from the wrist, points toward a chosen **Target** at a glance, and keeps working cleanly alongside native Wear OS fitness apps without requiring a tethered Lodestar phone app.

## Solution

Add a standalone `:wear` Wear OS application module to the existing Android Gradle project, reusing the `:shared` Kotlin module directly for the HTTPS sync loop (`POST /v1/excursions/{id}/sync`), Crockford Base32 join-code normalization, geospatial bearing/distance/elevation math, hybrid heading fusion, position staleness, and adaptive GPS cadence. The watch app ships as a focused 2-screen experience (focus-locked single-**Target** compass + scrollable **Participant** list with Pause Sharing and Leave) backed by a Location Foreground Service, with zero dependency on the Android phone app and zero built-in Activity Recording.

## User Stories

1. As a **Participant** wearing a Wear OS smartwatch, I want to open Lodestar on my watch without installing or opening the phone app, so that I can use it completely standalone on phone-free runs or rides.
2. As a **Participant**, I want my chosen display name to persist across app launches on my watch, so that I do not have to re-type it at every trailhead.
3. As a **Participant**, I want to join an active **Excursion** by entering a 6-character Crockford Base32 join code directly on my watch (handling lowercase, hyphens, and ambiguous characters like `O`/`I`/`L` automatically), so that I can join a group in seconds.
4. As a **Participant** starting a phone-free group outing, I want to tap Create on my watch to start a new **Excursion** as **Host** and read the 6-character join code off my wrist to friends, so that a group can start without anyone pulling out a phone.
5. As a **Participant** on a trail or bike ride, I want Screen 1 of my watch app to show a large, high-contrast directional arrow locked onto a single **Target**, along with distance, elevation delta, and staleness age, so that I can orient myself in one glance on a small round display.
6. As a **Participant** riding a bike with magnetic interference near the bars, I want my watch compass to blend true-north magnetometer heading with GPS course-over-ground above walking speed and prompt me if magnetometer accuracy drops, so that the arrow stays steady while moving.
7. As a **Participant** in a multi-person **Excursion**, I want to swipe or tap to Screen 2 to view a scrollable list of all other **Participants** (with their display name, distance, staleness age, and **Host** indicator) and tap any **Participant** to lock my compass onto them, so that I can switch **Targets** effortlessly with sweaty or gloved fingers.
8. As a **Host** on a Wear OS watch, I want to see the current 6-character join code on the **Participant** list screen (read-only), so that latecomers can join without cluttering the watch UI with moderation buttons.
9. As a **Participant** taking a break or stepping away from the group, I want a **Pause Sharing** toggle on Screen 2 that immediately stops sending my **Position** and hides other **Targets** until I resume, so that strict **Reciprocity** is preserved.
10. As a **Participant** finishing my outing, I want a **Leave Excursion** action on Screen 2 that notifies the backend, stops GPS and sync immediately, and returns me to the onboarding screen, so that my watch stops draining battery.
11. As a **Participant** running through a cellular dead zone, I want my watch to keep showing my focused **Target**'s last-known **Position** with an aging staleness indicator and automatically resume syncing as soon as connectivity returns, so that temporary drops never kick me out.
12. As a **Participant** whose **Excursion** was ended by the **Host** or expired on the server, I want the watch to stop polling cleanly on `404` and notify me that the **Excursion** ended, so that I am not left staring at stale data.
13. As a **Participant** already tracking my workout in Strava, Samsung Health, or Google Fit on my Wear OS watch, I want Lodestar to run cleanly alongside my fitness app without starting a duplicate workout session, so that my workout metrics are not conflicted or duplicated.
14. As a **Participant** glancing at my wrist with the watch dimmed, I want the active **Excursion** to stay alive via a Wear OS Location Foreground Service and show a battery-friendly ambient/low-power view when dimmed, so that my **Position** stays current without burning the OLED screen.

## Implementation Decisions

- **Gradle Module & Reuse:**
  - Add `:wear` to the existing Android Gradle workspace, depending directly on `:shared` (zero duplication of HTTP sync, JSON protocol, geospatial math, hybrid heading, staleness, or adaptive cadence).
  - Use official AndroidX Wear Compose libraries (`androidx.wear.compose` / Material for Wear OS) and standard Android platform location/sensor APIs — strictly mainstream dependencies matching the project's supply-chain policy.
  - Zero Google Play Services Wearable (`play-services-wearable`) dependency in `:app` or `:wear` (Bluetooth phone handoff is explicitly deferred to a future release alongside linked watch sessions).
- **Standalone Identity & Onboarding:**
  - Persist `display_name` locally in standard `SharedPreferences` (zero PII sent to or stored by the server beyond the ephemeral **Excursion** session).
  - Support both **Join** (via compact Crockford Base32 input using `:shared`'s join-code validator) and **Create** (calling the existing Create **Excursion** endpoint).
  - Enforce 1 device = 1 **Participant** and zero backend changes; reuse the exact same `POST /v1/excursions/{id}/sync` contract.
- **2-Screen Watch UX:**
  - **Screen 1 — Focus-Locked Compass:** Displays a maximum of 1 focused **Target** at a time (directional arrow, **Target** name, distance, elevation delta, staleness badge, calibration hint when magnetometer accuracy is low, and paused banner when sharing is paused). Automatically focuses the nearest active **Target** when none is selected yet.
  - **Screen 2 — Participant List & Controls:** Scrollable Wear Compose list showing all other **Participants** (name, distance, staleness age, focused indicator), a read-only 6-character join code banner when the watch is **Host**, a **Pause Sharing** / **Resume Sharing** toggle, and a **Leave Excursion** button.
  - **No Host moderation controls** (`rotate-code`, `extend`, `end`) and **no built-in Activity Recording**.
- **Foreground Service, Sensors & Ambient Survival:**
  - Run a Wear OS Location Foreground Service (`foregroundServiceType="location"`) owning the GPS listener and `:shared`'s `ExcursionSyncLoop` so screen-off and backgrounded states stay active without `ACCESS_BACKGROUND_LOCATION`.
  - Reuse `:shared`'s adaptive cadence (3–5s moving, 15–30s stationary/backgrounded, 60s low-battery) and trigger immediate sync on network recovery (`ConnectivityManager.NetworkCallback`) and pause/resume toggles.
  - Support Wear OS ambient/always-on display mode with a simplified low-bit/low-power compass readout while an **Excursion** is active.
- **Containerized Build & CI:**
  - Extend the existing rootless Android builder container and GitHub Actions Android job to run `:wear:testDebugUnitTest`, `:wear:lintDebug`, and `:wear:assembleDebug` alongside `:shared` and `:app`.

## Testing Decisions

- **Preferred Seams (Highest Seam Possible):**
  - **`:shared` Seam (existing):** All protocol, sync loop, adaptive cadence, hybrid heading, bearing/distance, and staleness behavior continues to be tested in `:shared` JVM unit tests against a fake HTTP transport and injectable clock.
  - **`:wear` ViewModel / Controller Seam (new):** Test watch-specific state transitions (Join/Create validation, automatic initial **Target** selection, switching focused **Target** from the **Participant** list, displaying read-only Join Code only when **Host**, reciprocal Pause/Resume hiding **Targets**, Leave cleanup, `404` *Excursion ended* termination, and ambient-mode state projection) via JVM unit tests in `:wear` using fake location/sensor/network feeds — never asserting internal Compose layout nodes or private helper fields.
  - **Build & Lint Seam:** Validate `:wear:testDebugUnitTest`, `:wear:lintDebug`, and `:wear:assembleDebug` in CI and the rootless Android builder container.
- **Prior Art:** Follow the exact unit-test and fake-transport patterns established in `:shared` and `:app`.

## Out of Scope

- Bluetooth / Wear Data Layer phone-to-watch handoff (deferred to a future follow-up alongside linked watch sessions).
- Linked secondary read-only watch sessions sharing a phone's **Participant** identity.
- Host moderation controls (`rotate-code`, `extend`, `end`) on the watch.
- Built-in Activity Recording / `ExerciseClient` workouts on Wear OS (Wear OS multitasks natively with third-party fitness apps).
- Multi-marker compass ring on the watch (strictly 1 focused **Target** at a time for small-screen legibility).

## Further Notes

- Aligned with [ADR 0001](../../docs/adr/0001-ephemeral-location-storage.md), [ADR 0002](../../docs/adr/0002-standalone-native-kotlin-clients.md), [ADR 0003](../../docs/adr/0003-zero-pii-data-minimization.md), and [ADR 0004](../../docs/adr/0004-cross-platform-watch-sync-and-scope.md).
- Real-world outdoor field testing is deferred until after v1.2 so Android phone, Wear OS, Garmin Connect IQ, and Zepp OS are tested together in one outdoor session.
