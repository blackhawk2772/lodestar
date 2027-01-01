# 03: Garmin multi-band GNSS, fix-quality gating, and 64-bit distance precision

**What to build:** Garmin watch **Participants** request the highest supported GNSS mode via runtime capability checks (SatIQ → All-Systems L1+L5 → All-Systems L1 → GPS), prevent `QUALITY_POOR` 2D fixes from overwriting a recent `QUALITY_USABLE`/`QUALITY_GOOD` 3D lock, drop multipath teleports before syncing, and run distance/bearing math in 64-bit `Double` precision, verified by Monkey C unit tests.

**Blocked by:** None (can start immediately)

**Status:** resolved

- [x] Probes runtime GNSS configuration support in priority order: SatIQ → All-Systems L1+L5 → All-Systems L1 → `LOCATION_CONTINUOUS`
- [x] Accepts `QUALITY_GOOD` / `QUALITY_USABLE`, rejects `QUALITY_NOT_AVAILABLE` / `QUALITY_LAST_KNOWN`, and blocks `QUALITY_POOR` for `20 s` after a good/usable 3D lock while allowing it on cold start or after expiry
- [x] Drops multipath teleports (`>= 30 m` jump implying `> 45 m/s`) with a 3-consecutive-rejection escape hatch, never updating self **Position** or uploading rejected spikes
- [x] Uses 64-bit `Double` constants and arithmetic in core distance/bearing/heading/rounding math for sub-meter short-range precision
- [x] Resets quality and teleport filter state cleanly when leaving/clearing an **Excursion**
- [x] Monkey C build and unit tests pass
