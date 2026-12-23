# Vision & Scope

## Problem Statement

During group outdoor activities — bike rides, hikes, trail runs, and excursions — friends constantly spread out along trails, intersections, or climbs. Existing location-sharing tools are map-heavy, battery-hungry, require unlocking a phone to pan and zoom, and often retain invasive location histories. **Lodestar** turns a phone (and in v1.1, a standalone smartwatch) into a fast, glanceable **compass** that points directly to your friends (and, in the future, hardware trackers) with distance and elevation context, while keeping all location data strictly ephemeral in memory and collecting zero PII.

## Target Users

- **Primary**: Sporty, outdoors-oriented people (cyclists, hikers, trail runners, excursion groups) who want a glanceable, zero-friction way to locate companions without staring at a map.
- **Secondary (Future)**: Pet owners and outdoor enthusiasts who want to point their compass toward hardware trackers (e.g., pet collars or gear trackers).
- **Scale Target**: Public SaaS designed to comfortably handle **10,000 concurrent active users** on a single high-efficiency Rust container at minimal server cost.

## Core Goals

1. **10-second trailhead onboarding**: No accounts, no signup forms — open the app, pick a display name, and create or join an **Excursion** via a short-lived 6-character invite code or link.
2. **Glanceable compass-first UX**: Multi-marker compass ring with one-tap focus-lock onto a single **Target** (big directional arrow, distance, elevation delta, and staleness).
3. **Absolute privacy & zero-PII by construction**: No database in v1, no accounts, no passwords, no emails, no credit cards, no stored IPs, and strictly in-memory ephemeral **Positions** with short TTLs.
4. **Outdoor reliability & battery efficiency**: Adaptive GPS cadence, hybrid heading (magnetometer + GPS course-over-ground for bike-frame resilience), and graceful staleness in cellular dead zones.
5. **Ultra-low-cost, high-performance SaaS**: Single self-contained Rust container (rootless Podman OCI) running for a few euros/month on Fly.io with zero-lock-in portability to a Linux VPS.
6. **Conservative supply chain**: Strictly mainstream, actively maintained dependencies with automated auditing and typosquatting prevention.

## Non-Goals (Out of Scope for v1)

- **Map view / turn-by-turn navigation**: v1 is strictly compass-only.
- **User accounts, friend lists, and PostgreSQL**: Deferred to v2 to keep v1 frictionless and zero-PII.
- **Wear OS standalone app**: Sequenced for v1.1 right after Android phone validates the compass/sensor loop (reusing `:shared`).
- **iOS, watchOS, Garmin Connect IQ, and Zepp OS**: Deferred until Android phone (v1.0) and standalone Wear OS (v1.1) are validated.
- **Valkey / multi-node clustering**: Deferred until concurrency approaches single-node Rust limits (>10k–50k concurrent active **Participants**).
- **Historical GPS tracks / route replay**: **Positions** are strictly ephemeral in RAM.
- **Hardware tracker integrations**: The `Target` abstraction is built into v1, while concrete tracker integrations are deferred to v2.
- **Peer-to-peer / offline mesh networking**: Deferred beyond v1; v1 uses graceful staleness when offline.
- **Paid subscriptions / billing UI**: v1 launches as a free beta.
- **End-to-End Encryption (E2EE)**: v1 uses TLS in transit + pure RAM storage, with a versioned message envelope designed so E2EE can be layered on cleanly in v2.

## Core Capabilities (v1 MVP)

1. **Accountless Ephemeral Identity**: User-chosen display name + server-issued opaque 256-bit `session_token` per **Excursion** (zero accounts, zero server-side PII).
2. **Excursion Lifecycle**:
   - Create an **Excursion** as **Host** and share a 6-character **Crockford Base32** join code / invite link (unambiguous characters, e.g. `K7M-9PX`).
   - Rules: max **1 active Excursion** per device, max **30 Participants** per **Excursion**, automatic max-duration expiry (24h, extendable).
   - **Host** controls: rotate the join code or end the **Excursion** early. If the **Host** leaves, the earliest remaining **Participant** is auto-promoted to **Host** so the ride continues uninterrupted.
   - **Reciprocal visibility**: pausing location sharing (or revoking permission) immediately stops seeing other **Participants**; unpausing delivers a fresh `Snapshot` immediately.
   - Backend rate limiting on Excursion creation, failed join-code attempts (per-IP brute-force protection), and per-session HTTP sync rates.
3. **Live Compass (Android Phone v1)**:
   - Multi-marker compass bezel with focus-lock on one **Target** (arrow, distance, elevation delta, staleness age).
   - Hybrid heading (true-north declination-corrected magnetometer when still/walking, blended with GPS course-over-ground ≥ ~5 km/h, plus calibration prompt).
   - Adaptive GPS cadence (3–5s moving with ≥3m displacement filter + 30s heartbeat; 15–30s stationary/background; 60s low-battery) inside an Android Location Foreground Service so screen-off / pocket usage stays alive.
   - Graceful offline staleness (30–60m disconnect grace window keeping last-known **Position** + dimmed age indicator, with seamless reconnect via `session_token`).
4. **Privacy-Preserving Telemetry**: Non-PII Prometheus `/metrics` (active synced **Participants**, active/total Excursions, sync throughput/latency, durations, coarse country counts via Cloudflare `CF-IPCountry` header with raw IP discarded).

## Roadmap (Post-v1)

- **v1.1**: **Standalone Wear OS app** (reusing `:shared`, no companion phone app required) with on-watch Join/Create and minimal 2-screen watch UX (compass locked to max 1 **Target** at a time + scrollable **Participant** list with Pause Sharing / Leave; display-only Join Code when **Host**, no Host moderation, and no built-in Activity Recording since Wear OS multitasks with native fitness apps).
- **v1.2**: **Garmin Connect IQ** (CIQ 4.0+/System 5+) and **Zepp OS** (3.0+) standalone watch apps sharing the same `POST /v1/excursions/{id}/sync` protocol and minimal 2-screen watch UX, plus opt-in strictly-local `ActivityRecording` (single pause model; auto-save on Leave / **Excursion** end, confirm on manual exit; see [ADR 0004](adr/0004-cross-platform-watch-sync-and-scope.md)). Linked secondary read-only watch sessions and Bluetooth/Data Layer phone-to-watch handoff are deferred as future follow-ups.
- **v1.3**: Lightweight web fallback or native **iOS + watchOS** (Swift/SwiftUI) to support mixed-OS friend groups.
- **v2**: Optional zero-PII accounts & persistent friend lists (PostgreSQL + Google OIDC / Passkeys), user blocking, hardware **Target** integrations (pet/gear trackers), optional per-**Excursion** E2EE, Valkey horizontal scaling (if needed), and paid Pro tiers (Google Play Billing / Stripe).

## Constraints & Assumptions

- **Platform order**: Android phone first (`:shared` + `:app`), then standalone Wear OS (`:wear`), then Garmin Connect IQ & Zepp OS, then iOS/watchOS.
- **Hosting**: Single rootless Podman OCI container on Fly.io initially, portable to a Linux VPS (Podman + Quadlets + Caddy).
- **Supply chain**: Only mainstream, well-maintained technologies and dependencies; zero obscure crates/libraries.

## Success Criteria

- A group of friends can install the Android app, join an **Excursion** in under 15 seconds via a 6-character code, and point to each other on a real bike ride or hike.
- Compass arrow stays steady on a moving bike (hybrid heading) and recovers cleanly after cellular dead zones.
- Single Rust container sustains **10,000 concurrent active Participants** on modest resources at minimal monthly cost.
- Zero durable PII exists anywhere on the server.
