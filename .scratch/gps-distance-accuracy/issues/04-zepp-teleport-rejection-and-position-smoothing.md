# 04: Zepp OS teleport rejection and position smoothing

**What to build:** Zepp OS watch **Participants** pass incoming GNSS **Positions** through an impossible-speed outlier gate and lightweight accuracy-weighted Kalman smoothing before uploading and computing **Target** vectors, eliminating multipath distance spikes and fake course flips, verified with pure-JS unit tests.

**Blocked by:** None (can start immediately)

**Status:** resolved

- [x] First **Position** passes through verbatim
- [x] Rejects impossible-speed multipath teleports (`>= 30 m` jump implying `> 45 m/s`) with a 3-consecutive-rejection escape hatch
- [x] Accuracy-weighted Kalman filter damps noisy stationary jitter after a sharp lock and tracks moving fixes cleanly
- [x] Handles antimeridian longitude wraparound using shortest-arc delta
- [x] Wired into the Zepp app controller before updating self **Position**, deriving fallback course/speed, recording workouts, or uploading sync payloads; resets when sensors stop
- [x] Pure-JS unit tests cover filter behavior and controller integration
