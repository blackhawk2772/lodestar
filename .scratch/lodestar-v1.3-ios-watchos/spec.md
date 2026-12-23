# Technical Specification: Lodestar v1.3 — Native iOS & Standalone watchOS Apps (Swift/SwiftUI)

**Status:** ready-for-agent

## Problem Statement

Outdoor friend groups are rarely single-platform — a typical bike ride or hike mixes Android and iPhone/Apple Watch users. Without native iOS and watchOS clients, iPhone and Apple Watch companions cannot join an **Excursion** or use Lodestar's compass-first UX with reliable background GPS and magnetometer fusion.

## Solution

Add a native Swift/SwiftUI `apple/` workspace mirroring the proven Kotlin architecture: a pure-Swift `LodestarShared` Swift Package (protocol models, Crockford Base32 validation, geospatial bearing/distance/elevation math, hybrid heading fusion, staleness, adaptive cadence, and stateless `URLSession` HTTP Sync loop against `POST /v1/excursions/{id}/sync`), powering both an **iOS app** at full Android v1.0 parity and a **standalone watchOS app** at Wear OS v1.1 parity. Pure-Swift logic is unit-tested on Linux in standard CI, while Xcode iOS and watchOS builds are verified via path-filtered `macos-latest` CI jobs.

## User Stories

1. As an iPhone **Participant**, I want to install Lodestar on iOS, pick a persisted display name, and create or join an **Excursion** via a 6-character Crockford Base32 join code in under 15 seconds with zero account signup, so that mixed Android/iOS friend groups can ride and hike together seamlessly.
2. As an iPhone **Participant**, I want a multi-marker compass ring showing all active **Targets** around me with one-tap focus-lock onto a single **Target** (large arrow, distance, elevation delta, and staleness age), so that I have full parity with the Android phone experience.
3. As an iPhone **Participant** riding a bike or hiking with my phone locked in my pocket, I want background location updates (`CLLocationManager`) and adaptive HTTP sync cadence (3–5s moving, 15–30s stationary/backgrounded, 60s low-power mode) to keep my **Position** fresh without waking cellular radios on a keepalive timer, so that my battery lasts all day.
4. As an iPhone **Participant**, I want hybrid heading (true-north `CLHeading` blended with GPS course-over-ground above walking speed, plus calibration prompt on low heading accuracy), so that my compass arrow stays steady near metal bike frames.
5. As an iPhone **Participant**, I want to view the **Participant** roster, toggle **Pause Sharing** (enforcing strict **Reciprocity** by immediately hiding other **Targets** until I resume), and **Leave Excursion** cleanly, so that I control my visibility at all times.
6. As an iPhone **Host**, I want full **Host** moderation controls — copy/share join code with haptic/toast feedback, rotate join code, extend **Excursion** duration, and *End Excursion for Everyone* behind an explicit confirmation dialog — so that iPhone users can host **Excursions** just like Android users.
7. As an iPhone **Participant** riding through a cellular dead zone, I want my compass to preserve last-known **Positions** with staleness ages and trigger an immediate sync as soon as `NWPathMonitor` detects signal return (with jittered exponential backoff on transient failures), so that dead zones never disrupt the outing.
8. As an iPhone **Participant**, I want my theme preference (System / Light / Dark) persisted locally via `UserDefaults`, so that the app respects my display preference across launches.
9. As an Apple Watch **Participant**, I want a standalone watchOS app that joins or creates an **Excursion** directly on the wrist (persisting my display name) without requiring the iPhone app to be open, so that I can run or hike phone-free with an LTE Apple Watch.
10. As an Apple Watch **Participant**, I want the same minimal 2-screen watch UX as Wear OS: Screen 1 focus-locked compass targeting a maximum of 1 **Target** at a time (arrow, distance, elevation delta, staleness) and Screen 2 scrollable **Participant** list (name, distance, staleness age, read-only join code when **Host**, tap to focus) with **Pause Sharing** and **Leave Excursion**, so that wrist interactions stay fast and legible.
11. As an Apple Watch **Participant** already tracking my workout in Apple Fitness / Workout or Strava, I want Lodestar watchOS to run without starting a conflicting built-in workout session, so that my native Apple Watch fitness tracking continues uninterrupted.
12. As any iOS or watchOS **Participant** whose **Excursion** is ended by the **Host** or expires (`404`), I want the app to stop polling cleanly and inform me that the **Excursion** ended, so that I can start or join a new one.

