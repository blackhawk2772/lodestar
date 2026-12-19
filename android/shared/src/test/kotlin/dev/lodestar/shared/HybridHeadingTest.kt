package dev.lodestar.shared

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HybridHeadingTest {
    private fun assertAngleApprox(expectedDeg: Double, actualDeg: Double, toleranceDeg: Double, label: String = "") {
        val diff = abs(Geospatial.relativeBearingDegrees(expectedDeg, actualDeg))
        assertTrue(
            diff <= toleranceDeg,
            "Expected $expectedDeg° ± $toleranceDeg° but got $actualDeg° (diff=$diff°, $label)",
        )
    }

    @Test
    fun appliesGeomagneticDeclinationToMagneticHeadingWithoutDoubleApplyingToGps() {
        val controller = HybridHeadingController(smoothingAlpha = 1.0, weightSmoothingAlpha = 1.0)
        controller.onDeclinationChanged(13.5)

        val east = controller.onMagnetometerHeading(magneticAzimuthDeg = 90.0, timestampMs = 1_000L)
        assertAngleApprox(103.5, east.headingDeg, 0.01, "positive declination")
        assertEquals(HeadingSource.MAGNETOMETER, east.source)

        // GPS course-over-ground is already true north; declination must NOT be added to it
        val cycling = controller.onGpsMotion(speedMps = 6.0, courseOverGroundDeg = 90.0, timestampMs = 1_500L)
        assertEquals(HeadingSource.GPS_COURSE, cycling.source)
        assertAngleApprox(90.0, cycling.headingDeg, 0.01, "GPS course remains true north")

        // Negative declination wraps cleanly across 0°/360°
        controller.reset()
        controller.onDeclinationChanged(-15.0)
        val wrapped = controller.onMagnetometerHeading(magneticAzimuthDeg = 5.0, timestampMs = 2_000L)
        assertAngleApprox(350.0, wrapped.headingDeg, 0.01, "negative declination wrap")
    }

    @Test
    fun stationaryAndWalkingRemainOnMagnetometer() {
        val controller = HybridHeadingController(smoothingAlpha = 1.0)
        controller.onDeclinationChanged(0.0)
        controller.onMagnetometerHeading(45.0, timestampMs = 1_000L)

        // Walking at 0.8 m/s (~2.9 km/h) with noisy GPS bearing should not pull away from magnetometer
        val walking = controller.onGpsMotion(speedMps = 0.8, courseOverGroundDeg = 200.0, timestampMs = 1_500L)
        assertEquals(HeadingSource.MAGNETOMETER, walking.source)
        assertAngleApprox(45.0, walking.headingDeg, 0.01, "walking stays on magnetometer")
    }

    @Test
    fun cyclingSpeedBlendsToGpsCourseAndRevertsWhenSlowingDown() {
        val controller = HybridHeadingController(smoothingAlpha = 0.5)
        controller.onDeclinationChanged(0.0)
        controller.onMagnetometerHeading(0.0, timestampMs = 1_000L)

        // Transition speed (~5.4 km/h = 1.5 m/s) blends between mag (0°) and GPS (90°)
        var state = controller.onGpsMotion(speedMps = 1.5, courseOverGroundDeg = 90.0, timestampMs = 2_000L)
        assertEquals(HeadingSource.BLENDED, state.source)
        assertTrue(state.headingDeg > 5.0 && state.headingDeg < 85.0, "expected blended heading, got ${state.headingDeg}")

        // High-speed cycling (6.0 m/s = 21.6 km/h) with bike-frame magnetometer skewed to 0°
        // converges cleanly to GPS course-over-ground (90°)
        var t = 3_000L
        repeat(15) {
            controller.onMagnetometerHeading(0.0, timestampMs = t)
            state = controller.onGpsMotion(speedMps = 6.0, courseOverGroundDeg = 90.0, timestampMs = t + 100L)
            t += 500L
        }
        assertEquals(HeadingSource.GPS_COURSE, state.source)
        assertAngleApprox(90.0, state.headingDeg, 2.0, "cycling converges to GPS course")

        // Slowing down to a stop (0.2 m/s) reverts cleanly back to magnetometer (0°)
        repeat(15) {
            state = controller.onGpsMotion(speedMps = 0.2, courseOverGroundDeg = 90.0, timestampMs = t)
            state = controller.onMagnetometerHeading(0.0, timestampMs = t + 100L)
            t += 500L
        }
        assertEquals(HeadingSource.MAGNETOMETER, state.source)
        assertAngleApprox(0.0, state.headingDeg, 2.0, "stopped reverts to magnetometer")
    }

    @Test
    fun highRateMagnetometerTicksDoNotCollapseThresholdSpeedSmoothing() {
        val controller = HybridHeadingController(smoothingAlpha = 0.25, weightSmoothingAlpha = 0.35)
        controller.onMagnetometerHeading(0.0, timestampMs = 1_000L)

        // Single GPS fix at 6.0 m/s followed by 20 high-rate magnetometer ticks (50ms apart)
        // must remain BLENDED rather than snapping immediately to GPS_COURSE
        var state = controller.onGpsMotion(speedMps = 6.0, courseOverGroundDeg = 90.0, timestampMs = 1_100L)
        assertEquals(HeadingSource.BLENDED, state.source)

        var t = 1_150L
        repeat(20) {
            state = controller.onMagnetometerHeading(0.0, timestampMs = t)
            t += 50L
        }
        assertEquals(HeadingSource.BLENDED, state.source)
        assertTrue(state.headingDeg in 15.0..60.0, "expected smooth blended heading, got ${state.headingDeg}")

        // Oscillating speed jitter around ~5 km/h (1.1 <-> 1.8 m/s) stays smoothly blended without thrashing
        val speeds = listOf(1.1, 1.8, 1.2, 1.7, 1.15, 1.75)
        var prev = state.headingDeg
        for (s in speeds) {
            state = controller.onGpsMotion(speedMps = s, courseOverGroundDeg = 90.0, timestampMs = t)
            assertEquals(HeadingSource.BLENDED, state.source)
            assertTrue(abs(Geospatial.relativeBearingDegrees(state.headingDeg, prev)) < 25.0)
            prev = state.headingDeg
            t += 1_000L
        }
    }

    @Test
    fun staleGpsCourseFallsBackCleanlyToMagnetometer() {
        val controller = HybridHeadingController(
            smoothingAlpha = 0.5,
            weightSmoothingAlpha = 1.0,
            gpsCourseStaleMs = 5_000L,
        )
        controller.onMagnetometerHeading(0.0, timestampMs = 1_000L)
        var state = controller.onGpsMotion(speedMps = 6.0, courseOverGroundDeg = 90.0, timestampMs = 1_500L)
        assertEquals(HeadingSource.GPS_COURSE, state.source)

        // Advance > 5s without GPS updates (e.g. tunnel) -> reverts to magnetometer
        var t = 7_000L
        repeat(10) {
            state = controller.onMagnetometerHeading(0.0, timestampMs = t)
            t += 200L
        }
        assertEquals(HeadingSource.MAGNETOMETER, state.source)
        assertAngleApprox(0.0, state.headingDeg, 2.0, "stale GPS falls back to magnetometer")
    }

    @Test
    fun smoothsWrapAroundAcross359And1ForMagnetometerAndMagGpsBlending() {
        val controller = HybridHeadingController(smoothingAlpha = 0.5)
        controller.onMagnetometerHeading(359.0, timestampMs = 1_000L)

        val next = controller.onMagnetometerHeading(1.0, timestampMs = 1_100L)
        assertAngleApprox(0.0, next.headingDeg, 0.5, "359 -> 1 wraps across 0°")

        val back = controller.onMagnetometerHeading(359.0, timestampMs = 1_200L)
        assertAngleApprox(359.5, back.headingDeg, 0.5, "0 -> 359 wraps across 0°")

        // Blending magnetometer at 359° with GPS course at 1° stays near 0° (never ~180°)
        val blendController = HybridHeadingController(smoothingAlpha = 1.0, weightSmoothingAlpha = 1.0)
        blendController.onMagnetometerHeading(359.0, timestampMs = 1_000L)
        val blended = blendController.onGpsMotion(speedMps = 1.5, courseOverGroundDeg = 1.0, timestampMs = 1_100L)
        assertEquals(HeadingSource.BLENDED, blended.source)
        assertAngleApprox(0.0, blended.headingDeg, 0.5, "359° mag + 1° GPS blends across 0°")
    }

    @Test
    fun handlesNonFiniteInputsNegativeSpeedNullBearingAndNoStaleBearingResurrection() {
        val controller = HybridHeadingController(
            smoothingAlpha = 1.0,
            weightSmoothingAlpha = 1.0,
            gpsCourseStaleMs = 5_000L,
        )
        controller.onMagnetometerHeading(45.0, timestampMs = 1_000L)

        // Non-finite inputs are ignored without corrupting state
        controller.onDeclinationChanged(Double.NaN)
        controller.onDeclinationChanged(Double.POSITIVE_INFINITY)
        controller.onMagnetometerHeading(Double.NaN, timestampMs = 1_100L)
        val afterInvalid = controller.onGpsMotion(
            speedMps = Double.NaN,
            courseOverGroundDeg = Double.NEGATIVE_INFINITY,
            timestampMs = 1_200L,
        )
        assertTrue(afterInvalid.headingDeg.isFinite())
        assertAngleApprox(45.0, afterInvalid.headingDeg, 0.01)

        // Negative speed clamps to 0.0 -> MAGNETOMETER
        val negSpeed = controller.onGpsMotion(speedMps = -5.0, courseOverGroundDeg = 180.0, timestampMs = 1_300L)
        assertEquals(HeadingSource.MAGNETOMETER, negSpeed.source)

        // High speed with null bearing after GPS goes stale must NOT resurrect pre-stop bearing
        controller.onGpsMotion(speedMps = 6.0, courseOverGroundDeg = 180.0, timestampMs = 2_000L)
        controller.onGpsMotion(speedMps = 0.2, courseOverGroundDeg = null, timestampMs = 4_000L)
        controller.onGpsMotion(speedMps = 0.2, courseOverGroundDeg = null, timestampMs = 8_000L)
        val resumedNoBearing = controller.onGpsMotion(
            speedMps = 6.0,
            courseOverGroundDeg = null,
            timestampMs = 9_000L,
        )
        assertEquals(HeadingSource.MAGNETOMETER, resumedNoBearing.source)
        assertAngleApprox(45.0, resumedNoBearing.headingDeg, 0.01)
    }

    @Test
    fun supportsGpsOnlyStartupNonMonotonicTimestampResetAndConstructorValidation() {
        val gpsOnly = HybridHeadingController(smoothingAlpha = 1.0, weightSmoothingAlpha = 1.0)
        val state = gpsOnly.onGpsMotion(speedMps = 6.0, courseOverGroundDeg = 120.0, timestampMs = 10_000L)
        assertEquals(HeadingSource.GPS_COURSE, state.source)
        assertAngleApprox(120.0, state.headingDeg, 0.01)

        // Backwards timestamp does not crash and treats GPS as not-fresh
        val backwards = gpsOnly.onMagnetometerHeading(30.0, timestampMs = 9_500L)
        assertEquals(HeadingSource.MAGNETOMETER, backwards.source)
        assertAngleApprox(30.0, backwards.headingDeg, 0.01)

        // reset() clears declination, accuracy, and heading carry-over
        gpsOnly.onDeclinationChanged(15.0)
        gpsOnly.onMagnetometerAccuracyChanged(MagnetometerAccuracy.LOW)
        gpsOnly.reset()
        assertEquals(HeadingState(0.0, HeadingSource.MAGNETOMETER, false), gpsOnly.currentState())
        assertAngleApprox(10.0, gpsOnly.onMagnetometerHeading(10.0, timestampMs = 20_000L).headingDeg, 0.01)

        // Constructor invariants reject invalid thresholds/alphas
        assertFailsWith<IllegalArgumentException> {
            HybridHeadingController(lowSpeedThresholdMps = 2.0, highSpeedThresholdMps = 2.0)
        }
        assertFailsWith<IllegalArgumentException> {
            HybridHeadingController(smoothingAlpha = 0.0)
        }
    }

    @Test
    fun triggersCalibrationPromptOnLowAccuracyAndDismissesOnRecovery() {
        val controller = HybridHeadingController()
        assertFalse(controller.currentState().needsCalibration)

        assertTrue(controller.onMagnetometerAccuracyChanged(MagnetometerAccuracy.LOW).needsCalibration)
        assertTrue(controller.onMagnetometerAccuracyChanged(MagnetometerAccuracy.UNRELIABLE).needsCalibration)
        assertFalse(controller.onMagnetometerAccuracyChanged(MagnetometerAccuracy.MEDIUM).needsCalibration)
        assertFalse(controller.onMagnetometerAccuracyChanged(MagnetometerAccuracy.HIGH).needsCalibration)
    }
}
