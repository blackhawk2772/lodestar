package dev.lodestar.shared

enum class CadenceMode {
    MOVING_ACTIVE,
    STATIONARY_FOREGROUND,
    BACKGROUND,
    LOW_BATTERY,
}

data class GpsRequestProfile(
    val mode: CadenceMode,
    val minIntervalMs: Long,
    val minDistanceMeters: Float,
)

data class CadenceDeviceState(
    val isMoving: Boolean,
    val isBackgrounded: Boolean,
    val isLowBattery: Boolean,
)

/**
 * Enforces battery-aware adaptive GPS cadence and displacement/heartbeat filtering:
 * - Moving + active: 3–5s interval (4s default) with >= 3m displacement filter + 30s heartbeat.
 * - Stationary + foreground: 10s interval.
 * - Backgrounded: 20s interval.
 * - Low-battery mode: 60s interval.
 */
class AdaptiveGpsCadence(
    private val movingMinIntervalMs: Long = 3_000L,
    private val movingRequestIntervalMs: Long = 4_000L,
    private val movingMinDisplacementMeters: Double = 3.0,
    private val movingHeartbeatMs: Long = 30_000L,
    private val stationaryForegroundIntervalMs: Long = 10_000L,
    private val backgroundIntervalMs: Long = 20_000L,
    private val lowBatteryIntervalMs: Long = 60_000L,
) {
    private var lastPublishedPosition: GeoPoint? = null
    private var lastPublishedElapsedMs: Long = Long.MIN_VALUE

    fun currentProfile(state: CadenceDeviceState): GpsRequestProfile = when {
        state.isLowBattery -> GpsRequestProfile(
            mode = CadenceMode.LOW_BATTERY,
            minIntervalMs = lowBatteryIntervalMs,
            minDistanceMeters = 0f,
        )
        state.isBackgrounded -> GpsRequestProfile(
            mode = CadenceMode.BACKGROUND,
            minIntervalMs = backgroundIntervalMs,
            minDistanceMeters = 0f,
        )
        !state.isMoving -> GpsRequestProfile(
            mode = CadenceMode.STATIONARY_FOREGROUND,
            minIntervalMs = stationaryForegroundIntervalMs,
            minDistanceMeters = 0f,
        )
        else -> GpsRequestProfile(
            mode = CadenceMode.MOVING_ACTIVE,
            minIntervalMs = movingRequestIntervalMs,
            minDistanceMeters = movingMinDisplacementMeters.toFloat(),
        )
    }

    fun shouldPublish(
        position: GeoPoint,
        elapsedRealtimeMs: Long,
        state: CadenceDeviceState,
    ): Boolean {
        val prevPosition = lastPublishedPosition
        if (prevPosition == null || lastPublishedElapsedMs == Long.MIN_VALUE) {
            recordPublish(position, elapsedRealtimeMs)
            return true
        }

        val elapsed = (elapsedRealtimeMs - lastPublishedElapsedMs).coerceAtLeast(0L)
        val shouldEmit = when (currentProfile(state).mode) {
            CadenceMode.LOW_BATTERY -> elapsed >= lowBatteryIntervalMs
            CadenceMode.BACKGROUND -> elapsed >= backgroundIntervalMs
            CadenceMode.STATIONARY_FOREGROUND -> elapsed >= stationaryForegroundIntervalMs
            CadenceMode.MOVING_ACTIVE -> {
                if (elapsed >= movingHeartbeatMs) {
                    true
                } else if (elapsed >= movingMinIntervalMs) {
                    Geospatial.distanceMeters(prevPosition, position) >= movingMinDisplacementMeters
                } else {
                    false
                }
            }
        }

        if (shouldEmit) {
            recordPublish(position, elapsedRealtimeMs)
        }
        return shouldEmit
    }

    fun reset() {
        lastPublishedPosition = null
        lastPublishedElapsedMs = Long.MIN_VALUE
    }

    private fun recordPublish(position: GeoPoint, elapsedRealtimeMs: Long) {
        lastPublishedPosition = position
        lastPublishedElapsedMs = elapsedRealtimeMs
    }

    companion object {
        const val MOVING_SPEED_THRESHOLD_MPS: Double = 0.8

        val DEFAULT_PROFILE: GpsRequestProfile = GpsRequestProfile(
            mode = CadenceMode.MOVING_ACTIVE,
            minIntervalMs = 4_000L,
            minDistanceMeters = 3f,
        )

        fun isMovingSpeed(speedMps: Double?): Boolean =
            speedMps != null && speedMps.isFinite() && speedMps >= MOVING_SPEED_THRESHOLD_MPS
    }
}
