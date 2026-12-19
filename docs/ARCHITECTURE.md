# Architecture

## High-Level Overview

Lodestar v1 is a lean monorepo consisting of a native Android client (with a `:shared` Kotlin module designed for v1.1 standalone Wear OS) communicating via typed JSON over HTTPS and WebSockets with a single self-contained Rust container. All active **Excursions** and live **Positions** live strictly in RAM with short TTLs — zero database and zero external cache in v1.

```mermaid
flowchart LR
    Phone["Android App (Kotlin / Compose + :shared)\nLocation Foreground Service"] -->|HTTPS REST + WSS Typed JSON| Edge["Cloudflare + Fly.io TLS Edge\n(Single Machine Pinned)"]
    Edge --> API["Rust Backend (Axum + Tokio)\nIn-Memory State + Broadcast + TTL Reaper"]
    API -->|/metrics| Metrics["Prometheus / OpenMetrics"]
```

## Tech Stack

| Layer | Choice | Notes |
| --- | --- | --- |
| Backend Language & Runtime | **Rust** (`tokio`, `axum`) | High concurrency, memory safety, 10k+ WS on a single small container |
| Realtime Protocol | **WebSockets + Typed JSON** (`serde` / `kotlinx.serialization`) | Strongly typed on both ends, zero codegen pipeline; versioned envelope extensible for future E2EE |
| Ephemeral State & Fan-Out | **In-memory Rust** (`RwLock<HashMap>` + `tokio::sync::broadcast` + TTL reaper) | Zero extra containers, zero DB/Valkey cost in v1, pure RAM ephemerality |
| Client (v1) | **Kotlin + Jetpack Compose** (Android phone) | Native sensors, Location Foreground Service, battery APIs; `:shared` module ready for v1.1 standalone Wear OS |
| Identity (v1) | **Server-issued opaque 256-bit `session_token`** | Bearer token per **Excursion**; zero accounts, zero client signing/nonce complexity, zero PII |
| Edge & Geo | **Cloudflare** (free tier) + **Fly.io** (pinned to 1 machine) | Free `CF-IPCountry` header (no MaxMind DB), DDoS protection; portable to Linux VPS + Podman Quadlets + Caddy |
| Containers | **Podman** (`Containerfile`, rootless, distroless/scratch) | Single OCI container, minimal attack surface, no root daemon |
| Observability | `tracing` (JSON logs) + Prometheus `/metrics` | Non-PII operational, Excursion lifecycle, and coarse country metrics |
| CI/CD | **GitHub Actions** | Pinned by commit SHA; tests, clippy, `cargo audit`, `cargo deny`, Gradle lint/tests, Podman build |

## Monorepo Layout

```text
lodestar/
├── backend/                # Rust Cargo workspace (Axum API, WS hub, in-memory store, domain)
├── android/                # Gradle project
│   ├── shared/             # Shared Kotlin module (WS, JSON protocol, GPS cadence, heading, bearing)
│   └── app/                # Android phone app (Jetpack Compose + Location Foreground Service) [v1.1 adds :wear]
├── deploy/                 # Podman Containerfile, Fly.io config (pinned 1 machine), future Quadlet/Caddy templates
├── docs/                   # Vision, Architecture, and ADRs
├── GLOSSARY.md             # Ubiquitous domain language
└── AGENTS.md               # AI agent instructions & supply-chain rules
```

## Domain & Data Model

Refer to [GLOSSARY.md](../GLOSSARY.md) for canonical terminology.

### In-Memory State (Rust Backend — Zero Disk Persistence)

- **`ExcursionState`** (keyed by `excursion_id` + index by `join_code`):
  - `id` (UUID), `host_participant_id`, `join_code` (6-char **Crockford Base32**, e.g. `K7M-9PX`, valid until rotated by **Host** or **Excursion** ends), `expires_at` (default 24h, extendable), `created_at`.
  - `participants`: map of `participant_id` → `{ display_name, token_hash (SHA-256), is_paused, joined_at, last_seen_at, connected }` (max 30 **Participants**; 1 active **Excursion** per client).
  - `positions`: map of `target_id` → latest **`Position`** (`lat`, `lng`, optional `alt`, `heading`, `accuracy`, `timestamp`, `TargetKind = Participant | Tracker`), with per-entry TTL expiry.
  - `tx`: `tokio::sync::broadcast::Sender<ServerEvent>` for zero-copy fan-out to connected **Participants**.
- **Background TTL Reaper**: Periodically evicts stale **Positions**, expired disconnect-grace **Participants** (after 30–60 min offline), and expired/empty **Excursions** from RAM.

## Key Flows

### 1. Accountless Identity & Excursion Lifecycle
- **Host** creates an **Excursion** (`POST /v1/excursions` with `display_name`) and receives `{ excursion_id, join_code, participant_id, session_token }`.
- Friends join (`POST /v1/excursions/join` with `join_code` + `display_name`) and receive `{ excursion_id, participant_id, session_token }`. Joining a new **Excursion** replaces the client's previous active **Excursion** (max 30 **Participants** per **Excursion**).
- All moderation (`POST /rotate-code`, `POST /end`, `POST /extend`, `POST /leave`) and WebSocket connections authenticate via `Authorization: Bearer <session_token>`.
- **Host continuity**: If the **Host** leaves explicitly, the backend auto-promotes the earliest remaining **Participant** to **Host**; if a **Host**'s battery dies, the **Excursion** stays alive until everyone leaves or the 24h TTL expires.

