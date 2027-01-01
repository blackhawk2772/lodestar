package dev.lodestar.shared

enum class MagnetometerAccuracy {
    UNRELIABLE,
    LOW,
    MEDIUM,
    HIGH,
    ;

    val needsCalibration: Boolean
        get() = this == UNRELIABLE || this == LOW
}

enum class HeadingSource {
    MAGNETOMETER,
    BLENDED,
    GPS_COURSE,
}

data class HeadingState(
    val headingDeg: Double,
    val source: HeadingSource,
    val needsCalibration: Boolean,
)

/**
 * Unified platform-agnostic sensor event stream shared between Android phone (`:app`)
 * and standalone Wear OS (`:wear`). All timestamps use monotonic elapsed-realtime milliseconds.
 */
sealed interface DeviceSensorEvent {
    data class MagneticHeading(
        val magneticAzimuthDeg: Double,
        val elapsedRealtimeMs: Long,
    ) : DeviceSensorEvent

    data class MagnetometerAccuracyChanged(
        val accuracy: MagnetometerAccuracy,
    ) : DeviceSensorEvent

    data class PositionFix(
        val position: GeoPoint,
        val accuracyMeters: Double? = null,
        val courseDeg: Double? = null,
        val speedMps: Double? = null,
        val declinationDeg: Double? = null,
        val recordedAtIso: String,
        val elapsedRealtimeMs: Long,
    ) : DeviceSensorEvent
}

/**
 * Fuses magnetic azimuth (corrected to true north via geomagnetic declination) with GPS
 * course-over-ground when moving fast (~5 km/h+), with circular shortest-arc smoothing
 * and sample-rate-independent weight smoothing to prevent bike-frame interference and jitter.
 */
