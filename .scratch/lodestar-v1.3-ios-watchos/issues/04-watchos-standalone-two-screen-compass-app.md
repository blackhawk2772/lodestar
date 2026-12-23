# 04: Standalone watchOS 2-screen compass app

**What to build:** Build the standalone watchOS SwiftUI application (watchOS 10+) inside the `apple/` workspace reusing `LodestarShared` at full Wear OS v1.1 parity: standalone on-watch Join/Create (persisted display name, zero WatchConnectivity dependency on the iPhone app), `CLLocationManager` + `CLHeading` hybrid heading and adaptive HTTP Sync loop, Screen 1 — focus-locked single-**Target** compass (arrow, **Target** name, distance, elevation delta, staleness), and Screen 2 — scrollable **Participant** list (name, distance, staleness age, read-only 6-character join code when **Host**, tap to focus) with **Pause Sharing** (strict **Reciprocity**) and **Leave Excursion**. Zero Host moderation controls and zero built-in Activity Recording. Add watchOS simulator build verification to the path-filtered `macos-latest` CI job.

**Blocked by:** 01: LodestarShared Swift Package (protocol, geospatial math, hybrid heading, sync loop); 02: iOS app Excursion onboarding, live compass ring, and background location (shared Xcode workspace)

**Status:** ready-for-agent

- [ ] Standalone watchOS SwiftUI app links `LodestarShared` with zero third-party dependencies and zero WatchConnectivity coupling to the iOS app
- [ ] User can persist their display name, Join an **Excursion** via Crockford Base32 code, or Create a new **Excursion** directly on Apple Watch
- [ ] Screen 1 renders a focus-locked single-**Target** compass (arrow, distance, elevation delta, staleness age) using hybrid heading and adaptive HTTP Sync
- [ ] Screen 2 lists other **Participants** (tap to focus), shows read-only 6-character join code when **Host** (zero Host moderation controls), and provides **Pause Sharing** (strict **Reciprocity**) and **Leave Excursion**
- [ ] Graceful `404` *Excursion ended* handling and dead-zone recovery work cleanly; no `HKWorkoutSession` or built-in Activity Recording is started
- [ ] Unit tests at the watchOS controller seam verify Join/Create, **Target** focus switching, read-only **Host** code visibility, reciprocal Pause/Resume, and `404` exit; path-filtered `macos-latest` CI verifies the watchOS simulator build
