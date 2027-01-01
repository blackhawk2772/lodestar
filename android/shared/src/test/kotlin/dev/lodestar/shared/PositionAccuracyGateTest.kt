package dev.lodestar.shared

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PositionAccuracyGateTest {

    @Test
    fun acceptsSharpPositionsAndRejectsCoarsePositionsWithinRetentionWindow() {
        val gate = PositionAccuracyGate(
            goodAccuracyMeters = 35.0,
            maxColdStartAccuracyMeters = 150.0,
            goodAccuracyRetentionMs = 20_000L,
        )

        assertTrue(gate.shouldAccept(accuracyMeters = 8.0, elapsedRealtimeMs = 1_000L))
        // Coarse Position (35.1..150 m) rejected while sharp lock is fresh (<= 20 s).
        assertFalse(gate.shouldAccept(accuracyMeters = 35.1, elapsedRealtimeMs = 5_000L))
        assertFalse(gate.shouldAccept(accuracyMeters = 120.0, elapsedRealtimeMs = 21_000L))
        // After > 20 s without a sharp Position, coarse <= 150 m is allowed again.
        assertTrue(gate.shouldAccept(accuracyMeters = 120.0, elapsedRealtimeMs = 21_001L))
        // Sharp Position at boundary 35.0 m is accepted and refreshes retention window.
        assertTrue(gate.shouldAccept(accuracyMeters = 35.0, elapsedRealtimeMs = 25_000L))
        assertFalse(gate.shouldAccept(accuracyMeters = 60.0, elapsedRealtimeMs = 30_000L))
    }

    @Test
    fun allowsCoarseOrMissingAccuracyDuringColdStartOnly() {
        val gate = PositionAccuracyGate()

        assertTrue(gate.shouldAccept(accuracyMeters = 140.0, elapsedRealtimeMs = 1_000L))
        assertTrue(gate.shouldAccept(accuracyMeters = null, elapsedRealtimeMs = 2_000L))
        assertTrue(gate.shouldAccept(accuracyMeters = 12.0, elapsedRealtimeMs = 3_000L))
        assertFalse(gate.shouldAccept(accuracyMeters = null, elapsedRealtimeMs = 4_000L))
        // Past 20 s retention window, null accuracy is permitted again.
        assertTrue(gate.shouldAccept(accuracyMeters = null, elapsedRealtimeMs = 23_001L))
    }

    @Test
    fun alwaysRejectsInvalidOrOverCeilingAccuracy() {
        val gate = PositionAccuracyGate()

        assertFalse(gate.shouldAccept(accuracyMeters = 150.1, elapsedRealtimeMs = 1_000L))
        assertFalse(gate.shouldAccept(accuracyMeters = -1.0, elapsedRealtimeMs = 2_000L))
        assertFalse(gate.shouldAccept(accuracyMeters = Double.NaN, elapsedRealtimeMs = 3_000L))
        assertFalse(gate.shouldAccept(accuracyMeters = Double.POSITIVE_INFINITY, elapsedRealtimeMs = 4_000L))
        assertFalse(gate.shouldAccept(accuracyMeters = Double.NEGATIVE_INFINITY, elapsedRealtimeMs = 5_000L))
    }

    @Test
    fun rejectsOutOfOrderOrDuplicateMonotonicTimestamps() {
        val gate = PositionAccuracyGate()

        assertTrue(gate.shouldAccept(accuracyMeters = 5.0, elapsedRealtimeMs = 10_000L))
        assertFalse(gate.shouldAccept(accuracyMeters = 4.0, elapsedRealtimeMs = 10_000L))
        assertFalse(gate.shouldAccept(accuracyMeters = 4.0, elapsedRealtimeMs = 9_999L))
        assertTrue(gate.shouldAccept(accuracyMeters = 4.0, elapsedRealtimeMs = 10_001L))
    }

    @Test
    fun resetClearsRetentionAndTimestampState() {
        val gate = PositionAccuracyGate()

        assertTrue(gate.shouldAccept(accuracyMeters = 5.0, elapsedRealtimeMs = 50_000L))
        assertFalse(gate.shouldAccept(accuracyMeters = 90.0, elapsedRealtimeMs = 51_000L))

        gate.reset()

        assertTrue(gate.shouldAccept(accuracyMeters = 90.0, elapsedRealtimeMs = 1_000L))
    }
}
