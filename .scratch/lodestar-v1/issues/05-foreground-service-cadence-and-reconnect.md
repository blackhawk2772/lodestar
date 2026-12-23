# 05: Location Foreground Service, adaptive cadence, and dead-zone reconnect

**What to build:** Make the Android app survive locked screens, jersey pockets, 6-hour rides, and cellular dead zones. Run GPS and the WebSocket inside an Android Location Foreground Service (`foregroundServiceType="location"`) with a persistent notification (**Open / Pause / Leave**), adaptive GPS cadence, 25s WebSocket Ping/Pong keepalives, `ConnectivityManager.NetworkCallback` jittered reconnect, a backend 30–60 minute disconnect grace window, dimmed staleness UI ("4m ago"), and clean `404 ExcursionNotFound` handling.

**Blocked by:** 03: Stream live Positions and render multi-target compass ring

**Status:** ready-for-agent

- [ ] Android `:app` runs `ExcursionService` (`foregroundServiceType="location"`, using `ACCESS_FINE_LOCATION` + `FOREGROUND_SERVICE_LOCATION`, no `ACCESS_BACKGROUND_LOCATION`) with a persistent notification exposing Open, Pause, and Leave actions
- [ ] `:shared` enforces adaptive GPS cadence (3–5s moving with ≥3m displacement filter + 30s heartbeat; 15–30s stationary/backgrounded; 60s low-battery) verified by JVM unit tests
- [ ] WebSocket client sends 25s Ping/Pong keepalives, reconnects automatically via `NetworkCallback` + jittered exponential backoff (1s → 30s cap) reusing `session_token`, and stops retrying cleanly on `404 ExcursionNotFound`
- [ ] Backend keeps disconnected **Participants** and their last-known **Position** alive during the 30–60 minute grace window and delivers a fresh `Snapshot` immediately on reconnect
- [ ] Compass UI displays dimmed **Target** markers and human-readable staleness age (e.g., "4m ago") when a peer's **Position** goes stale
- [ ] Backend seam tests (with injectable clock) verify disconnect grace survival, reconnect `Snapshot` delivery, and grace-window expiry
