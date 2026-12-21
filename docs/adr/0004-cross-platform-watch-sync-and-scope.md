# ADR 0004: Pure HTTP Sync Transport and Cross-Platform Watch Scope

- **Status:** Accepted
- **Date:** 2026-12-21

## Context

Lodestar targets five client platforms in sequence: Android phone (v1.0), standalone Wear OS (v1.1), Garmin Connect IQ and Zepp OS (v1.2), and iOS + watchOS (v1.3).

Evaluating Garmin Connect IQ and Zepp OS exposed a foundational architectural issue with keeping WebSockets alongside an HTTP polling endpoint:
- **No persistent WebSockets on Garmin/Zepp:** Garmin Connect IQ only supports HTTPS JSON via `Communications.makeWebRequest` proxied over BLE by Garmin Connect Mobile; Zepp OS Side Services (`app-side`) face aggressive mobile OS background throttling.
- **Outdoor reality for phones and Wear OS:** Lodestar updates every 3–60 seconds on patchy cellular networks in mountain valleys. WebSockets require a 25-second Ping/Pong keepalive (waking the cellular radio even in 60s low-battery mode), suffer from silent carrier-NAT zombie sockets, and force a dual presence/rate-limit/reciprocity model if paired with HTTP polling.
- **Garmin single-foreground-app limit:** Garmin Connect IQ Data Fields cannot make live foreground web requests (background temporal events are capped at a 5-minute minimum). Running a live 10–15s compass on Garmin therefore requires a standalone Connect IQ App.
- **Existing invariants:** [ADR 0001](0001-ephemeral-location-storage.md) forbids persisting **Positions** or GPS trails on the server, and **Reciprocity** hides other **Targets** while a **Participant** pauses location sharing.

## Decision

1. **Pure HTTP Sync Transport (Remove WebSockets):**
   - Replace WebSockets (`GET /v1/excursions/{id}/ws`) across **all** platforms with a single compact, single-round-trip endpoint: **`POST /v1/excursions/{id}/sync`**.
   - **Request:** `v: 1`, optional current **Position** (`lat`, `lng`, optional `alt_m`, `heading_deg`, `accuracy_m`, `recorded_at`), optional `is_paused` boolean, and optional `since_revision` (`u64`).
   - **Response:** Authoritative `revision` (`u64`), `unchanged` boolean short-circuit when nothing changed since `since_revision`, `expires_at`, `host_participant_id`, `join_code` (when **Host**), `participants` (`participant_id`, `display_name`, `is_host`, `is_paused`, `connected`), and `positions` (`target_id`, `target_kind`, `lat`, `lng`, optional `alt_m`, `heading_deg`, `accuracy_m`, `recorded_at`, `server_received_at`).
   - **Presence & Reciprocity:** A single presence model (`last_seen_at` updated on every sync; stale/offline after threshold; evicted after disconnect-grace window) and a single reciprocity check (`is_paused == true` returns an empty **Target** list immediately).
   - **Adaptive Polling Cadence:** Phones & Wear OS poll at **3–5s moving / 15–30s stationary / 60s low-battery** over warm HTTP/2 connections (no keepalive timer). Garmin & Zepp OS poll at **10–15s active / 30–60s backgrounded**.

2. **Release Sequencing & Hardware Tier:**
   - Sequence platforms as: **v1.0 Android phone → v1.1 Wear OS standalone → v1.2 Garmin Connect IQ & Zepp OS → v1.3 iOS & watchOS**.
   - Target modern color watches first: **Garmin Connect IQ 4.0+ / System 5+** (≥ 256 KB app memory) and **Zepp OS 3.0+** (with JS Side Service).

3. **Standalone Participant Identity & Strict Reciprocity:**
   - All watches join as full bidirectional **Participants** using only the vendor companion app (Garmin Connect / Zepp) for BLE HTTPS relay on Garmin/Zepp — no Lodestar phone app required.
   - Strictly **1 device = 1 Participant** for now, preserving **Reciprocity** without changing the identity model. Linking a secondary read-only watch session to a phone's **Participant** — along with Bluetooth / Wear Data Layer phone-to-watch handoff — is deferred as a future follow-up.

4. **Minimal 2-Screen Watch MVP Scope (No Host Moderation on Watch):**
   - **Onboarding:** Vendor companion settings on Garmin Connect IQ and Zepp OS (Join when code is set, Create when blank); standalone on-watch Join/Create on Wear OS (BLE/Data Layer phone handoff deferred until linked watch sessions exist).
   - **Screen 1 — Compass:** Focus-locked compass targeting a **maximum of 1 Target at a time** (arrow, distance, elevation delta, staleness).
   - **Screen 2 — Participant List:** Scrollable list (name, distance, staleness age, plus display-only 6-char Join Code when **Host**) to pick the focused **Target**, plus **Pause Sharing** and **Leave Excursion**.
   - **No Host moderation controls** (`rotate-code`, `extend`, `end`) on the watch MVP.

5. **Activity Recording Boundary (Garmin & Zepp Only — Not Wear OS):**
   - **Wear OS (v1.1):** **No** built-in Activity Recording — Wear OS already multitasks natively with Strava, Google Fit, and Samsung Health.
   - **Garmin & Zepp OS (v1.2):** Ship as a standalone App with an **opt-in, off-by-default** toggle for basic local `ActivityRecording` (saved strictly on-device to Garmin Connect / Zepp — zero server persistence per [ADR 0001](0001-ephemeral-location-storage.md)).
   - **Single Pause Model:** No separate "Pause Activity" vs. "Pause Sharing" split; pausing stops sharing (enforcing **Reciprocity**) with no standalone activity pause. Auto-save the local activity when the **Excursion** ends or the **Participant** explicitly leaves; prompt (**Save / Resume / Discard**) on manual app exit, auto-saving only on forced OS termination with recorded data.

## Alternatives Considered

- **Mixed Architecture (WebSockets for phones/Wear OS + HTTP Sync for Garmin/Zepp):** Preserves ~200 ms push latency on phones, but forces two transports, two presence models, two rate-limiters, two reciprocity paths, 25s cellular keepalive wakes, and `tokio::sync::broadcast` memory overhead. Rejected because ~2.5s average poll latency is imperceptible on an outdoor compass.
- **Garmin Data Field first:** Preserves Garmin's native workout screens, but Garmin blocks live foreground web requests and caps Data Field background temporal events at 5 minutes — unusable for a live compass.
- **Host moderation and Activity Recording on Wear OS:** Adds confirmation modals, `ExerciseClient` boilerplate, and an awkward dual-pause UX to a platform that already multitasks with native fitness apps.

## Consequences

- **One universal protocol** across Android, Wear OS, Garmin, Zepp OS, iOS/watchOS, and `sim-peer.py` (~30-line stateless client loop, zero missed-event desync bugs).
- **Simpler, leaner Rust backend:** Deletes WebSocket upgrade handling, `tokio::sync::broadcast` channels, and 10k per-socket buffers; scales trivially in v2 without pub/sub fan-out.
- **Better outdoor reliability & idle battery:** No zombie half-open TCP sockets in mountain valleys and no 25s Ping/Pong cellular radio wakes.
- **Trade-off accepted:** Updates arrive on the client's next poll tick (~2.5s avg when moving) rather than sub-second push, and online/offline presence transitions after a sync timeout rather than instant socket close.
