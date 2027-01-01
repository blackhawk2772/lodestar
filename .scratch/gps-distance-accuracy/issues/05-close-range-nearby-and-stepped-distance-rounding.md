# 05: Close-range "Nearby" collapse and stepped distance rounding across all clients

**What to build:** Across Android phone, Wear OS, Garmin, and Zepp OS (backed by aligned golden test vectors), **Target** distances inside the GPS noise floor (`< 10 m`) display as `"Nearby"` instead of bouncing single-meter numbers, distances `10–99 m` round to `5 m` steps, `100–999 m` round to `10 m` steps (promoting `>= 995 m` to `"1.0 km"`), and `>= 1 km` round to `0.1 km`, with no `±Xm` clutter.

**Blocked by:** None (can start immediately)

**Status:** resolved

- [x] Clamps negative distances to `0` and displays `< 10 m` as `"Nearby"`
- [x] Rounds `10 .. < 100 m` to the nearest `5 m` step (half away from zero)
- [x] Rounds `100 .. < 1000 m` to the nearest `10 m` step (half away from zero), promoting `>= 995 m` to `"1.0 km"`
- [x] Rounds `>= 1000 m` to the nearest `0.1 km` (half away from zero)
- [x] Android `:shared`, Garmin, and Zepp OS all pass the exact same golden distance label vectors
- [x] Does not add `±Xm` uncertainty clutter to distance labels
