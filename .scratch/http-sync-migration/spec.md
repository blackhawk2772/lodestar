# Technical Specification: Pure HTTP Sync Transport for Lodestar v1

**Status:** ready-for-agent

## Problem Statement

Outdoor **Excursions** take place on mountain trails and rural roads with patchy cellular coverage, pocketed phones, and battery-constrained smartwatches. Maintaining persistent WebSockets requires a 25-second Ping/Pong keepalive that wakes cellular radios even during low-battery 60-second GPS intervals, leaves half-open "zombie" sockets in dead zones, and forces a second transport anyway when **Garmin Connect IQ** and **Zepp OS** watches arrive (neither platform supports raw persistent WebSockets). Running two parallel transports (WebSockets + HTTP polling) doubles presence, rate-limiting, reciprocity, and testing complexity in the backend and diverges client architectures across five platforms.

## Solution

Replace WebSockets across all Lodestar clients with a single compact, single-round-trip HTTPS sync endpoint (`POST /v1/excursions/{id}/sync`). Every client — Android phone (v1.0), Wear OS (v1.1), Garmin Connect IQ and Zepp OS (v1.2), and iOS/watchOS (v1.3) — runs the exact same stateless adaptive sync loop: upload the **Participant**'s latest **Position** (when displaced or on heartbeat) along with `is_paused` and `since_revision`, and receive an authoritative **Excursion** snapshot (or a tiny `unchanged` short-circuit when nothing changed). Online presence, **Reciprocity**, rate limiting, and dead-zone recovery all flow through one simple path with zero keepalive timers and zero missed-event desync bugs.

## User Stories

1. As a **Participant** on a bike ride or hike, I want my phone to publish my latest **Position** and fetch my friends' **Positions** in a single periodic sync, so that my compass points accurately toward every **Target** without maintaining a fragile long-lived socket.
2. As a **Participant** riding through a mountain cellular dead zone, I want my compass to show each **Target**'s last-known **Position** with its staleness age and recover immediately on the very next sync when signal returns, so that brief drops never kick me out of the **Excursion**.
3. As a **Participant** standing still at a rest stop or running in low-battery mode, I want my phone to stop waking the cellular radio every 25 seconds for keepalives and only sync on my adaptive cadence (15–30s stationary, 60s low-battery), so that my battery lasts all day.
4. As a **Participant** in a 30-person **Excursion** where nobody has moved since my last sync, I want the server to return a tiny `unchanged` response using a monotonic revision counter, so that my phone and smartwatch waste minimal bandwidth and battery.
5. As a **Participant** who pauses location sharing (or revokes location permission), I want the server to immediately return an empty **Target** list on my next sync and restore the full **Target** list as soon as I resume, so that strict **Reciprocity** is preserved.
6. As a **Host** who rotates the join code, extends the **Excursion**, or ends the **Excursion** early, I want every other **Participant** to see the updated state (or a clean *"Excursion ended"* notice on `404`) on their next sync, so that moderation remains reliable without push sockets.
7. As a **Participant** who gets auto-promoted to **Host** when the previous **Host** leaves, I want my next sync response to reflect my new **Host** role and expose the current join code, so that I can share the code or moderate the **Excursion**.
8. As a **Participant** testing Lodestar locally with a physical phone and a simulated peer, I want the simulated peer to use the exact same sync endpoint as real devices, so that local testing exercises the real production transport.
9. As an operator running Lodestar on a single rootless Podman container, I want `/metrics` and non-PII structured logs to report active synced **Participants** and sync request throughput/latency without storing or logging coordinates, tokens, or raw IPs, so that I can monitor a 10,000-user single-node deployment safely.
10. As a future Garmin Connect IQ, Zepp OS, Wear OS, or iOS developer, I want one compact JSON sync contract with a small payload footprint and no WebSocket requirement, so that every watch and phone platform shares the exact same server contract.

## Implementation Decisions

