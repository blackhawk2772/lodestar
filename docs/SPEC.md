# Lodestar v1 — Technical Specification

> Status: `historical (v1 baseline)` — WebSocket transport was superseded by Pure HTTP Sync (`POST /v1/excursions/{id}/sync`); see [ADR 0004](adr/0004-cross-platform-watch-sync-and-scope.md) and [Architecture](ARCHITECTURE.md).
> Canonical vocabulary: [GLOSSARY.md](../GLOSSARY.md)
> Binding decisions: [ADR 0001](adr/0001-ephemeral-location-storage.md), [ADR 0002](adr/0002-standalone-native-kotlin-clients.md), [ADR 0003](adr/0003-zero-pii-data-minimization.md), [ADR 0004](adr/0004-cross-platform-watch-sync-and-scope.md)

## Problem Statement

During group outdoor activities — bike rides, hikes, trail runs, and excursions — friends frequently spread out across trails, intersections, or climbs. Existing location-sharing tools rely on cluttered maps that drain battery, require unlocking a phone to pan and zoom, demand mandatory account signups at the trailhead, and persist invasive GPS location histories. People need a fast, glanceable compass that points directly toward their companions with distance and elevation context, starts in seconds with zero signup friction, survives poor cell reception and pocketed phones, and stores zero personal data or location trails.

## Solution

Lodestar v1 is an Android compass application backed by a single-container, in-memory Rust service. Any person opens the app, enters a display name, and starts an **Excursion** as **Host**, receiving a 6-character Crockford Base32 invite code. Friends join via that code and immediately see a multi-marker compass ring pointing to every **Target** in the **Excursion**, with one-tap focus-lock on any **Target** for a large directional arrow, distance, elevation delta, and staleness age. All **Excursions** and live **Positions** live exclusively in backend RAM with short TTLs and vanish on expiry, while the Android app stays alive in a pocket via a Location Foreground Service, adaptive GPS cadence, hybrid magnetometer/GPS heading, and seamless dead-zone reconnects.

## User Stories

