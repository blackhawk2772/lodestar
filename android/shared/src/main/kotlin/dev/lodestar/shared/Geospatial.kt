package dev.lodestar.shared

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class GeoPoint(
    val latDeg: Double,
    val lngDeg: Double,
    val altMeters: Double? = null,
) {
    override fun toString(): String = "GeoPoint(lat=[REDACTED], lng=[REDACTED], alt=[REDACTED])"
}

data class TargetVector(
    val bearingDeg: Double,
    val distanceMeters: Double,
    val elevationDeltaMeters: Double?,
)

object Geospatial {
    private const val EARTH_RADIUS_METERS = 6_371_000.0

    /**
     * Computes initial forward great-circle bearing from [from] to [to] in degrees `[0.0, 360.0)`.
     * 0° = North, 90° = East, 180° = South, 270° = West.
     */
    fun bearingDegrees(from: GeoPoint, to: GeoPoint): Double {
        if (from.latDeg == to.latDeg && from.lngDeg == to.lngDeg) return 0.0
        if (from.latDeg >= 90.0 && to.latDeg < 90.0) return 180.0
        if (from.latDeg <= -90.0 && to.latDeg > -90.0) return 0.0

        val lat1 = from.latDeg.toRadians()
        val lat2 = to.latDeg.toRadians()
        val deltaLng = (to.lngDeg - from.lngDeg).toRadians()

        val y = sin(deltaLng) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(deltaLng)
        val rawDeg = atan2(y, x).toDegrees()
        return normalizeDegrees360(rawDeg)
    }

    /**
     * Computes great-circle distance between [from] and [to] in meters using the Haversine formula.
     */
    fun distanceMeters(from: GeoPoint, to: GeoPoint): Double {
        val lat1 = from.latDeg.toRadians()
        val lat2 = to.latDeg.toRadians()
        val deltaLat = (to.latDeg - from.latDeg).toRadians()
        val deltaLng = (to.lngDeg - from.lngDeg).toRadians()

        val sinHalfLat = sin(deltaLat / 2.0)
        val sinHalfLng = sin(deltaLng / 2.0)
        val a = sinHalfLat * sinHalfLat + cos(lat1) * cos(lat2) * sinHalfLng * sinHalfLng
        val clampedA = a.coerceIn(0.0, 1.0)
        val c = 2.0 * atan2(sqrt(clampedA), sqrt(1.0 - clampedA))
        return EARTH_RADIUS_METERS * c
    }

    /**
     * Returns `to.altMeters - from.altMeters` when both altitudes are present, otherwise null.
     */
    fun elevationDeltaMeters(from: GeoPoint, to: GeoPoint): Double? {
        val fromAlt = from.altMeters ?: return null
        val toAlt = to.altMeters ?: return null
        return toAlt - fromAlt
    }

    fun vectorTo(from: GeoPoint, to: GeoPoint): TargetVector = TargetVector(
        bearingDeg = bearingDegrees(from, to),
        distanceMeters = distanceMeters(from, to),
        elevationDeltaMeters = elevationDeltaMeters(from, to),
    )

    /**
     * Normalizes an angle to `[0.0, 360.0)`.
     */
    fun normalizeDegrees360(degrees: Double): Double {
        val mod = degrees % 360.0
        val positive = if (mod < 0.0) mod + 360.0 else mod
        return if (positive >= 360.0 || positive == -0.0) 0.0 else positive
    }

    /**
     * Computes signed relative bearing `(targetBearingDeg - deviceHeadingDeg)` in `(-180.0, 180.0]`.
     * Positive = clockwise (right of heading), Negative = counter-clockwise (left of heading).
     */
    fun relativeBearingDegrees(targetBearingDeg: Double, deviceHeadingDeg: Double): Double {
        var delta = (targetBearingDeg - deviceHeadingDeg) % 360.0
        if (delta > 180.0) delta -= 360.0
        if (delta <= -180.0) delta += 360.0
        return if (delta == -0.0) 0.0 else delta
    }

    fun formatDistance(distanceMeters: Double): String {
        val clamped = distanceMeters.coerceAtLeast(0.0)
        return when {
            clamped < 10.0 -> "Nearby"
            clamped < 100.0 -> "${(floor(clamped / 5.0 + 0.5).toInt()) * 5} m"
            clamped < 1_000.0 -> {
                val rounded = floor(clamped / 10.0 + 0.5).toInt() * 10
                if (rounded >= 1_000) "1.0 km" else "$rounded m"
            }
            else -> {
                val kmTenths = floor(clamped / 100.0 + 0.5).toInt()
                "${kmTenths / 10}.${kmTenths % 10} km"
            }
        }
    }

    fun formatElevationDelta(deltaMeters: Double): String {
        val rounded = deltaMeters.roundToInt()
        return when {
            rounded > 0 -> "▲ $rounded m"
            rounded < 0 -> "▼ ${abs(rounded)} m"
            else -> "↕ 0 m"
        }
    }

    private fun Double.toRadians(): Double = this * PI / 180.0
    private fun Double.toDegrees(): Double = this * 180.0 / PI
}