class HybridHeadingController(
    private val lowSpeedThresholdMps: Double = 1.0,
    private val highSpeedThresholdMps: Double = 2.0,
    private val smoothingAlpha: Double = 0.25,
    private val weightSmoothingAlpha: Double = 0.35,
    private val gpsCourseStaleMs: Long = 10_000L,
) {
    init {
        require(lowSpeedThresholdMps.isFinite() && lowSpeedThresholdMps >= 0.0) {
            "lowSpeedThresholdMps must be finite and >= 0"
        }
        require(highSpeedThresholdMps.isFinite() && highSpeedThresholdMps > lowSpeedThresholdMps) {
            "highSpeedThresholdMps must be finite and > lowSpeedThresholdMps"
        }
        require(smoothingAlpha.isFinite() && smoothingAlpha > 0.0 && smoothingAlpha <= 1.0) {
            "smoothingAlpha must be in (0, 1]"
        }
        require(weightSmoothingAlpha.isFinite() && weightSmoothingAlpha > 0.0 && weightSmoothingAlpha <= 1.0) {
            "weightSmoothingAlpha must be in (0, 1]"
        }
        require(gpsCourseStaleMs > 0L) {
            "gpsCourseStaleMs must be > 0"
        }
    }

    private var declinationDeg: Double = 0.0
    private var accuracy: MagnetometerAccuracy = MagnetometerAccuracy.HIGH
    private var lastTrueMagDeg: Double? = null
    private var lastGpsCourseDeg: Double? = null
    private var lastGpsSpeedMps: Double = 0.0
    private var lastGpsTimestampMs: Long = Long.MIN_VALUE
    private var gpsWeight: Double = 0.0
    private var smoothedHeadingDeg: Double? = null

    fun currentState(): HeadingState = HeadingState(
        headingDeg = smoothedHeadingDeg ?: 0.0,
        source = classifySource(gpsWeight),
        needsCalibration = accuracy.needsCalibration,
    )

    fun onSensorEvent(event: DeviceSensorEvent): HeadingState = when (event) {
        is DeviceSensorEvent.MagneticHeading ->
            onMagnetometerHeading(event.magneticAzimuthDeg, event.elapsedRealtimeMs)
        is DeviceSensorEvent.MagnetometerAccuracyChanged ->
            onMagnetometerAccuracyChanged(event.accuracy)
        is DeviceSensorEvent.PositionFix -> {
            if (event.declinationDeg != null) {
                onDeclinationChanged(event.declinationDeg)
            }
            if (event.speedMps != null) {
                onGpsMotion(event.speedMps, event.courseDeg, event.elapsedRealtimeMs)
            } else {
                currentState()
            }
        }
    }

    fun onDeclinationChanged(declinationDeg: Double) {
        if (!declinationDeg.isFinite()) return
        this.declinationDeg = declinationDeg
    }

    fun onMagnetometerAccuracyChanged(accuracy: MagnetometerAccuracy): HeadingState {
        this.accuracy = accuracy
        return currentState()
    }

    fun onMagnetometerHeading(magneticAzimuthDeg: Double, timestampMs: Long): HeadingState {
        if (!magneticAzimuthDeg.isFinite()) return currentState()
        val trueMag = Geospatial.normalizeDegrees360(magneticAzimuthDeg + declinationDeg)
        lastTrueMagDeg = trueMag
        // Only decay GPS weight on magnetometer ticks when GPS has gone stale;
        // normal speed-based weight transitions are driven by GPS fixes so high-rate
        // magnetometer streams (~15–50 Hz) cannot collapse speed smoothing.
        if (!isGpsFresh(timestampMs) && gpsWeight > 0.0) {
            stepGpsWeight(0.0)
        }
        return recomputeHeading(timestampMs)
    }

    fun onGpsMotion(
        speedMps: Double,
        courseOverGroundDeg: Double?,
        timestampMs: Long,
        declinationDeg: Double? = null,
    ): HeadingState {
        if (declinationDeg != null) {
            onDeclinationChanged(declinationDeg)
        }
        if (speedMps.isFinite()) {
            lastGpsSpeedMps = speedMps.coerceAtLeast(0.0)
        }
        if (courseOverGroundDeg != null && courseOverGroundDeg.isFinite()) {
            lastGpsCourseDeg = Geospatial.normalizeDegrees360(courseOverGroundDeg)
            lastGpsTimestampMs = timestampMs
        }

        val targetWeight = if (isGpsFresh(timestampMs)) {
            ((lastGpsSpeedMps - lowSpeedThresholdMps) / (highSpeedThresholdMps - lowSpeedThresholdMps))
                .coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        stepGpsWeight(targetWeight)
        return recomputeHeading(timestampMs)
    }

    fun reset() {
        declinationDeg = 0.0
        accuracy = MagnetometerAccuracy.HIGH
        lastTrueMagDeg = null
        lastGpsCourseDeg = null
        lastGpsSpeedMps = 0.0
        lastGpsTimestampMs = Long.MIN_VALUE
        gpsWeight = 0.0
        smoothedHeadingDeg = null
    }

    private fun isGpsFresh(nowMs: Long): Boolean {
        if (lastGpsCourseDeg == null || lastGpsTimestampMs == Long.MIN_VALUE) return false
        val age = nowMs - lastGpsTimestampMs
        return age in 0..gpsCourseStaleMs
    }

    private fun stepGpsWeight(targetWeight: Double) {
        gpsWeight += weightSmoothingAlpha * (targetWeight - gpsWeight)
        if (gpsWeight < 0.02) gpsWeight = 0.0
        if (gpsWeight > 0.98) gpsWeight = 1.0
    }

    private fun recomputeHeading(nowMs: Long): HeadingState {
        val effectiveWeight = if (isGpsFresh(nowMs)) gpsWeight else 0.0
        val fusedTarget = when {
            lastTrueMagDeg != null && lastGpsCourseDeg != null && effectiveWeight > 0.0 ->
                lerpAngleDegrees(lastTrueMagDeg!!, lastGpsCourseDeg!!, effectiveWeight)
            lastGpsCourseDeg != null && effectiveWeight > 0.0 -> lastGpsCourseDeg!!
            lastTrueMagDeg != null -> lastTrueMagDeg!!
            else -> return currentState()
        }

        smoothedHeadingDeg = smoothedHeadingDeg?.let { prev ->
            lerpAngleDegrees(prev, fusedTarget, smoothingAlpha)
        } ?: fusedTarget

        return currentState()
    }

    private fun classifySource(weight: Double): HeadingSource = when {
        weight <= 0.0 -> HeadingSource.MAGNETOMETER
        weight >= 1.0 -> HeadingSource.GPS_COURSE
        else -> HeadingSource.BLENDED
    }

    private fun lerpAngleDegrees(fromDeg: Double, toDeg: Double, factor: Double): Double {
        val delta = Geospatial.relativeBearingDegrees(toDeg, fromDeg)
        return Geospatial.normalizeDegrees360(fromDeg + delta * factor.coerceIn(0.0, 1.0))
    }
}
