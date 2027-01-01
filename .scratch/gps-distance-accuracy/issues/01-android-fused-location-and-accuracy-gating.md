# 01: Android & Wear OS fused location and tiered accuracy gating

**What to build:** Android phone and Wear OS **Participants** get faster first fixes and less stationary/indoor drift by preferring Android's framework `FUSED_PROVIDER` (`QUALITY_HIGH_ACCURACY` on API 31+, zero Play Services, with `GPS_PROVIDER` fallback), tightening the steady-state accuracy gate (`<= 35 m` once locked, allowing up to `150 m` only during cold start without overwriting a recent sharp fix), and rejecting stale/out-of-order monotonic fixes, verified with automated tests.

**Blocked by:** None (can start immediately)

**Status:** resolved

- [x] Prefers Android framework `FUSED_PROVIDER` with `QUALITY_HIGH_ACCURACY` on API 31+ (for both active updates and initial last-known lookup), falling back to `GPS_PROVIDER` (and `NETWORK_PROVIDER` only if `GPS_PROVIDER` fails)
- [x] Accepts sharp fixes (`<= 35 m`) and refreshes the good-lock retention window (`20 s`)
- [x] Rejects coarse fixes (`35.1..150 m` or missing accuracy) while a sharp fix was seen within `20 s`, while allowing them on cold start or after `> 20 s` without a sharp fix
- [x] Always rejects fixes with accuracy `> 150 m`, negative, `NaN`, or `Infinity`, and rejects out-of-order or duplicate monotonic timestamps
- [x] Clears gate state on stop/reset
- [x] Automated unit tests cover all gating rules and `:android-core:lintDebug` passes with zero warnings
