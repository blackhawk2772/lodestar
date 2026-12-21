# AGENTS.md

Instructions and context for AI agents working in this repository.

## Project Summary

**Lodestar** is a public SaaS compass app (Android phone first in v1, standalone Wear OS in v1.1, Garmin Connect IQ & Zepp OS in v1.2, iOS/watchOS in v1.3) that points people toward friends during outdoor activities (**Excursions**). v1 uses a single-binary **Rust** (`axum` + `tokio`) backend with **in-memory-only** ephemeral state (no PostgreSQL or Valkey in v1), compact **typed JSON** (`serde` / `kotlinx.serialization`) over **HTTPS Sync (`POST /v1/excursions/{id}/sync`)**, accountless opaque **256-bit session tokens** with 6-character Crockford Base32 invite codes, **pure native Kotlin + Jetpack Compose** Android clients (`:shared` + `:app`), and rootless **Podman** OCI containers.

## Key Documentation

- [Glossary](GLOSSARY.md) — **Read and follow canonical domain terms** (**Excursion**, **Participant**, **Host**, **Target**, **Position**). Do not introduce synonyms into code, schemas, or docs.
- [Vision & Scope](docs/VISION.md) — Product goals, MVP scope, explicit non-goals, and post-v1 roadmap.
- [Architecture](docs/ARCHITECTURE.md) — Tech stack, monorepo layout, in-memory data model, and security design.
- [ADRs](docs/adr/) — Binding architectural decisions:
  - [0001: In-memory ephemeral backend (no database or Valkey in v1)](docs/adr/0001-ephemeral-location-storage.md)
  - [0002: Native Kotlin clients (Android phone first, Wear OS standalone in v1.1)](docs/adr/0002-standalone-native-kotlin-clients.md)
  - [0003: Accountless v1 with opaque session tokens and zero-PII posture](docs/adr/0003-zero-pii-data-minimization.md)
  - [0004: Pure HTTP sync transport and cross-platform watch scope](docs/adr/0004-cross-platform-watch-sync-and-scope.md)

## Security, Privacy & Supply-Chain Rules (Non-Negotiable)

1. **Zero-PII & Ephemeral Location Invariants**:
   - Never persist raw coordinates or GPS trails to disk or logs.
   - Never collect or persist passwords, raw email addresses, real names, credit card data, or raw IP addresses.
   - Never log coordinates, auth tokens/signatures, or IP addresses.
2. **Strict Dependency Hygiene & Anti-Typosquatting**:
   - **Only use mainstream, well-established, actively maintained dependencies** (e.g., `tokio`, `axum`, `serde`, `serde_json`, `tracing`, official AndroidX / Jetpack Compose / `kotlinx.serialization` libraries).
   - **Reject obscure, unmaintained, or single-author wrapper crates/packages** when standard library code or a few lines of our own code suffice.
   - Double-check exact crate/artifact names and publishers before adding any dependency to prevent typosquatting.
   - Commit lockfiles (`Cargo.lock`, Gradle lock/verification metadata).
   - Pin OCI base images by SHA-256 digest and GitHub Actions by full commit SHA.
   - Never bypass `cargo audit`, `cargo deny`, or compiler/linter warnings (`cargo clippy --all-targets -- -D warnings`).

## Monorepo Layout

- `backend/` — Rust workspace
- `android/` — Gradle project (`:shared`, `:app`; `:wear` in v1.1)
- `deploy/` — Podman `Containerfile` and deployment manifests
- `docs/` — Architecture, vision, and ADRs

## Commands

- **Backend (Rust)**:
  - `cargo test --locked --manifest-path backend/Cargo.toml`
  - `cargo clippy --all-targets --manifest-path backend/Cargo.toml -- -D warnings`
  - `cargo fmt --manifest-path backend/Cargo.toml -- --check`
  - `(cd backend && cargo audit && cargo deny check)`
  - Containerized dev server: `./scripts/dev-backend.sh`
- **Production OCI Container (rootless Podman)**:
  - `podman build -f deploy/Containerfile -t lodestar-backend:local .`
  - `podman run --rm --read-only -p 8080:8080 lodestar-backend:local`
- **Android (rootless Podman builder — keeps host OS clean)**:
  - Build image once: `podman build -f deploy/Containerfile.android-builder -t lodestar-android-builder .`
  - Test, lint & build APK (default emulator URL `http://10.0.2.2:8080`): `podman run --rm --userns=keep-id -v "$PWD:/workspace:z" -v lodestar-gradle-cache:/home/ubuntu/.gradle localhost/lodestar-android-builder:latest gradle :shared:test :app:lintDebug :app:assembleDebug --no-daemon`
  - Build APK for physical phone (`adb reverse`): append `-PbackendBaseUrl=http://127.0.0.1:8080`
  - Physical phone helper: `./scripts/android-device.sh deploy <PHONE_IP>:<PORT>`
- **Simulated Peer (containerized, zero host installs)**:
  - `./scripts/sim-peer.sh --code <JOIN_CODE>`
  - Unit tests: `PYTHONPATH=scripts python3 -m unittest scripts/test_sim_peer.py`

## Conventions

- Keep `GLOSSARY.md` updated inline whenever a new domain term crystallizes.
- Record an ADR in `docs/adr/` only when a decision is hard to reverse, surprising without context, and involves a real trade-off.
- Prefer compile-time guarantees (strong Rust/Kotlin types, `serde` / `kotlinx.serialization` schemas) over runtime validation alone.