## Implementation Decisions

- **Workspace & Module Split (`apple/`):**
  - **`LodestarShared` (Swift Package, zero third-party dependencies):** Mirrors `:shared` one-to-one using only Swift Standard Library and `Foundation` (`URLSession`, `Codable`):
    - Crockford Base32 join-code normalization/formatting and display-name validation.
    - Compact typed JSON models for Create, Join, Sync (`v: 1`, `since_revision`, `unchanged`), Leave, Rotate Code, Extend, and End, with redacted debug descriptions so coordinates and `session_token` are never logged.
    - Great-circle bearing, distance, elevation delta, hybrid heading fusion, position staleness, adaptive GPS cadence controller, and stateless HTTP Sync loop with jittered exponential backoff and `404` termination.
  - **iOS App (SwiftUI, iOS 17+):** Full parity with Android v1.0 (onboarding, multi-marker compass ring + focus-lock, roster sheet, reciprocal Pause/Resume, Leave, Host controls with confirm-before-End, theme persistence in `UserDefaults`, `CLLocationManager` background location updates, `CLHeading` true-north heading, `NWPathMonitor` dead-zone recovery).
  - **Standalone watchOS App (SwiftUI, watchOS 10+):** Full parity with Wear OS v1.1 (standalone on-watch Join/Create, persisted display name, 2-screen focus-locked single-**Target** compass + scrollable **Participant** list with read-only Join Code when **Host**, Pause Sharing, Leave; zero Host moderation and zero built-in Activity Recording).
- **Supply-Chain & Zero-PII Discipline:**
  - Zero third-party Swift packages required for v1.3 (pure Apple SDKs + Swift Standard Library).
  - Never persist coordinates or GPS trails to disk or logs; never log `session_token` or coordinates.
- **CI Strategy:**
  - Run `swift test` for `LodestarShared` on `ubuntu-latest` in GitHub Actions (fast, zero macOS runner cost).
  - Gate Xcode iOS and watchOS simulator builds/tests on `macos-latest` with path filtering so macOS runners only trigger when `apple/` files change.

## Testing Decisions

- **Preferred Seams (Highest Seam Possible):**
  - **`LodestarShared` Swift Package Seam (Linux + macOS):** Test all protocol serialization/redaction, Crockford Base32 normalization, geospatial bearing/distance/elevation math, hybrid heading, adaptive cadence, staleness, and HTTP Sync loop (`unchanged`, reciprocity pause/resume, `404` exit, backoff) via `swift test` against an injected fake HTTP transport and fake clock.
  - **iOS & watchOS State Controller Seam:** Test observable app state transitions (onboarding validation, multi-marker vs. focus-lock selection, Host moderation confirmations, watch 2-screen target focus, reciprocal Pause hiding **Targets**, Leave cleanup, and `404` handling) via unit tests with fake location, heading, and network providers — never asserting private SwiftUI view internals.
  - **CI Build Seam:** Verify `swift test` on `ubuntu-latest` and `xcodebuild build-for-testing` (iOS + watchOS simulator targets) on path-filtered `macos-latest`.
- **Prior Art:** Directly mirrors the `:shared` and `:app`/`:wear` test architecture and test vectors so mathematical and protocol behavior is identical across Kotlin and Swift.

## Out of Scope

- WatchConnectivity phone-to-watch handoff or linked secondary read-only watch sessions (deferred to a future follow-up).
- Built-in `HKWorkoutSession` Activity Recording on watchOS (watchOS multitasks natively with Apple Workout and third-party fitness apps).
- Host moderation controls on watchOS.
- App Store / TestFlight paid distribution automation and signing secrets in-repo (signing remains environment-driven, matching Android v1.0 Ticket 10).
- Map view, accounts, persistent friend lists, or E2EE (v2).

## Further Notes

- Aligned with [ADR 0001](../../docs/adr/0001-ephemeral-location-storage.md), [ADR 0003](../../docs/adr/0003-zero-pii-data-minimization.md), and [ADR 0004](../../docs/adr/0004-cross-platform-watch-sync-and-scope.md).
- Zero backend changes required; all endpoints are already live on `main`.
