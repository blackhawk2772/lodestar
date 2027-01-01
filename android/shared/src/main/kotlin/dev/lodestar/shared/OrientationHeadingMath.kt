package dev.lodestar.shared

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Computes a tilt-invariant, display-rotation-aware forward compass azimuth in `[0.0, 360.0)`
 * from an Android 3x3 row-major ENU rotation matrix (columns = device +X, +Y, +Z in world
 * [East, North, Up]). Avoids the 180° gimbal-lock flip of `SensorManager.getOrientation()[0]`
 * when tilting a phone upright or past vertical toward the user's face.
 */
object OrientationHeadingMath {
    private const val MIN_X_HORIZONTAL_LENGTH = 0.2
    private const val MIN_BACK_HORIZONTAL_LENGTH = 0.2
    private const val MIN_Y_HORIZONTAL_LENGTH = 0.05

    /**
     * Returns clockwise heading from magnetic North in `[0.0, 360.0)`, or `null` when the matrix
     * is too small, contains non-finite values, or is degenerate.
     *
     * @param displayRotationQuarterTurns matches Android `Surface.ROTATION_0` (0),
     * `ROTATION_90` (1), `ROTATION_180` (2), `ROTATION_270` (3).
     */
    fun azimuthDegreesFromRotationMatrix(
        rotationMatrix: FloatArray,
        displayRotationQuarterTurns: Int = 0,
    ): Double? {
        if (rotationMatrix.size < 9) return null
        for (i in 0 until 9) {
            if (!rotationMatrix[i].isFinite()) return null
        }

        // Columns of the row-major ENU rotation matrix R (world = R * device).
        // Row 0 = East, Row 1 = North, Row 2 = Up.
        val col0E = rotationMatrix[0].toDouble()
        val col0N = rotationMatrix[3].toDouble()
        val col1E = rotationMatrix[1].toDouble()
        val col1N = rotationMatrix[4].toDouble()
        val col2E = rotationMatrix[2].toDouble()
        val col2N = rotationMatrix[5].toDouble()

        val quarterTurns = ((displayRotationQuarterTurns % 4) + 4) % 4
        val newXE: Double
        val newXN: Double
        val newYE: Double
        val newYN: Double
        when (quarterTurns) {
            0 -> { // ROTATION_0
                newXE = col0E
                newXN = col0N
                newYE = col1E
                newYN = col1N
            }
            1 -> { // ROTATION_90 (phone rotated 90° CCW)
                newXE = -col1E
                newXN = -col1N
                newYE = col0E
                newYN = col0N
            }
            2 -> { // ROTATION_180
                newXE = -col0E
                newXN = -col0N
                newYE = -col1E
                newYN = -col1N
            }
            else -> { // ROTATION_270 (phone rotated 90° CW)
                newXE = col1E
                newXN = col1N
                newYE = -col0E
                newYN = -col0N
            }
        }
        val newZE = col2E
        val newZN = col2N

        // Horizontal forward vector perpendicular to screen +X (right edge):
        // Rotating screen +X (newXE, newXN) 90° counter-clockwise in ENU gives (-newXN, newXE),
        // which continuously blends from +Y (flat) to -Z (upright camera) with no 180° pitch flip.
        val forwardE: Double
        val forwardN: Double
        when {
            hypot(newXE, newXN) >= MIN_X_HORIZONTAL_LENGTH -> {
                forwardE = -newXN
                forwardN = newXE
            }
            hypot(newZE, newZN) >= MIN_BACK_HORIZONTAL_LENGTH -> {
                forwardE = -newZE
                forwardN = -newZN
            }
            hypot(newYE, newYN) >= MIN_Y_HORIZONTAL_LENGTH -> {
                forwardE = newYE
                forwardN = newYN
            }
            else -> return null
        }

        val azimuthDeg = atan2(forwardE, forwardN) * 180.0 / PI
        return Geospatial.normalizeDegrees360(azimuthDeg)
    }
}
