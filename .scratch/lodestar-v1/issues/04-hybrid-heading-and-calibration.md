# 04: Hybrid heading for bike-frame resilience and calibration prompt

**What to build:** Upgrade the Android compass heading pipeline in `:shared` and `:app` from raw magnetometer to **hybrid heading**: true-north geomagnetic declination correction when still or walking (< ~5 km/h), smooth blending into GPS course-over-ground when moving fast (≥ ~5 km/h) so bike frames do not throw off the arrow, and a subtle calibration prompt whenever magnetometer sensor accuracy drops.

**Blocked by:** 03: Stream live Positions and render multi-target compass ring

**Status:** ready-for-agent

- [ ] `:shared` applies geomagnetic declination correction to magnetic headings to produce true-north bearings
- [ ] `:shared` blends magnetometer heading smoothly into GPS course-over-ground when speed crosses ~5 km/h (with hysteresis/smoothing to avoid jitter around the threshold) and reverts cleanly when slowing down
- [ ] `:app` displays a non-intrusive figure-8 calibration prompt when Android reports low magnetometer accuracy and dismisses it once accuracy recovers
- [ ] Pure JVM unit tests in `:shared` verify stationary, transition, high-speed cycling, 359°↔1° wrap-around smoothing, and low-accuracy calibration trigger behavior using synthetic sensor streams
