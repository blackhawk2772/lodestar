package dev.lodestar.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdaptiveGpsCadenceTest {
    private val origin = GeoPoint(latDeg = 37.7749, lngDeg = -122.4194)
    // ~1.1m north (below 3m displacement threshold)
    private val tinyMove = GeoPoint(latDeg = 37.77491, lngDeg = -122.4194)
    // ~5.5m north (above 3m displacement threshold)
    private val realMove = GeoPoint(latDeg = 37.77495, lngDeg = -122.4194)

    @Test
    fun selectsExpectedGpsRequestProfilesForDeviceStates() {
        val cadence = AdaptiveGpsCadence()

        val movingActive = cadence.currentProfile(
            CadenceDeviceState(isMoving = true, isBackgrounded = false, isLowBattery = false),
        )
        assertEquals(CadenceMode.MOVING_ACTIVE, movingActive.mode)
        assertTrue(movingActive.minIntervalMs in 3_000L..5_000L)
        assertEquals(3f, movingActive.minDistanceMeters)

        val stationary = cadence.currentProfile(
            CadenceDeviceState(isMoving = false, isBackgrounded = false, isLowBattery = false),
        )
        assertEquals(CadenceMode.STATIONARY_OR_BACKGROUND, stationary.mode)
        assertTrue(stationary.minIntervalMs in 15_000L..30_000L)

        val backgrounded = cadence.currentProfile(
            CadenceDeviceState(isMoving = true, isBackgrounded = true, isLowBattery = false),
        )
        assertEquals(CadenceMode.STATIONARY_OR_BACKGROUND, backgrounded.mode)
        assertTrue(backgrounded.minIntervalMs in 15_000L..30_000L)

        val lowBattery = cadence.currentProfile(
            CadenceDeviceState(isMoving = true, isBackgrounded = false, isLowBattery = true),
        )
        assertEquals(CadenceMode.LOW_BATTERY, lowBattery.mode)
        assertEquals(60_000L, lowBattery.minIntervalMs)
    }

    @Test
    fun movingActiveEnforcesMinIntervalDisplacementFilterAnd30sHeartbeat() {
        val cadence = AdaptiveGpsCadence()
        val moving = CadenceDeviceState(isMoving = true, isBackgrounded = false, isLowBattery = false)

        // First Position always publishes
        assertTrue(cadence.shouldPublish(origin, elapsedRealtimeMs = 1_000L, state = moving))

        // Too soon (2s later) even with >3m displacement -> suppressed
        assertFalse(cadence.shouldPublish(realMove, elapsedRealtimeMs = 3_000L, state = moving))

        // 4s later but <3m displacement -> suppressed
        assertFalse(cadence.shouldPublish(tinyMove, elapsedRealtimeMs = 5_000L, state = moving))

        // 4s later with >=3m displacement -> published
        assertTrue(cadence.shouldPublish(realMove, elapsedRealtimeMs = 5_000L, state = moving))

        // 29s later with zero displacement -> suppressed
        assertFalse(cadence.shouldPublish(realMove, elapsedRealtimeMs = 34_000L, state = moving))

        // 30s heartbeat with zero displacement -> published
        assertTrue(cadence.shouldPublish(realMove, elapsedRealtimeMs = 35_000L, state = moving))
    }

    @Test
    fun stationaryBackgroundAndLowBatteryEnforceSlowerCadenceIntervals() {
        val cadence = AdaptiveGpsCadence()
        val stationary = CadenceDeviceState(isMoving = false, isBackgrounded = false, isLowBattery = false)
        val lowBattery = CadenceDeviceState(isMoving = true, isBackgrounded = false, isLowBattery = true)

        assertTrue(cadence.shouldPublish(origin, elapsedRealtimeMs = 0L, state = stationary))
        // 10s later -> suppressed in stationary/background mode (15-30s)
        assertFalse(cadence.shouldPublish(realMove, elapsedRealtimeMs = 10_000L, state = stationary))
        // 20s later -> published
        assertTrue(cadence.shouldPublish(realMove, elapsedRealtimeMs = 20_000L, state = stationary))

        // Low battery requires 60s between updates
        assertFalse(cadence.shouldPublish(origin, elapsedRealtimeMs = 79_000L, state = lowBattery))
        assertTrue(cadence.shouldPublish(origin, elapsedRealtimeMs = 80_000L, state = lowBattery))

        // Reset clears prior publish history so the next Position publishes immediately
        cadence.reset()
        assertTrue(cadence.shouldPublish(origin, elapsedRealtimeMs = 81_000L, state = lowBattery))
    }

    @Test
    fun classifiesMovingSpeedThresholdAndInvalidValues() {
        assertFalse(AdaptiveGpsCadence.isMovingSpeed(null))
        assertFalse(AdaptiveGpsCadence.isMovingSpeed(Double.NaN))
        assertFalse(AdaptiveGpsCadence.isMovingSpeed(Double.POSITIVE_INFINITY))
        assertFalse(AdaptiveGpsCadence.isMovingSpeed(0.79))
        assertTrue(AdaptiveGpsCadence.isMovingSpeed(0.8))
        assertTrue(AdaptiveGpsCadence.isMovingSpeed(5.0))
    }
}