### 2. Live Position Fan-Out, Snapshots & Reciprocity
- Each **Participant** opens an authenticated WebSocket (`GET /v1/excursions/{id}/ws` with `Authorization: Bearer <session_token>`).
- **Immediate `Snapshot`**: On initial join, reconnect from a dead zone, or unpausing, the server immediately sends a `Snapshot` frame containing all current **Participants** and their latest non-expired **Positions** so the compass populates instantly.
- **Disconnect grace window**: Dropping the WebSocket (e.g. cellular dead zone in a valley) does **not** evict the **Participant**. Their membership and last-known **Position** remain visible (marked stale, e.g. "10m ago") for **30–60 minutes** so they can seamlessly reconnect with the same `session_token` without re-entering the join code.
- **Reciprocity**: If a **Participant** pauses sharing (or revokes location permission), the server immediately suppresses outbound **Position** fan-out to that **Participant** until they resume.
- **Server restart / Excursion ended**: If a reconnecting client receives `404 ExcursionNotFound`, it stops retrying cleanly and notifies the user (*"Excursion ended — start or rejoin"*).

### 3. Android Pocket/Screen-Off Survival, Adaptive Cadence & Hybrid Heading
- **Android Location Foreground Service (`ExcursionService`)**:
  - Runs with `foregroundServiceType="location"` (requires `ACCESS_FINE_LOCATION` + `FOREGROUND_SERVICE_LOCATION`, avoiding `ACCESS_BACKGROUND_LOCATION` Play Store restrictions) and a persistent notification showing active Excursion status + quick **Open / Pause / Leave** actions.
  - Owns both `FusedLocationProviderClient` and the WebSocket lifecycle so locking the screen or pocketing the phone never suspends updates.
- **Adaptive GPS Cadence**:
  - Moving + active: every **3–5s** (only when displaced ≥ 3m, plus 30s heartbeat).
  - Stationary / backgrounded: every **15–30s**.
  - Low-battery mode: every **60s**.
- **WebSocket Keepalive & Reconnect**:
  - Protocol-level **Ping/Pong frames every 25s** (independent of GPS cadence) to keep mobile carrier NATs open.
  - `ConnectivityManager.NetworkCallback` triggers immediate reconnect when signal returns, paired with jittered exponential backoff (1s → 30s cap).
- **Compass Bearing & Hybrid Heading (`:shared`)**:
  - Computes great-circle bearing, distance, and elevation delta to each **Target** and renders a multi-marker compass ring with focus-lock on one **Target**.
  - Uses **hybrid heading**: true-north declination-corrected magnetometer when still/walking (< ~5 km/h), smoothly blended with GPS course-over-ground when moving fast (≥ ~5 km/h) to resist bike-frame magnetic interference, with a calibration prompt on low magnetometer accuracy.

## Deployment Constraints (v1 Single-Node)

- **Fly.io Single-Machine Pin**: Because v1 state is strictly in-memory, `fly.toml` **must** pin to **exactly 1 machine** (`min_machines_running = 1`, `auto_stop_machines = "off"`, single region) until Valkey pub/sub is introduced in v2. Running >1 machine without Valkey will split Excursions across nodes and cause `404` join failures.
- **Zero-code VPS portability**: The same rootless Podman OCI image runs identically on a single Linux VPS with systemd Quadlets + Caddy if migrating off Fly.io.

## Security, Privacy & Supply-Chain Hardening

- **Accountless Zero-PII v1**: See [ADR 0003](adr/0003-zero-pii-data-minimization.md). Zero database, zero accounts, zero passwords, zero emails, zero credit cards, zero raw IPs stored or logged.
- **Pure-RAM Ephemeral Locations**: See [ADR 0001](adr/0001-ephemeral-location-storage.md). Versioned JSON envelope allows per-**Excursion** E2EE in v2 without breaking transport.
- **Abuse Controls**: Crockford Base32 6-char codes (~1.07B combinations) + strict per-IP failed-join rate limiting (e.g. 5 failed tries/min) + per-session WebSocket rate limits + **Host** code rotation and Excursion termination.
- **Container Hardening**: Rootless Podman builds (`Containerfile`), multi-stage distroless/scratch runtime image (no shell/package manager in prod image), non-root UID, read-only root filesystem.
- **Supply-Chain & Anti-Typosquatting Policy**:
  - Strictly mainstream, well-established, actively maintained crates and libraries only — no obscure or unmaintained dependencies.
  - Committed lockfiles (`Cargo.lock`, Gradle verification/lockfiles).
  - Automated CI gates: `cargo audit`, `cargo deny` (license + advisory + source checks), Gradle dependency verification against Google Maven / Maven Central only.
  - Base container images pinned by immutable SHA-256 digest; GitHub Actions pinned by full commit SHA.

## Observability & Testing

- **Logs**: Structured JSON via `tracing`; coordinates, session tokens, and raw IPs are strictly excluded from logs.
- **Metrics**: Prometheus/OpenMetrics `/metrics` endpoint tracking active WebSockets, active/total **Excursions**, message throughput/latency, error rates, and coarse ISO country counts via Cloudflare's `CF-IPCountry` header (raw IP immediately discarded).
- **Tests**:
  - Rust unit + integration tests (`cargo test` covering Excursion lifecycle, Host auto-promotion, disconnect grace window, `Snapshot` delivery, TTL eviction, reciprocity, rate limits, WebSocket fan-out), `cargo clippy --all-targets -- -D warnings`.
  - Kotlin `:shared` unit tests (bearing/distance math, hybrid heading, adaptive cadence, JSON serialization) + Android lint.
