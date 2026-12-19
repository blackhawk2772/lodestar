# Lodestar

> A compass-first mobile (and future standalone smartwatch) app that points you toward your friends during outdoor activities — built for 10-second onboarding, privacy, battery life, and ultra-low-cost scale.

## Overview

**Lodestar** replaces cluttered maps with a fast, glanceable compass dial. Open the app, pick a display name, and create or join a time-bounded **Excursion** (bike ride, hike, excursion) via a 6-character invite code to share live **Positions** reciprocally with up to 30 **Participants**.

- **Zero-PII & pure-RAM ephemeral**: No accounts, no database, and no external cache in v1. All active **Excursions** and live **Positions** live strictly in RAM inside a single Rust container and vanish on expiry.
- **Outdoor-ready**: Hybrid heading (magnetometer + GPS course-over-ground for bikes), adaptive GPS cadence, and graceful offline staleness.
- **Ultra-low-cost & portable**: Single rootless **Podman** OCI container running Rust (`axum` + `tokio`) with typed JSON over WebSockets — handles 10,000+ concurrent connections on one small Fly.io machine or Linux VPS.

## Key Docs

- [Vision & Scope](docs/VISION.md) — Goals, target users, non-goals, v1 MVP scope, and roadmap
- [Architecture](docs/ARCHITECTURE.md) — System design, tech stack, in-memory model, security, and deployment
- [Glossary](GLOSSARY.md) — Canonical domain terminology
- [ADRs](docs/adr/) — Architecture Decision Records
- [AGENTS.md](AGENTS.md) — Guidelines and supply-chain rules for AI agents

## Repository Layout

```text
backend/    # Single-binary Rust backend (Axum, Tokio, Serde, in-memory hub)
android/    # Native Kotlin project (:shared, :app phone; :wear standalone in v1.1)
deploy/     # Rootless Podman Containerfile and deployment configs
docs/       # Vision, Architecture, and ADRs
```

## Getting Started

*TBD — Prerequisites (Rust toolchain, Podman, Android Studio / JDK), local run instructions, and dev commands will be added once the initial project skeleton is scaffolded.*

## Development

*TBD — Build, test, lint, `cargo audit` / `cargo deny`, and container build workflows.*
