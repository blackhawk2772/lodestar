# 03: Stream live Positions and render multi-target compass ring

**What to build:** Connected **Participants** stream their live GPS **Position** as typed JSON `PositionUpdate` frames over WebSocket; the backend validates bounds/rate limits, updates the in-memory **Position** map (tagged with `target_kind`), and broadcasts `PositionBroadcast` to peers. The Android app computes great-circle bearing, distance, and elevation delta in `:shared` and renders a live multi-marker compass ring with one-tap focus-lock on any **Target** (big directional arrow, distance, elevation delta).

**Blocked by:** 02: Join an Excursion by code and show live Participant roster

**Status:** ready-for-agent

- [ ] Backend accepts `PositionUpdate` frames (`v: 1` envelope), validates latitude/longitude bounds and per-session frame rate, stores latest **Position** in RAM with `target_kind: "participant"`, broadcasts `PositionBroadcast` to peers, and includes latest non-expired **Positions** in `Snapshot`
- [ ] Android `:shared` implements great-circle bearing, Haversine distance, and elevation delta math with pure JVM unit tests covering cardinal directions, poles/antimeridian wrap, and elevation signs
- [ ] Android `:app` renders a multi-marker compass dial (magnetometer heading) showing pips for all active **Targets**, with tap-to-focus showing a large arrow, distance, and elevation delta for the selected **Target**
- [ ] Backend HTTP+WS seam tests verify live `Position` fan-out between two clients, out-of-bounds rejection, and rate-limit enforcement
- [ ] Structured logs are verified to contain zero coordinates or session tokens
