package dev.lodestar.shared

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OrientationHeadingMathTest {
    private fun assertAngleApprox(expectedDeg: Double, actualDeg: Double, toleranceDeg: Double = 0.5, label: String = "") {
        val diff = abs(Geospatial.relativeBearingDegrees(expectedDeg, actualDeg))
        assertTrue(
            diff <= toleranceDeg,
            "Expected $expectedDeg° ± $toleranceDeg° but got $actualDeg° (diff=$diff°, $label)",
        )
    }

    /**
     * Builds an Android ENU row-major 3x3 rotation matrix (world = R * device):
     *   R = Rz(-yaw) * Rx(pitch) * Ry(roll)
     * where:
     * - yaw: clockwise heading from North (0 = N, 90 = E, 180 = S, 270 = W).
     * - pitch: tilt up around device +X (0 = flat screen-up, 90 = upright, 110 = tilted past vertical toward user).
     * - roll: tilt right around device +Y (positive = right edge dips down).
     */
    private fun rotationMatrixFor(yawDeg: Double, pitchDeg: Double, rollDeg: Double = 0.0): FloatArray {
        val y = -yawDeg * PI / 180.0
        val p = pitchDeg * PI / 180.0
        val r = rollDeg * PI / 180.0

        val cz = cos(y)
        val sz = sin(y)
        val cx = cos(p)
        val sx = sin(p)
        val cy = cos(r)
        val sy = sin(r)

        // Rx(p) * Ry(r)
        val a00 = cy; val a01 = 0.0; val a02 = sy
        val a10 = sx * sy; val a11 = cx; val a12 = -sx * cy
        val a20 = -cx * sy; val a21 = sx; val a22 = cx * cy

        // Rz(-yaw) * (Rx * Ry)
        val r00 = cz * a00 - sz * a10
        val r01 = cz * a01 - sz * a11
        val r02 = cz * a02 - sz * a12
        val r10 = sz * a00 + cz * a10
        val r11 = sz * a01 + cz * a11
        val r12 = sz * a02 + cz * a12
        val r20 = a20
        val r21 = a21
        val r22 = a22

        return floatArrayOf(
            r00.toFloat(), r01.toFloat(), r02.toFloat(),
            r10.toFloat(), r11.toFloat(), r12.toFloat(),
            r20.toFloat(), r21.toFloat(), r22.toFloat(),
        )
    }

    @Test
    fun cardinalHeadingsStayConsistentFromFlatThroughPastVertical() {
        val pitches = listOf(0.0, 45.0, 90.0, 110.0)
        val headings = listOf(0.0, 90.0, 180.0, 270.0)
        for (pitch in pitches) {
            for (heading in headings) {
                val matrix = rotationMatrixFor(yawDeg = heading, pitchDeg = pitch)
                val actual = assertNotNull(
                    OrientationHeadingMath.azimuthDegreesFromRotationMatrix(matrix, displayRotationQuarterTurns = 0),
                    "pitch=$pitch heading=$heading",
                )
                assertAngleApprox(heading, actual, label = "pitch=$pitch heading=$heading")
            }
        }
    }

    /**
     * Multiplies two 3x3 row-major matrices `a * b`.
     */
    private fun mul3x3(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(9)
        for (row in 0 until 3) {
            for (col in 0 until 3) {
                out[row * 3 + col] =
                    a[row * 3 + 0] * b[0 * 3 + col] +
                    a[row * 3 + 1] * b[1 * 3 + col] +
                    a[row * 3 + 2] * b[2 * 3 + col]
            }
        }
        return out
    }

    private fun rotZ(deg: Double): FloatArray {
        val rad = deg * PI / 180.0
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        return floatArrayOf(
            c, -s, 0f,
            s, c, 0f,
            0f, 0f, 1f,
        )
    }

    @Test
    fun uprightWithSteeringWheelTiltRemainsAccurate() {
        // When upright (pitch = 90°), tilting the phone sideways like a steering wheel rotates
        // around the viewing axis (device +Z) while the back camera (-Z) continues facing heading.
        val headings = listOf(0.0, 90.0, 180.0, 270.0)
        for (heading in headings) {
            val matrix = mul3x3(rotationMatrixFor(yawDeg = heading, pitchDeg = 90.0), rotZ(-30.0))
            val actual = assertNotNull(
                OrientationHeadingMath.azimuthDegreesFromRotationMatrix(matrix, displayRotationQuarterTurns = 0),
            )
            assertAngleApprox(heading, actual, label = "upright steering-wheel tilt=-30 heading=$heading")
        }

        // Rotating an upright phone around its own vertical spine (+Y) by +30° physically turns
        // the camera 30° CCW to 330°.
        val turned = assertNotNull(
            OrientationHeadingMath.azimuthDegreesFromRotationMatrix(
                rotationMatrixFor(yawDeg = 0.0, pitchDeg = 90.0, rollDeg = 30.0),
                displayRotationQuarterTurns = 0,
            ),
        )
        assertAngleApprox(330.0, turned, label = "upright turned around +Y spine by 30°")
    }

    @Test
    fun handlesAllFourDisplayRotations() {
        // Screen pointing North (0°) and East (90°):
        // ROTATION_90 (1): phone rotated 90° CCW, so physical top (+Y) points 90° left of screen top.
        //   Screen forward = physical -X; if screen faces 0° (N), physical top (+Y) faces 270° (W).
        // ROTATION_180 (2): physical top faces 180° opposite screen forward.
        // ROTATION_270 (3): phone rotated 90° CW, so physical top (+Y) points 90° right of screen top.
        val cases = listOf(
            // (displayRotation, screenHeading, physicalTopYaw)
            Triple(0, 0.0, 0.0),
            Triple(0, 90.0, 90.0),
            Triple(1, 0.0, 270.0),
            Triple(1, 90.0, 0.0),
            Triple(2, 0.0, 180.0),
            Triple(2, 90.0, 270.0),
            Triple(3, 0.0, 90.0),
            Triple(3, 90.0, 180.0),
        )
        for ((rot, expectedScreenHeading, physicalYaw) in cases) {
            val matrix = rotationMatrixFor(yawDeg = physicalYaw, pitchDeg = 0.0)
            val actual = assertNotNull(
                OrientationHeadingMath.azimuthDegreesFromRotationMatrix(matrix, displayRotationQuarterTurns = rot),
                "rot=$rot expected=$expectedScreenHeading",
            )
            assertAngleApprox(
                expectedScreenHeading,
                actual,
                label = "rot=$rot expected=$expectedScreenHeading physical=$physicalYaw",
            )
        }
    }

    @Test
    fun handlesSidewaysRollFallback() {
        // Phone flat on its right edge (90° roll around Y while facing North):
        // device +X points straight Down (0, 0, -1), so hypot(xE, xN) == 0.
        // Back of screen (-Z) points West (-1, 0, 0) -> triggers -newZ fallback cleanly.
        val matrix = rotationMatrixFor(yawDeg = 0.0, pitchDeg = 0.0, rollDeg = 90.0)
        val actual = assertNotNull(
            OrientationHeadingMath.azimuthDegreesFromRotationMatrix(matrix, displayRotationQuarterTurns = 0),
        )
        assertAngleApprox(270.0, actual, label = "sideways roll fallback")
    }

    @Test
    fun rejectsShortNonFiniteAndDegenerateMatrices() {
        assertNull(OrientationHeadingMath.azimuthDegreesFromRotationMatrix(FloatArray(8)))
        assertNull(
            OrientationHeadingMath.azimuthDegreesFromRotationMatrix(
                floatArrayOf(
                    Float.NaN, 0f, 0f,
                    0f, 1f, 0f,
                    0f, 0f, 1f,
                ),
            ),
        )
        assertNull(OrientationHeadingMath.azimuthDegreesFromRotationMatrix(FloatArray(9)))
    }
}
