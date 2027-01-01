package dev.lodestar.shared

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GeospatialTest {
    private fun assertApprox(expected: Double, actual: Double, tolerance: Double, label: String = "") {
        assertTrue(
            abs(expected - actual) <= tolerance,
            "Expected $expected ± $tolerance but got $actual ($label)",
        )
    }

    @Test
    fun bearingHandlesCardinalDirections() {
        val origin = GeoPoint(0.0, 0.0)
        assertApprox(0.0, Geospatial.bearingDegrees(origin, GeoPoint(1.0, 0.0)), 0.01, "North")
        assertApprox(90.0, Geospatial.bearingDegrees(origin, GeoPoint(0.0, 1.0)), 0.01, "East")
        assertApprox(180.0, Geospatial.bearingDegrees(origin, GeoPoint(-1.0, 0.0)), 0.01, "South")
        assertApprox(270.0, Geospatial.bearingDegrees(origin, GeoPoint(0.0, -1.0)), 0.01, "West")
        assertEquals(0.0, Geospatial.bearingDegrees(origin, origin))
    }

    @Test
    fun bearingAndDistanceWrapCleanlyAcrossAntimeridian() {
        val westOfLine = GeoPoint(0.0, 179.5)
        val eastOfLine = GeoPoint(0.0, -179.5)

        // Crossing 180° eastward is 90° East, ~111.19 km for 1 degree at equator
        assertApprox(90.0, Geospatial.bearingDegrees(westOfLine, eastOfLine), 0.01, "East across antimeridian")
        assertApprox(270.0, Geospatial.bearingDegrees(eastOfLine, westOfLine), 0.01, "West across antimeridian")
        assertApprox(111_195.0, Geospatial.distanceMeters(westOfLine, eastOfLine), 50.0, "1 deg at equator")
    }

    @Test
    fun bearingAndDistanceHandleNearPolarCoordinates() {
        val nearNorthPole = GeoPoint(89.9, 0.0)
        val acrossNorthPole = GeoPoint(89.9, 180.0)
        // Shortest path from (89.9, 0) to (89.9, 180) goes straight North over the North Pole (~22.24 km)
        assertApprox(0.0, Geospatial.bearingDegrees(nearNorthPole, acrossNorthPole), 0.01, "Over North Pole")
        assertApprox(22_239.0, Geospatial.distanceMeters(nearNorthPole, acrossNorthPole), 50.0, "Across North Pole")

        val nearSouthPole = GeoPoint(-89.9, 0.0)
        val acrossSouthPole = GeoPoint(-89.9, 180.0)
        assertApprox(180.0, Geospatial.bearingDegrees(nearSouthPole, acrossSouthPole), 0.01, "Over South Pole")

        // Exact poles: every direction from North Pole is South (180°), from South Pole is North (0°)
        assertApprox(180.0, Geospatial.bearingDegrees(GeoPoint(90.0, 0.0), GeoPoint(0.0, 90.0)), 0.01, "Exact North Pole")
        assertApprox(0.0, Geospatial.bearingDegrees(GeoPoint(-90.0, 0.0), GeoPoint(0.0, 90.0)), 0.01, "Exact South Pole")
    }

    @Test
    fun distanceMatchesWorkedExample() {
        // San Francisco (37.7749, -122.4194) to Oakland (37.8044, -122.2712) ~ 13.43 km
        val sf = GeoPoint(37.7749, -122.4194, altMeters = 15.0)
        val oakland = GeoPoint(37.8044, -122.2712, altMeters = 13.0)
        val vec = Geospatial.vectorTo(sf, oakland)
        assertApprox(13_430.0, vec.distanceMeters, 100.0, "SF to Oakland")
        assertApprox(75.8, vec.bearingDeg, 1.0, "SF to Oakland bearing")
        assertEquals(-2.0, vec.elevationDeltaMeters)
    }

    @Test
    fun elevationDeltaHandlesPositiveNegativeZeroAndMissing() {
        val base = GeoPoint(40.0, -105.0, altMeters = 1600.0)
        assertEquals(250.5, Geospatial.elevationDeltaMeters(base, GeoPoint(40.0, -105.0, altMeters = 1850.5)))
        assertEquals(-120.0, Geospatial.elevationDeltaMeters(base, GeoPoint(40.0, -105.0, altMeters = 1480.0)))
        assertEquals(0.0, Geospatial.elevationDeltaMeters(base, GeoPoint(40.0, -105.0, altMeters = 1600.0)))
        assertNull(Geospatial.elevationDeltaMeters(base, GeoPoint(40.0, -105.0, altMeters = null)))
        assertNull(Geospatial.elevationDeltaMeters(GeoPoint(40.0, -105.0, altMeters = null), base))
    }

    @Test
    fun relativeBearingWrapsToSignedRangeAndFormattersWork() {
        assertApprox(10.0, Geospatial.relativeBearingDegrees(5.0, 355.0), 0.001)
        assertApprox(-10.0, Geospatial.relativeBearingDegrees(355.0, 5.0), 0.001)
        assertApprox(180.0, Geospatial.relativeBearingDegrees(180.0, 0.0), 0.001)
        assertApprox(180.0, Geospatial.relativeBearingDegrees(0.0, 180.0), 0.001)

        assertEquals("Nearby", Geospatial.formatDistance(-5.0))
        assertEquals("Nearby", Geospatial.formatDistance(0.0))
        assertEquals("Nearby", Geospatial.formatDistance(4.2))
        assertEquals("Nearby", Geospatial.formatDistance(9.9))
        assertEquals("10 m", Geospatial.formatDistance(10.0))
        assertEquals("10 m", Geospatial.formatDistance(12.4))
        assertEquals("15 m", Geospatial.formatDistance(12.5))
        assertEquals("40 m", Geospatial.formatDistance(42.4))
        assertEquals("100 m", Geospatial.formatDistance(97.5))
        assertEquals("100 m", Geospatial.formatDistance(100.0))
        assertEquals("110 m", Geospatial.formatDistance(111.19))
        assertEquals("120 m", Geospatial.formatDistance(116.0))
        assertEquals("990 m", Geospatial.formatDistance(994.9))
        assertEquals("1.0 km", Geospatial.formatDistance(995.0))
        assertEquals("1.0 km", Geospatial.formatDistance(1_000.0))
        assertEquals("1.1 km", Geospatial.formatDistance(1_111.95))
        assertEquals("1.3 km", Geospatial.formatDistance(1_260.0))
        assertEquals("2.0 km", Geospatial.formatDistance(2_000.0))
        assertEquals("▲ 45 m", Geospatial.formatElevationDelta(45.2))
        assertEquals("▼ 12 m", Geospatial.formatElevationDelta(-11.8))
        assertEquals("↕ 0 m", Geospatial.formatElevationDelta(-0.2))
    }

    @Test
    fun geoPointToStringRedactsCoordinates() {
        val point = GeoPoint(37.7749, -122.4194, 42.5)
        val text = point.toString()
        assertFalse(text.contains("37.7749"))
        assertFalse(text.contains("-122.4194"))
        assertTrue(text.contains("[REDACTED]"))
    }
}
