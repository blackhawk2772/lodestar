# 01: Create an Excursion and display shareable join code

**What to build:** A person opens the Android app, enters a display name, and taps "Start Excursion". The app calls the Rust backend, which creates a new in-memory **Excursion** with a 6-character Crockford Base32 join code and issues an opaque 256-bit `session_token` for the **Host**. The Android app displays the active **Excursion** screen with the shareable join code (e.g. `K7M-9PX`) and copy/share action. Includes the initial `backend/` Rust workspace, `android/` Gradle project (`:shared` + `:app`), and `/healthz` endpoint.

**Blocked by:** None (can start immediately)

**Status:** done

- [x] Rust backend creates an in-memory **Excursion** via `POST /v1/excursions` and returns `excursion_id`, 6-character Crockford Base32 `join_code` (no `I/L/O/U`), `participant_id`, 256-bit opaque `session_token`, and 24h `expires_at`
- [x] `GET /healthz` returns `200 OK`
- [x] Android `:shared` module serializes/deserializes the create-Excursion typed JSON contract using `kotlinx.serialization`
- [x] Android `:app` lets the user enter a display name, tap "Start Excursion", and displays the formatted join code with one-tap share/copy
- [x] Backend HTTP seam integration test verifies Excursion creation, Crockford Base32 format, unique codes, and non-empty token generation; `:shared` unit tests verify JSON round-trip
- [x] `cargo clippy --all-targets -- -D warnings`, `cargo test`, and containerized Gradle `:shared:test` + `:app:assembleDebug` pass
