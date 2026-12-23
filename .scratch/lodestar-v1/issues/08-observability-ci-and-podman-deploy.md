# 08: Observability, supply-chain CI, and rootless Podman deployment

**What to build:** Make Lodestar v1 production-ready on a single low-cost container with strict supply-chain and zero-PII guarantees. Add structured JSON `tracing` logs, Prometheus `/metrics` (including Cloudflare `CF-IPCountry` coarse country counts), `deny.toml` (`cargo deny` + `cargo audit`), a rootless multi-stage distroless Podman `Containerfile`, Fly.io manifest pinned strictly to 1 machine (`auto_stop_machines = "off"`), and SHA-pinned GitHub Actions CI.

**Blocked by:** 01: Create an Excursion and display shareable join code, 07: Host controls, Host auto-promotion, and TTL reaper

**Status:** ready-for-agent

- [x] Backend exposes Prometheus `/metrics` reporting active WebSockets, active/total **Excursions**, request/frame latencies, errors, and coarse country counters from `CF-IPCountry` (never logging or storing raw IPs, tokens, or coordinates)
- [x] `backend/deny.toml` enforces license, advisory, and source policies; `cargo audit` and `cargo deny check` pass cleanly with committed `Cargo.lock`
- [x] `deploy/Containerfile` builds a rootless multi-stage distroless/scratch OCI image pinned by SHA-256 base digest, running as non-root with read-only root filesystem, verified via `podman build` and local smoke test
- [x] `deploy/fly.toml` explicitly pins `min_machines_running = 1` and `auto_stop_machines = "off"` in a single region
- [x] GitHub Actions CI workflow (all actions pinned by full commit SHA) runs `cargo test`, `cargo clippy --all-targets -- -D warnings`, `cargo audit`, `cargo deny check`, Gradle `:shared` & `:app` tests, Android lint, debug APK build, and OCI container build
- [ ] Confirm green GitHub Actions CI run on `main` and complete first live single-machine Fly.io deploy smoke test
- [ ] `README.md` and `AGENTS.md` `Commands` sections are updated with the exact working local dev/test/build commands
