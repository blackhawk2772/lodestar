# 03: iOS Participant roster, reciprocal Pause, Host controls, dead-zone recovery, and polish

**What to build:** Bring the iOS app to full feature parity with Android v1.0 (including Ticket 10 polish): **Participant** roster sheet, reciprocal **Pause Sharing** / **Resume Sharing**, **Leave Excursion**, full **Host** controls (copy/share join code with haptic/banner feedback, rotate join code, extend **Excursion** duration, and *End Excursion for Everyone* behind an explicit confirmation dialog), `NWPathMonitor` dead-zone signal recovery with exponential backoff, graceful `404` *Excursion ended* handling, persisted System/Light/Dark theme preference (`UserDefaults`), Lodestar app icon, and environment-driven release signing configuration (zero secrets committed).

**Blocked by:** 02: iOS app Excursion onboarding, live compass ring, and background location

**Status:** ready-for-agent

- [ ] **Participant** roster displays all active **Participants** (name, **Host** badge, paused/stale status) and allows focusing any **Target**
- [ ] **Pause Sharing** immediately stops publishing **Positions** and hides other **Targets** (strict **Reciprocity**); **Resume Sharing** restores **Targets** on immediate sync
- [ ] **Host** controls support copy/share join code (with confirmation feedback), rotate join code, extend **Excursion**, and an explicit confirmation dialog before *End Excursion for Everyone*
- [ ] `NWPathMonitor` triggers immediate sync on cellular recovery after dead zones; `404` stops polling cleanly and notifies *Excursion ended*; **Leave Excursion** stops GPS and returns to onboarding
- [ ] Theme choice (System / Light / Dark) persists via `UserDefaults`, app icon matches the Lodestar compass emblem, and release signing uses environment-driven configuration with zero committed secrets
- [ ] Unit tests at the iOS controller seam verify reciprocity, Host moderation flows, `404` termination, and theme persistence, passing in path-filtered `macos-latest` CI
