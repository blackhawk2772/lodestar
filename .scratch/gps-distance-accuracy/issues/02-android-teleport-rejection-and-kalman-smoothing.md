# 02: Android & Wear OS teleport rejection and accuracy-weighted Kalman smoothing

**What to build:** Shared Android/Wear **Excursion** state filters incoming **Positions** through an impossible-speed outlier gate (dropping multipath spikes) and a lightweight accuracy-weighted Kalman filter (`R = accuracy²`, `Q` scaled by `Δt` and motion) before uploading and projecting **Target** vectors. Stationary drift stays pinned and noisy fixes stop distorting distances while moving **Participants** stay responsive, verified with synthetic stationary, multipath, and moving tests.

**Blocked by:** None (can start immediately)

**Status:** resolved

- [x] First **Position** passes through verbatim (preserving altitude)
- [x] Rejects impossible-speed multipath teleports (`>= 30 m` jump implying `> 45 m/s`) without corrupting filter state or uploading the spike
- [x] Escape hatch resets and accepts the new **Position** after 3 consecutive rejected jumps so tunnel exits / relocations never deadlock
- [x] Accuracy-weighted Kalman filter heavily damps noisy stationary jitter after a sharp lock and converges cleanly for sharp or moving fixes
- [x] Handles antimeridian longitude wraparound using shortest-arc delta
- [x] Wired into shared **Excursion** state before updating self **Position** or queuing sync uploads, and reset when leaving/resetting an **Excursion**
- [x] Automated unit tests cover filter math and end-to-end **Excursion** controller integration
