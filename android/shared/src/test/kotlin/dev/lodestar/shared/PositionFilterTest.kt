package dev.lodestar.shared

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PositionFilterTest {

    @Test
    fun firstPositionPassesThroughVerbatimIncludingAltitude() {
        val filter = PositionFilter()
        val first = GeoPoint(37.7749, -122.4194, altMeters = 42.5)

        val result = filter.filter(
            position = first,
            accuracyMeters = 8.0,
            speedMps = 0.0,
            elapsedRealtimeMs = 1_000L,
        )

        assertEquals(first, result)
    }

    @Test
    fun rejectsImpossibleSpeedTeleportWithoutCorruptingStateAndResetsAfterThreeRejections() {
        val filter = PositionFilter()
        val origin = GeoPoint(37.7749, -122.4194, altMeters = 10.0)
        assertNotNull(filter.filter(origin, accuracyMeters = 5.0, speedMps = 0.0, elapsedRealtimeMs = 1_000L))

        // ~500 m jump in 2 s (~250 m/s >> 45 m/s) is a multipath teleport.
        val spike = GeoPoint(37.7794, -122.4194, altMeters = 10.0)
        assertNull(filter.filter(spike, accuracyMeters = 10.0, speedMps = 0.0, elapsedRealtimeMs = 3_000L))

        // A valid fix near origin stays near origin (state was not corrupted by spike).
        val valid = filter.filter(
            GeoPoint(37.77491, -122.4194, altMeters = 10.0),
            accuracyMeters = 5.0,
            speedMps = 0.0,
            elapsedRealtimeMs = 4_000L,
        )
        assertNotNull(valid)
        assertTrue(Geospatial.distanceMeters(origin, valid) < 5.0)

        // Escape hatch: 3 consecutive rejected jumps reset and accept the new position.
        val relocated = GeoPoint(37.7850, -122.4194, altMeters = 15.0)
        assertNull(filter.filter(relocated, accuracyMeters = 5.0, speedMps = 0.0, elapsedRealtimeMs = 6_000L))
        assertNull(filter.filter(relocated, accuracyMeters = 5.0, speedMps = 0.0, elapsedRealtimeMs = 7_000L))
        val accepted = filter.filter(relocated, accuracyMeters = 5.0, speedMps = 0.0, elapsedRealtimeMs = 8_000L)
        assertEquals(relocated, accepted)
    }

    @Test
    fun stationaryAccuracyWeightingDampsNoisyJitterButConvergesOnSharpMove() {
        val filter = PositionFilter()
        val origin = GeoPoint(37.7749, -122.4194)
        assertNotNull(filter.filter(origin, accuracyMeters = 4.0, speedMps = 0.0, elapsedRealtimeMs = 1_000L))

        // Noisy 40 m fix ~15 m North while stationary should be heavily damped (< 2 m).
        val jitter = GeoPoint(37.775035, -122.4194)
        val damped = filter.filter(jitter, accuracyMeters = 40.0, speedMps = 0.0, elapsedRealtimeMs = 3_000L)
        assertNotNull(damped)
        assertTrue(
            Geospatial.distanceMeters(origin, damped) < 2.0,
            "Expected noisy stationary jitter to stay within 2 m of origin, got ${Geospatial.distanceMeters(origin, damped)}",
        )

        // Real sharp 4 m fixes at the moved location converge quickly.
        val moved = GeoPoint(37.77508, -122.4194)
        var latest = damped
        for (i in 1..6) {
            latest = assertNotNull(
                filter.filter(moved, accuracyMeters = 4.0, speedMps = 1.5, elapsedRealtimeMs = 3_000L + i * 2_000L),
            )
        }
        assertTrue(
            Geospatial.distanceMeters(moved, latest) < 3.0,
            "Expected sharp fixes to converge within 3 m, got ${Geospatial.distanceMeters(moved, latest)}",
        )
    }

    @Test
    fun movingParticipantTracksForwardResponsively() {
        val filter = PositionFilter()
        val startLat = 37.7749
        val lng = -122.4194
        // ~6 m/s northward ≈ 0.0000539 deg/s.
        val stepLatPerSec = 6.0 / 111_195.0
        var latest = assertNotNull(
            filter.filter(GeoPoint(startLat, lng), accuracyMeters = 5.0, speedMps = 6.0, elapsedRealtimeMs = 0L),
        )
        for (sec in 2..20 step 2) {
            val raw = GeoPoint(startLat + stepLatPerSec * sec, lng)
            latest = assertNotNull(
                filter.filter(raw, accuracyMeters = 5.0, speedMps = 6.0, elapsedRealtimeMs = sec * 1_000L),
            )
        }
        val trueEnd = GeoPoint(startLat + stepLatPerSec * 20, lng)
        assertTrue(
            Geospatial.distanceMeters(trueEnd, latest) < 10.0,
            "Expected moving filter to stay within 10 m lag, got ${Geospatial.distanceMeters(trueEnd, latest)}",
        )
    }

    @Test
    fun antimeridianWrapsShortestArc() {
        val filter = PositionFilter()
        val west = GeoPoint(0.0, 179.9999)
        assertNotNull(filter.filter(west, accuracyMeters = 5.0, speedMps = 5.0, elapsedRealtimeMs = 1_000L))

        val east = GeoPoint(0.0, -179.9999)
        val wrapped = assertNotNull(
            filter.filter(east, accuracyMeters = 5.0, speedMps = 5.0, elapsedRealtimeMs = 6_000L),
        )
        assertTrue(abs(wrapped.lngDeg) > 179.9, "Expected longitude near ±180°, got ${wrapped.lngDeg}")
    }

    @Test
    fun resetClearsFilterState() {
        val filter = PositionFilter()
        val origin = GeoPoint(37.7749, -122.4194)
        assertNotNull(filter.filter(origin, accuracyMeters = 5.0, speedMps = 0.0, elapsedRealtimeMs = 1_000L))

        filter.reset()

        val far = GeoPoint(40.7128, -74.0060, altMeters = 30.0)
        assertEquals(far, filter.filter(far, accuracyMeters = 5.0, speedMps = 0.0, elapsedRealtimeMs = 2_000L))
    }
}
