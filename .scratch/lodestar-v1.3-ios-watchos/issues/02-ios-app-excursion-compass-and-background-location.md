# 02: iOS app Excursion onboarding, live compass ring, and background location

**What to build:** Build the native iOS SwiftUI application in `apple/` depending on `LodestarShared`, delivering the core v1.0 phone experience: onboarding with locally persisted display name (`UserDefaults`), Create and Join **Excursion** via 6-character Crockford Base32 code, `CLLocationManager` background location updates (keeping GPS and adaptive HTTP sync alive when the phone is locked/pocketed), `CLHeading` true-north + GPS course-over-ground hybrid heading with calibration prompt, and the multi-marker compass ring with one-tap focus-lock onto a single **Target** (arrow, distance, elevation delta, staleness age). Add a path-filtered `macos-latest` GitHub Actions job building the iOS simulator target.

**Blocked by:** 01: LodestarShared Swift Package (protocol, geospatial math, hybrid heading, sync loop)

**Status:** ready-for-agent

- [ ] Native iOS SwiftUI app (iOS 17+) links `LodestarShared` with zero third-party dependencies
- [ ] User can persist their display name, Create a new **Excursion** as **Host**, or Join an active **Excursion** via Crockford Base32 join code
- [ ] `CLLocationManager` background location updates drive `LodestarShared`'s adaptive sync loop cleanly while screen-off/pocketed, using `CLHeading` + GPS course-over-ground hybrid heading with a calibration prompt on low accuracy
- [ ] Compass screen renders a multi-marker compass ring for all active **Targets** and supports one-tap focus-lock onto a single **Target** (arrow, distance, elevation delta, staleness age)
- [ ] Unit tests at the iOS state controller seam verify onboarding validation, multi-marker projection, and focus-lock selection; path-filtered `macos-latest` CI verifies the iOS simulator build
