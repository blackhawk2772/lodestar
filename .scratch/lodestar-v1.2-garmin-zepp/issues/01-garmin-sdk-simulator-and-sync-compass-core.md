# 01: Garmin Connect IQ SDK simulator, HTTP Sync core, and focus-locked compass

**What to build:** Bootstrap the standalone Garmin Connect IQ app (`garmin/`) targeting modern round color watches (CIQ 4.0+ / System 5+: Forerunner 265/965, Fenix 7/8, Venu 3) alongside a documented local setup and launch script for the Garmin Connect IQ SDK and Simulator (supporting interactive developer sign-in). Implement companion settings (`display_name`, optional `join_code`, `backend_base_url`), onboarding (Join when `join_code` is provided; Create a new **Excursion** as **Host** when blank), pure testable geospatial/bearing/staleness/protocol logic, the adaptive 10–15s active / 30–60s backgrounded `makeWebRequest` loop against `POST /v1/excursions/{id}/sync` (with `since_revision` and `unchanged` short-circuiting), and Screen 1 — a high-contrast focus-locked compass pointing to a maximum of 1 **Target** at a time.

**Blocked by:** None (can start after `lodestar-v1` 10; recommended after `lodestar-v1.1-wear-os` 02)

**Status:** resolved

- [x] Local Garmin Connect IQ SDK & Simulator setup/run script builds the app and launches it in the Connect IQ Simulator against a local or remote backend (with clear interactive Garmin developer sign-in guidance)
- [x] Companion settings expose `display_name`, optional `join_code` (Crockford Base32 normalized), and `backend_base_url`; leaving `join_code` blank creates an **Excursion** as **Host**, while providing a code joins it
- [x] Adaptive `makeWebRequest` sync loop polls `POST /v1/excursions/{id}/sync` at 10–15s active / 30–60s dimmed, sends `since_revision`, honors `unchanged: true`, and only attaches a new **Position** on ≥ 3m displacement or heartbeat
- [x] Screen 1 renders a focus-locked single-**Target** compass (arrow using GPS course-over-ground ≥ ~5 km/h and watch compass below that, **Target** name, distance, elevation delta, and staleness age)
- [x] Zero coordinates or `session_token` values are logged or persisted to disk
- [x] Automated unit tests cover bearing/distance/elevation math, Crockford Base32 normalization, hybrid heading selection, and sync response handling (verifiable in CI without vendor secrets and via Monkey C test runner locally)