- **Single Universal Sync Endpoint (`POST /v1/excursions/{id}/sync`):**
  - Authenticated via `Authorization: Bearer <session_token>`.
  - Request payload: `v: 1`, optional **Position** (`lat`, `lng`, optional `alt_m`, optional `heading_deg`, optional `accuracy_m`, `recorded_at`), optional `is_paused` boolean, and optional `since_revision` (`u64`).
  - Response payload (when changed or `since_revision` omitted): `v: 1`, `revision` (`u64`), `unchanged: false`, `expires_at`, `excursion_id`, `self_participant_id`, `host_participant_id`, optional `join_code` (included only for the **Host**), `participants` (`participant_id`, `display_name`, `is_host`, `is_paused`, `connected`), and `positions` (`target_id`, `target_kind`, `lat`, `lng`, optional `alt_m`, optional `heading_deg`, optional `accuracy_m`, `recorded_at`, `server_received_at`).
  - Response payload (when `since_revision` matches current **Excursion** `revision` and caller's pause state did not flip): `revision` (`u64`), `unchanged: true`, `expires_at`.
  - Error responses: `401 Unauthorized` (invalid/missing token), `404 ExcursionNotFound` (ended, expired, or server restarted — client stops polling cleanly), `422` / `400` (`invalid_position`), `429 RateLimited`.
- **In-Memory Domain Store:**
  - Add a monotonic `revision: u64` to each active **Excursion** that increments on every state mutation (join, leave, **Position** update, pause/resume, rotate code, extend, **Host** auto-promotion, or TTL eviction).
  - Replace socket-based `connected: bool` with a single timestamp-based presence check derived from `last_seen_at` (a **Participant** is considered `connected` if they synced within the online window, e.g. 90 seconds; otherwise shown as stale/offline until evicted after the 45-minute disconnect-grace window).
  - Enforce **Reciprocity** directly in the sync handler: when a **Participant** is paused, do not persist an uploaded **Position**, and return an empty **Target** list (never returning `unchanged: true` across a pause/resume transition).
  - Enforce per-session sync rate limiting (preventing abusive rapid polling while comfortably allowing 3–5s adaptive syncs plus immediate unpause/network-return syncs).
  - Remove `tokio::sync::broadcast` channels and WebSocket connection handles once all callers have migrated (expand–contract).
- **Shared Kotlin Client (`:shared`) & Android Phone (`:app`):**
  - Replace the WebSocket transport and 25-second Ping/Pong keepalive with a stateless HTTP/2 sync client over OkHttp.
  - Drive sync cadence from the existing adaptive cadence controller (3–5s moving, 15–30s stationary/backgrounded, 60s low-battery), uploading a **Position** only when displaced ≥ 3m (or on heartbeat) while still polling for other **Targets** on cadence.
  - Trigger an immediate sync on `ConnectivityManager.NetworkCallback` signal recovery, on pause/resume toggle, and on initial join/create; back off with jittered exponential backoff (1s → 30s) on transient network errors, and stop immediately on `404`.
- **Simulated Peer & Observability:**
  - Switch the containerized simulated peer to `POST /sync` with the same compact JSON schema.
  - Replace active-WebSocket Prometheus gauges with active-synced-**Participant** and sync-request metrics while keeping zero-PII logging invariants intact.
- **Expand–Contract Migration Order:**
  - Expand first by adding `POST /sync` beside WebSockets, migrate Android and the simulated peer in verified vertical slices, then contract by deleting all WebSocket server, client, and metric code.

## Testing Decisions

- **Preferred Seams (Highest Seam Possible):**
  - **Backend Seam:** Exercise the HTTP router end-to-end (in-memory `ExcursionStore` with injectable `Clock` behind the Axum `Router` using in-process HTTP requests), matching the existing backend integration tests. Test external HTTP status codes, JSON contracts, revision incrementing, `unchanged` short-circuiting, **Reciprocity**, presence aging, TTL reaping, **Host** auto-promotion, and rate limiting — never private struct fields.
  - **Shared Kotlin Seam:** Test the sync loop, adaptive cadence triggers, `unchanged` handling, `404` termination, and error backoff against a fake/stubbed HTTP transport in `:shared` unit tests, matching existing `:shared` tests.
  - **Android UI / Service Seam:** Verify Foreground Service pause/resume/leave and compass state transitions via existing Android unit tests and lint/build checks.
  - **Simulated Peer Seam:** Verify the simulator's sync request/response loop and graceful `404` exit in its existing Python unit test suite.
- **What Makes a Good Test:** Assert observable behavior (sync responses, compass **Target** visibility under pause/resume, staleness transitions as the fake clock advances, clean exit on `404`) rather than internal helper structure.

## Out of Scope

- Building the Wear OS (v1.1), Garmin Connect IQ (v1.2), Zepp OS (v1.2), or iOS/watchOS (v1.3) clients themselves (this spec delivers the universal sync transport and migrates v1 Android + backend + simulator onto it).
- Local watch Activity Recording (Garmin/Zepp v1.2 only).
- Linked secondary read-only watch tokens sharing a phone's **Participant** identity (future idea).
- End-to-End Encryption (v2) and Valkey horizontal scaling (v2).

## Further Notes

- Aligned with [ADR 0001](../../docs/adr/0001-ephemeral-location-storage.md), [ADR 0002](../../docs/adr/0002-standalone-native-kotlin-clients.md), [ADR 0003](../../docs/adr/0003-zero-pii-data-minimization.md), and [ADR 0004](../../docs/adr/0004-cross-platform-watch-sync-and-scope.md).
- Keep all canonical domain terms from [GLOSSARY.md](../../GLOSSARY.md) (**Excursion**, **Participant**, **Host**, **Target**, **Position**) in schemas, tests, and UI copy.
