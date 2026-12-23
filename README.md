# Lodestar

> A compass-first mobile (and future standalone smartwatch) app that points you toward your friends during outdoor activities — built for 10-second onboarding, privacy, battery life, and ultra-low-cost scale.

## Overview

**Lodestar** replaces cluttered maps with a fast, glanceable compass dial. Open the app, pick a display name, and create or join a time-bounded **Excursion** (bike ride, hike, excursion) via a 6-character invite code to share live **Positions** reciprocally with up to 30 **Participants**.

- **Zero-PII & pure-RAM ephemeral**: No accounts, no database, and no external cache in v1. All active **Excursions** and live **Positions** live strictly in RAM inside a single Rust container and vanish on expiry.
- **Outdoor-ready**: Hybrid heading (magnetometer + GPS course-over-ground for bikes), adaptive GPS cadence, and graceful offline staleness.
- **Ultra-low-cost & portable**: Single rootless **Podman** OCI container running Rust (`axum` + `tokio`) with compact typed JSON over HTTPS sync (`POST /v1/excursions/{id}/sync`) — handles 10,000+ concurrent active **Participants** on one small Fly.io machine or Linux VPS.

## Key Docs

- [Vision & Scope](docs/VISION.md) — Goals, target users, non-goals, v1 MVP scope, and roadmap
- [Architecture](docs/ARCHITECTURE.md) — System design, tech stack, in-memory model, security, and deployment
- [Dev & Device Testing](docs/DEV_TESTING.md) — Zero-host-install Podman workflow for backend, phone/emulator, and simulated peer
- [Glossary](GLOSSARY.md) — Canonical domain terminology
- [ADRs](docs/adr/) — Architecture Decision Records
- [AGENTS.md](AGENTS.md) — Guidelines and supply-chain rules for AI agents

## Repository Layout

```text
backend/    # Single-binary Rust backend (Axum, Tokio, Serde, in-memory hub, /metrics)
android/    # Native Kotlin project (:shared, :app phone; :wear standalone in v1.1)
deploy/     # Rootless Podman Containerfiles and Fly.io single-machine manifest
scripts/    # Containerized dev backend, physical Android helper, and simulated peer
docs/       # Vision, Architecture, Dev Testing guide, and ADRs
```

## Getting Started

Run the full stack using only rootless **Podman** (no host Rust, Gradle, Android SDK, or `adb` installs required):

```bash
# 1. Start the Rust backend in a container on http://127.0.0.1:8080
./scripts/dev-backend.sh

# 2. Build the Android builder image (once) and deploy to a phone over Wireless Debugging
podman build -f deploy/Containerfile.android-builder -t lodestar-android-builder .
./scripts/android-device.sh pair <PHONE_IP>:<PAIR_PORT> <PAIR_CODE>
./scripts/android-device.sh deploy <PHONE_IP>:<CONNECT_PORT>

# 3. Stream a moving simulated Target into an active Excursion by 6-char join code
./scripts/sim-peer.sh --code <JOIN_CODE>
```

See [docs/DEV_TESTING.md](docs/DEV_TESTING.md) for the KVM + noVNC emulator option and full options.

## Development

### Backend (Rust)

```bash
cargo fmt --manifest-path backend/Cargo.toml -- --check
cargo clippy --all-targets --manifest-path backend/Cargo.toml -- -D warnings
cargo test --locked --manifest-path backend/Cargo.toml
(cd backend && cargo audit && cargo deny check)
```

### Android (Rootless Podman Builder)

```bash
# Run :shared unit tests, Android lint, and build debug APK (defaults to http://10.0.2.2:8080 for emulator)
podman run --rm --userns=keep-id -v "$PWD:/workspace:z" -v lodestar-gradle-cache:/home/ubuntu/.gradle \
  localhost/lodestar-android-builder:latest gradle :shared:test :app:lintDebug :app:assembleDebug --no-daemon

# Override backend URL for physical phone with adb reverse
podman run --rm --userns=keep-id -v "$PWD:/workspace:z" -v lodestar-gradle-cache:/home/ubuntu/.gradle \
  localhost/lodestar-android-builder:latest gradle :app:assembleDebug -PbackendBaseUrl=http://127.0.0.1:8080 --no-daemon
```

### Production OCI Image (Rootless Distroless)

```bash
podman build -f deploy/Containerfile -t lodestar-backend:local .
podman run --rm --read-only -p 8080:8080 lodestar-backend:local
```
