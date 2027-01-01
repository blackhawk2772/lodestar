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
        assertEquals(CadenceMode.STATIONARY_FOREGROUND, stationary.mode)
        assertEquals(10_000L, stationary.minIntervalMs)

        val backgrounded = cadence.currentProfile(
            CadenceDeviceState(isMoving = true, isBackgrounded = true, isLowBattery = false),
        )
        assertEquals(CadenceMode.BACKGROUND, backgrounded.mode)
        assertEquals(20_000L, backgrounded.minIntervalMs)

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
        val backgrounded = CadenceDeviceState(isMoving = false, isBackgrounded = true, isLowBattery = false)
        val lowBattery = CadenceDeviceState(isMoving = true, isBackgrounded = false, isLowBattery = true)

        assertTrue(cadence.shouldPublish(origin, elapsedRealtimeMs = 0L, state = stationary))
        // 9s later -> suppressed in foreground stationary mode (10s)
        assertFalse(cadence.shouldPublish(realMove, elapsedRealtimeMs = 9_000L, state = stationary))
        // 10s later -> published
        assertTrue(cadence.shouldPublish(realMove, elapsedRealtimeMs = 10_000L, state = stationary))

        // Background mode requires 20s between updates
        assertFalse(cadence.shouldPublish(origin, elapsedRealtimeMs = 29_000L, state = backgrounded))
        assertTrue(cadence.shouldPublish(origin, elapsedRealtimeMs = 30_000L, state = backgrounded))

        // Low battery requires 60s between updates
        assertFalse(cadence.shouldPublish(origin, elapsedRealtimeMs = 89_000L, state = lowBattery))
        assertTrue(cadence.shouldPublish(origin, elapsedRealtimeMs = 90_000L, state = lowBattery))

        // Reset clears prior publish history so the next Position publishes immediately
        cadence.reset()
        assertTrue(cadence.shouldPublish(origin, elapsedRealtimeMs = 91_000L, state = lowBattery))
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