1. As a **Host**, I want to enter a display name and start a new **Excursion** without creating an account, so that my group can get moving at the trailhead in under 15 seconds.
2. As a **Host**, I want to receive a short, unambiguous 6-character join code (and shareable link) when I create an **Excursion**, so that I can read it aloud or message it to friends in bright sunlight without confusing `0`/`O` or `1`/`I`/`L`.
3. As a **Participant**, I want to enter a 6-character join code and my display name to join an active **Excursion**, so that I immediately connect to my group without registering an email or password.
4. As a **Participant**, I want joining a new **Excursion** to automatically leave my previous active **Excursion**, so that I am never accidentally broadcasting my **Position** to two groups at once.
5. As a **Participant**, I want to receive an immediate `Snapshot` of all current **Participants** and their latest non-expired **Positions** the moment I join or reconnect, so that my compass populates immediately without waiting for everyone to move.
6. As a **Participant**, I want to see a multi-marker compass ring with pips around the bezel for every active **Target**, so that I have instant 360-degree situational awareness of my group.
7. As a **Participant**, I want to tap any **Target** to focus-lock onto them and see a large directional arrow, distance, elevation delta, and **Position** age, so that I can navigate directly toward a specific friend.
8. As a cyclist, I want the compass heading to smoothly blend from magnetometer (when still or walking) to GPS course-over-ground (when moving at ≥ ~5 km/h) with true-north declination correction, so that my bike frame does not cause the arrow to wobble or point the wrong way.
9. As a **Participant**, I want a subtle calibration prompt when my phone's magnetometer accuracy drops, so that I know when to wave my phone in a figure-8 to restore accurate stationary headings.
10. As a hiker on a 6-hour outing, I want GPS updates to adapt automatically (3–5s when moving with ≥3m displacement filtering + 30s heartbeat; 15–30s when stationary or backgrounded; 60s in low-battery mode), so that my battery lasts the entire trip.
11. As a cyclist with my phone locked in a jersey pocket, I want an Android Location Foreground Service with a persistent notification to keep GPS and WebSocket updates running while the screen is off, so that my friends never lose my live **Position**.
12. As a **Participant**, I want quick **Open**, **Pause**, and **Leave** actions directly in the persistent notification, so that I can manage sharing without unlocking and navigating through the app.
13. As a **Participant** passing through a cellular dead zone, I want my **Excursion** membership and last-known **Position** to remain alive for a 30–60 minute grace window, so that my friends see a dimmed staleness indicator (e.g., "10m ago") and my app reconnects automatically on the next ridge without re-entering the join code.
14. As a **Participant**, I want protocol-level WebSocket keepalives (Ping/Pong every 25s) and automatic reconnect when cellular connectivity returns, so that carrier NAT timeouts never silently freeze my compass.
15. As a **Participant**, I want to pause sharing my **Position** at any time, and I expect that while paused I also stop seeing everyone else's **Positions** (strict reciprocity), so that nobody in the group can silently lurk.
16. As a **Participant**, I want unpausing my **Position** sharing to immediately deliver a fresh `Snapshot` of all peers, so that my compass updates right away.
17. As a **Host**, I want to rotate the **Excursion**'s join code without disconnecting existing **Participants**, so that I can invalidate a leaked code while keeping the group intact.
18. As a **Host**, I want to end the **Excursion** early for everyone, so that location sharing stops cleanly when our activity finishes.
19. As a **Host**, I want to extend the **Excursion**'s 24-hour auto-expiry timer on multi-day trips, so that our group is not disconnected mid-trip.
20. As a **Participant**, I want the **Excursion** to stay alive and automatically promote the earliest remaining **Participant** to **Host** if the original **Host** leaves (or keep running if the **Host**'s battery dies), so that one person's dead phone never ruins the ride for everyone else.
21. As a **Participant**, I want forgotten **Excursions** to expire automatically after 24 hours and stale **Positions** to evaporate from server RAM, so that my location is never broadcast indefinitely or stored as a trail.
22. As a **Participant**, I want the app to detect cleanly when an **Excursion** has ended (or the server restarted) via `404 ExcursionNotFound` and return me to the start/join screen instead of retrying forever.
23. As a privacy-conscious **Participant**, I want zero accounts, zero passwords, zero stored emails, zero raw IP logs, and zero database persistence in v1, so that even a full server compromise cannot expose my personal data or location history.
24. As the SaaS operator, I want strict per-IP failed-join rate limiting, per-session WebSocket rate limiting, and a 30-**Participant** cap per **Excursion**, so that join codes cannot be brute-forced and a single abusive client cannot overwhelm the server.
25. As the SaaS operator, I want a Prometheus `/metrics` endpoint reporting active WebSockets, active/total **Excursions**, latency, errors, and coarse country counts from Cloudflare's `CF-IPCountry` header (discarding raw IPs), so that I can monitor growth and health without collecting PII.
26. As the SaaS operator, I want the backend packaged as a single rootless distroless Podman OCI container pinned to 1 Fly.io machine with automated `cargo audit` and `cargo deny` CI gates, so that hosting costs stay minimal and supply-chain attacks are blocked.

## Implementation Decisions

### Backend Modules (Rust — `axum` + `tokio` + `serde` + `tracing`)
- **Domain & In-Memory Store**: A single in-memory store protected by `RwLock` maps (`excursions` by UUID, `join_code_index` by normalized 6-char Crockford Base32 code) with per-**Excursion** `tokio::sync::broadcast` channels and a background TTL reaper task. No PostgreSQL and no Valkey in v1 (ADR 0001).
- **Session Auth**: Creating or joining an **Excursion** issues a server-generated 256-bit CSPRNG opaque `session_token` (stored hashed via `SHA-256` in RAM per **Participant**). All moderation REST endpoints and WebSocket upgrades authenticate via `Authorization: Bearer <session_token>` (ADR 0003).
- **REST Contract (Typed JSON)**:
  - `GET /healthz` — liveness probe
  - `GET /metrics` — Prometheus/OpenMetrics exposition (protected/internal or network-restricted)
  - `POST /v1/excursions` — creates an **Excursion** (`display_name`), returns `{ excursion_id, join_code, participant_id, session_token, expires_at }`
  - `POST /v1/excursions/join` — joins by normalized `join_code` + `display_name`, enforces 30-**Participant** cap and per-IP failed-join rate limit, returns `{ excursion_id, participant_id, session_token, expires_at }`
  - `POST /v1/excursions/{id}/rotate-code` — **Host**-only; rotates Crockford Base32 `join_code`
  - `POST /v1/excursions/{id}/extend` — **Host**-only; extends `expires_at`
  - `POST /v1/excursions/{id}/end` — **Host**-only; broadcasts `ExcursionEnded` and evicts **Excursion**
  - `POST /v1/excursions/{id}/leave` — removes **Participant**; if **Host**, auto-promotes earliest remaining **Participant** to **Host** (or evicts **Excursion** if empty)
- **WebSocket Contract (`GET /v1/excursions/{id}/ws`, Typed JSON with `v: 1` envelope)**:
  - Client → Server: `PositionUpdate` (lat, lng, optional alt/heading/accuracy, client timestamp), `SetPaused` (`paused: bool`)
  - Server → Client: `Snapshot` (all current **Participants** with `is_host` + latest non-expired **Positions**, each tagged with `target_kind: "participant" | "tracker"`), `PositionBroadcast`, `ParticipantJoined`, `ParticipantLeft`, `HostChanged`, `ExcursionEnded`, `Error` (non-fatal frame validation or rate-limit feedback)
  - Reciprocity enforcement: while a **Participant** is paused, the WS send loop drops outbound `PositionBroadcast` frames to that socket; unpausing immediately sends a fresh `Snapshot`.
  - Protocol keepalive: server handles RFC 6455 Ping/Pong frames (client pings every 25s).
  - Disconnect grace: closing a WS marks the **Participant** disconnected without removing them; the TTL reaper evicts disconnected **Participants** after the grace window (30–60 min) and evicts stale **Positions** after their TTL.
- **Rate Limiting & Privacy Hygiene**: Per-IP rate limiter on Excursion creation and failed joins (e.g., 5 failed tries/min); per-session frame limiter on WS; structured JSON `tracing` logs strictly exclude coordinates, tokens, and raw IPs; country counter reads `CF-IPCountry` header only.

### Client Modules (Android — Pure Native Kotlin + Jetpack Compose)
- **`:shared` Kotlin Module** (reusable for v1.1 standalone Wear OS, ADR 0002):
  - Typed JSON protocol models (`kotlinx.serialization`) matching the backend `v: 1` envelope and `TargetKind` abstraction.
  - REST + WebSocket client with `Authorization: Bearer <session_token>`, 25s Ping/Pong keepalive, jittered exponential backoff (1s → 30s cap), and clean `404 ExcursionNotFound` termination.
  - Geospatial math: great-circle bearing, Haversine distance, elevation delta, staleness computation.
  - Sensor fusion: **hybrid heading** (geomagnetic declination-corrected magnetometer when speed < ~5 km/h, smooth blend with GPS course-over-ground at ≥ ~5 km/h, low-accuracy calibration trigger).
  - Adaptive GPS cadence controller: 3–5s moving (≥3m displacement filter + 30s heartbeat), 15–30s stationary/background, 60s low-battery.
- **`:app` Android Phone Module**:
  - `ExcursionService`: Android Foreground Service (`foregroundServiceType="location"`, using `ACCESS_FINE_LOCATION` + `FOREGROUND_SERVICE_LOCATION`, no `ACCESS_BACKGROUND_LOCATION`) owning `FusedLocationProviderClient`, `ConnectivityManager.NetworkCallback` reconnect triggers, and WebSocket lifecycle, with persistent notification (**Open / Pause / Leave**).
  - Compose UI: Start/Join screen (display name + 6-char code input/share), Multi-marker compass bezel with tap-to-focus **Target** HUD (arrow, distance, elevation delta, staleness dimming, calibration prompt, Pause toggle, Host controls sheet).

### Deployment & Supply Chain
- Single rootless multi-stage distroless OCI `Containerfile` (Podman-native, non-root UID, read-only root FS, base image pinned by SHA-256 digest).
- Fly.io manifest pinned strictly to **1 machine** (`min_machines_running = 1`, `auto_stop_machines = "off"`).
- GitHub Actions CI pinned by full commit SHA running `cargo test`, `cargo clippy --all-targets -- -D warnings`, `cargo audit`, `cargo deny check`, Gradle `:shared` unit tests + Android lint, and Podman image build.

## Testing Decisions

### Testing Philosophy
Tests must verify **external observable behavior** through high-level seams, never private implementation details or internal lock layouts.

### Test Seams (Minimal, High-Level)
1. **Backend HTTP + WebSocket Seam (Primary Seam)**: Spin up the real `axum::Router` on an ephemeral localhost port (with an injectable clock for deterministic TTL/grace-window tests) and drive full multi-client REST + WebSocket flows end-to-end. This single seam verifies auth tokens, Crockford Base32 codes, 30-Participant caps, rate limits, `Snapshot` delivery, live `Position` fan-out, strict reciprocity on pause/resume, Host rotation/auto-promotion/end, TTL reaper eviction, and `/metrics` counters.
2. **Client `:shared` Logic Seam**: Pure JVM unit tests driving the geospatial math (bearing/distance/elevation), hybrid heading state machine (synthetic magnetometer + GPS speed streams), adaptive cadence filter (displacement + heartbeat + battery modes), and JSON protocol round-trip serialization against golden payloads shared with the backend contract.
3. **Client Android UI / Service Seam**: Compose UI tests for Start/Join, multi-target compass rendering, staleness/paused states, and `ExcursionService` lifecycle transitions using a fake transport at the `:shared` client boundary.

### Prior Art
Greenfield repository — these three seams establish the project's canonical testing pattern from Ticket 01 onward.

## Out of Scope

- Standalone Wear OS app (sequenced for v1.1 on top of `:shared`)
- iOS / watchOS native clients and Garmin Connect IQ
- User accounts, persistent friend lists, user blocking, and PostgreSQL (v2)
- Valkey / multi-node horizontal clustering (v2)
- Map view or turn-by-turn navigation
- Historical GPS track storage or post-ride replay
- Concrete hardware tracker integrations (BLE/GPS/LoRa collars — v2, using the `TargetKind` seam built in v1)
- Per-**Excursion** End-to-End Encryption (v2, using the `v: 1` envelope built in v1)
- Paid subscriptions / Google Play Billing / Stripe

## Further Notes

- All dependencies must comply with the strict supply-chain and anti-typosquatting rules in [AGENTS.md](../AGENTS.md) (mainstream, actively maintained crates/libraries only; committed lockfiles; zero skipped audit/deny checks).
- Any new domain terms discovered during implementation must be recorded inline in [GLOSSARY.md](../GLOSSARY.md).
