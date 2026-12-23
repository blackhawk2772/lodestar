# 04: Remove WebSockets and legacy broadcast fan-out

**What to build:** Contract the codebase by deleting the legacy WebSocket endpoint, `tokio::sync::broadcast` fan-out, WebSocket connection handles, WebSocket client/keepalive code in `:shared`, and WebSocket metrics/tests once zero callers remain — leaving one clean Pure HTTP Sync architecture across backend, Android, and simulator.

**Blocked by:** 02: Reciprocal pause and host sync state, 03: Simulated peer and observability over sync

**Status:** done

- [x] `GET /v1/excursions/{id}/ws`, `tokio::sync::broadcast` channels, and WebSocket connection handles/metrics are completely removed from the Rust backend
- [x] Legacy WebSocket client, 25s Ping/Pong keepalive, and WS event reducer code are removed from `:shared` and `:app`
- [x] Unused WebSocket-only dependencies or feature flags (if any) are cleaned up while keeping `Cargo.lock` and Gradle verification metadata valid
- [x] Full validation suite passes: `cargo test --locked`, `cargo clippy --all-targets -- -D warnings`, `cargo fmt --check`, `cargo audit`, `cargo deny check`, Gradle `:shared:test :app:lintDebug :app:assembleDebug`, and `test_sim_peer`
