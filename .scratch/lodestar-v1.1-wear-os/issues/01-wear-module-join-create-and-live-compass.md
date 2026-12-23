# 01: Standalone Wear OS module, Join/Create, and focus-locked compass

**What to build:** Add the standalone `:wear` Wear OS application module reusing `:shared` (HTTP Sync, Crockford Base32 join codes, geospatial math, hybrid heading, staleness, and adaptive GPS cadence) with zero dependency on `:app` or Google Play Services Wearable. Deliver a complete end-to-end tracer bullet on Wear OS: onboarding with a locally persisted display name, on-watch **Join** (6-character Crockford Base32 input) and **Create** (start a new **Excursion** as **Host**), a Wear OS Location Foreground Service owning GPS and the HTTP Sync loop, and Screen 1 — a focus-locked compass targeting a maximum of 1 **Target** at a time (arrow, **Target** name, distance, elevation delta, staleness age, and magnetometer calibration hint). Wire `:wear` unit tests, lint, and debug APK build into the rootless Android builder and CI.

**Blocked by:** `lodestar-v1` 10: Android UX polish, beta readiness, and release signing

**Status:** resolved

- [x] `:wear` module compiles as a standalone Wear OS app depending on `:shared` and official AndroidX Wear Compose libraries (zero `play-services-wearable` dependency in `:app` or `:wear`)
- [x] Display name persists across cold starts via standard Android `SharedPreferences`; user can Join an existing **Excursion** via Crockford Base32 code or Create a new **Excursion** directly on the watch
- [x] Wear OS Location Foreground Service (`foregroundServiceType="location"`) runs GPS and `:shared`'s HTTP Sync loop (`POST /v1/excursions/{id}/sync`) using adaptive cadence without requiring `ACCESS_BACKGROUND_LOCATION`
- [x] Screen 1 renders a focus-locked single-**Target** compass (auto-selecting the nearest active **Target** initially) showing directional arrow (hybrid heading), distance, elevation delta, staleness age, and low-accuracy calibration prompt
- [x] Zero coordinates or `session_token` values are logged or persisted to disk
- [x] Unit tests at the `:wear` controller/ViewModel seam verify Join/Create validation, initial **Target** auto-focus, hybrid compass projection, and CI validates `:wear:testDebugUnitTest`, `:wear:lintDebug`, and `:wear:assembleDebug`
