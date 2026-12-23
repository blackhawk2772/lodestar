# 01: Sync endpoint and live compass loop

**What to build:** Expand the backend with `POST /v1/excursions/{id}/sync` (supporting optional **Position** upload, monotonic `revision`, `since_revision` `unchanged` short-circuit, `last_seen_at` online presence, and per-session rate limiting) alongside the existing WebSocket endpoint, and switch the Android phone's live compass and `ExcursionService` foreground loop to sync over HTTPS instead of WebSockets — including adaptive cadence, immediate sync on network recovery, stale **Target** aging, and clean stop on `404 ExcursionNotFound`.

**Blocked by:** None (can start immediately).

**Status:** done

- [x] `POST /v1/excursions/{id}/sync` authenticates via Bearer `session_token`, validates and stores an optional **Position**, increments the **Excursion** `revision` on state change, and returns the compact **Target** list (or `unchanged: true` when `since_revision` matches)
- [x] Online/offline status for each **Participant** is computed from `last_seen_at` (online within the active window, stale afterward, evicted after the 45-minute disconnect grace window)
- [x] Per-session sync rate limiting rejects abusive rapid polling with `429 RateLimited` while allowing normal 3–5s adaptive syncs and immediate recovery syncs
- [x] Android `:shared` sync client and `ExcursionService` publish **Positions** and update the live compass ring over `POST /sync` with adaptive cadence (3–5s moving, 15–30s stationary, 60s low-battery), immediate sync on `NetworkCallback` recovery, jittered backoff on transient errors, and clean termination on `404`
- [x] Backend integration tests (`cargo test`, `clippy`) and Android checks (`:shared:test`, `:app:lintDebug`, `:app:assembleDebug`) pass with existing WebSocket callers still green
