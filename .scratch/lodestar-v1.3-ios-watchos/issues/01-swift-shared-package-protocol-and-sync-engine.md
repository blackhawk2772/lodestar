# 01: LodestarShared Swift Package (protocol, geospatial math, hybrid heading, sync loop)

**What to build:** Create the pure-Swift `LodestarShared` Swift Package under `apple/` with zero third-party dependencies, mirroring Kotlin `:shared` one-to-one: Crockford Base32 join-code normalization/formatting, display-name validation, `Codable` HTTP Sync protocol models (with redacted debug descriptions so coordinates and `session_token` are never logged), great-circle bearing/distance/elevation math, hybrid heading fusion, position staleness, adaptive GPS cadence controller, and the stateless `URLSession` HTTP Sync loop (`POST /v1/excursions/{id}/sync`, `unchanged` short-circuiting, jittered exponential backoff, `404` termination). Wire `swift test` into GitHub Actions CI on `ubuntu-latest`.

**Blocked by:** None (can start after `lodestar-v1` 10; recommended after v1.2 outdoor field testing)

**Status:** ready-for-agent

- [ ] `LodestarShared` compiles cleanly with zero external Swift package dependencies (Swift Standard Library + `Foundation` only)
- [ ] Protocol models cover Create, Join, Sync (`v: 1`, `since_revision`, `unchanged`), Leave, Rotate Code, Extend, and End, matching the Rust backend JSON contract and redacting coordinates and `session_token` in all string representations
- [ ] Geospatial bearing/distance/elevation math, Crockford Base32 normalization, hybrid heading fusion, position staleness, and adaptive GPS cadence match `:shared` behavior on shared test vectors
- [ ] HTTP Sync loop handles `unchanged: true`, immediate sync triggers (pause/resume, network recovery), jittered exponential backoff on transient errors, and immediate stop on `404`
- [ ] `swift test` runs against an injected fake HTTP transport and fake clock, and passes in GitHub Actions on `ubuntu-latest`
