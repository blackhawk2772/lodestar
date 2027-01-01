package dev.lodestar.shared

/**
 * Two-stage **Position** filter combining impossible-speed multipath teleport rejection
 * with a lightweight accuracy-weighted position Kalman filter (`R = sigma^2`, `Q` scaled
 * by elapsed time and motion).
 *
 * Includes a 3-consecutive-rejection escape hatch so real relocations (e.g. exiting a
 * tunnel or ferry ride) never deadlock the filter.
 */
class PositionFilter(
    private val maxPlausibleSpeedMps: Double = 45.0,
    private val minTeleportDistanceMeters: Double = 30.0,
    private val maxConsecutiveRejections: Int = 3,
    private val defaultAccuracyMeters: Double = 15.0,
    private val minAccuracyMeters: Double = 3.0,
    private val maxAccuracyMeters: Double = 150.0,
    private val stationarySpeedThresholdMps: Double = 0.8,
    private val stationaryProcessSpeedMps: Double = 0.5,
    private val defaultMovingProcessSpeedMps: Double = 3.0,
) {
    private var initialized: Boolean = false
    private var latDeg: Double = 0.0
    private var lngDeg: Double = 0.0
    private var varianceM2: Double = 0.0
    private var lastElapsedMs: Long = Long.MIN_VALUE
    private var consecutiveRejections: Int = 0

    fun filter(
        position: GeoPoint,
        accuracyMeters: Double?,
        speedMps: Double?,
        elapsedRealtimeMs: Long,
    ): GeoPoint? {
        val sigma = normalizeAccuracy(accuracyMeters)
        if (!initialized) {
            initializeTo(position, sigma, elapsedRealtimeMs)
            return position
        }

        val dtSec = ((elapsedRealtimeMs - lastElapsedMs) / 1_000.0).coerceAtLeast(0.0)
        if (dtSec > 0.0) {
            val jumpMeters = Geospatial.distanceMeters(GeoPoint(latDeg, lngDeg), position)
            val impliedSpeedMps = jumpMeters / dtSec
            if (jumpMeters >= minTeleportDistanceMeters && impliedSpeedMps > maxPlausibleSpeedMps) {
                consecutiveRejections += 1
                if (consecutiveRejections < maxConsecutiveRejections) {
                    return null
                }
                initializeTo(position, sigma, elapsedRealtimeMs)
                return position
            }
        }

        consecutiveRejections = 0

        val qMps = if (speedMps != null && speedMps.isFinite() && speedMps < stationarySpeedThresholdMps) {
            stationaryProcessSpeedMps
        } else {
            val movingSpeed = speedMps?.takeIf { it.isFinite() && it >= 0.0 } ?: defaultMovingProcessSpeedMps
            maxOf(movingSpeed, defaultMovingProcessSpeedMps)
        }

        // Predict step: variance grows linearly with dt * qMps^2.
        varianceM2 += dtSec * qMps * qMps

        // Update step: weight measurement against predicted variance.
        val r = sigma * sigma
        val gain = varianceM2 / (varianceM2 + r)
        latDeg += gain * (position.latDeg - latDeg)
        lngDeg = wrapLongitude(lngDeg + gain * shortestLngDelta(lngDeg, position.lngDeg))
        varianceM2 = (1.0 - gain) * varianceM2
        lastElapsedMs = elapsedRealtimeMs

        return GeoPoint(
            latDeg = latDeg,
            lngDeg = lngDeg,
            altMeters = position.altMeters,
        )
    }

    fun reset() {
        initialized = false
        latDeg = 0.0
        lngDeg = 0.0
        varianceM2 = 0.0
        lastElapsedMs = Long.MIN_VALUE
        consecutiveRejections = 0
    }

    private fun initializeTo(position: GeoPoint, sigma: Double, elapsedRealtimeMs: Long) {
        initialized = true
        latDeg = position.latDeg
        lngDeg = position.lngDeg
        varianceM2 = sigma * sigma
        lastElapsedMs = elapsedRealtimeMs
        consecutiveRejections = 0
    }

    private fun normalizeAccuracy(accuracyMeters: Double?): Double {
        val raw = accuracyMeters?.takeIf { it.isFinite() && it > 0.0 } ?: defaultAccuracyMeters
        return raw.coerceIn(minAccuracyMeters, maxAccuracyMeters)
    }

    private fun shortestLngDelta(fromLng: Double, toLng: Double): Double {
        var delta = (toLng - fromLng) % 360.0
        if (delta > 180.0) delta -= 360.0
        if (delta <= -180.0) delta += 360.0
        return delta
    }

    private fun wrapLongitude(lng: Double): Double {
        var wrapped = ((lng + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        if (wrapped == -180.0) wrapped = 180.0
        return wrapped
    }
}
