# 03: Zepp OS SDK simulator, Side Service HTTP Sync, and focus-locked compass

**What to build:** Bootstrap the standalone Zepp OS 3.0+ app (`zepp/`) targeting modern round watches (480×480 / 454×454, e.g., Amazfit Balance, T-Rex 3) alongside a documented local setup and launch script for the `zeus` CLI and Zepp OS Simulator (with interactive Zepp developer sign-in guidance). Implement the pure-JS protocol/geospatial/staleness/state core (unit-tested in standard CI via `node --test`), the Zepp Companion Settings + Side Service (`app-side`) BLE HTTPS relay for Create, Join (blank `join_code` creates an **Excursion** as **Host**), and adaptive 10–15s / 30–60s `POST /v1/excursions/{id}/sync`, and Screen 1 — a focus-locked single-**Target** compass on the watch.

**Blocked by:** None (can start after `lodestar-v1` 10; independent of Garmin and Wear OS)

**Status:** resolved

- [x] Local `zeus` CLI & Zepp OS Simulator setup/run script builds the app and launches it in the Zepp OS Simulator against a local or remote backend (with clear interactive Zepp developer sign-in guidance)
- [x] Companion settings expose `display_name`, optional `join_code` (Crockford Base32 normalized), and `backend_base_url`; blank `join_code` creates an **Excursion** as **Host**, while a populated code joins it
- [x] Side Service (`app-side`) relays `POST /v1/excursions`, `/join`, and `/sync` over BLE with `since_revision` and `unchanged: true` short-circuiting on a 10–15s active / 30–60s dimmed cadence, attaching a new **Position** only on ≥ 3m displacement or heartbeat
- [x] Screen 1 renders a focus-locked single-**Target** compass (arrow using GPS course-over-ground ≥ ~5 km/h and watch compass below that, **Target** name, distance, elevation delta, and staleness age)
- [x] Zero coordinates or `session_token` values are logged or persisted to disk
- [x] Pure-JS unit tests (`node --test`, zero external test frameworks) verify bearing/distance/elevation math, Crockford Base32 normalization, hybrid heading, and sync reducer behavior in standard CI
