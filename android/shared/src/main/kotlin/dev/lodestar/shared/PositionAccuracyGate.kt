package dev.lodestar.shared

/**
 * Tiered accuracy and monotonic-timestamp gate for incoming **Position** updates.
 *
 * Accepts sharp **Positions** (`<= goodAccuracyMeters`) and refreshes a retention window during
 * which coarser **Positions** (`goodAccuracyMeters..maxColdStartAccuracyMeters` or missing
 * accuracy) are suppressed so weak locks cannot overwrite a recent sharp lock. Always rejects
 * non-finite, negative, over-ceiling, duplicate, or out-of-order monotonic updates.
 */
class PositionAccuracyGate(
    private val goodAccuracyMeters: Double = DEFAULT_GOOD_ACCURACY_METERS,
    private val maxColdStartAccuracyMeters: Double = MAX_COLD_START_ACCURACY_METERS,
    private val goodAccuracyRetentionMs: Long = DEFAULT_GOOD_ACCURACY_RETENTION_MS,
) {
    init {
        require(goodAccuracyMeters.isFinite() && goodAccuracyMeters > 0.0) {
            "goodAccuracyMeters must be finite and > 0"
        }
        require(maxColdStartAccuracyMeters.isFinite() && maxColdStartAccuracyMeters >= goodAccuracyMeters) {
            "maxColdStartAccuracyMeters must be finite and >= goodAccuracyMeters"
        }
        require(goodAccuracyRetentionMs > 0L) {
            "goodAccuracyRetentionMs must be > 0"
        }
    }

    private var lastAcceptedElapsedMs: Long? = null
    private var lastGoodAccuracyElapsedMs: Long? = null

    fun shouldAccept(accuracyMeters: Double?, elapsedRealtimeMs: Long): Boolean {
        val prevElapsed = lastAcceptedElapsedMs
        if (prevElapsed != null && elapsedRealtimeMs <= prevElapsed) {
            return false
        }

        if (accuracyMeters != null) {
            if (!accuracyMeters.isFinite() || accuracyMeters < 0.0 || accuracyMeters > maxColdStartAccuracyMeters) {
                return false
            }
            if (accuracyMeters <= goodAccuracyMeters) {
                lastAcceptedElapsedMs = elapsedRealtimeMs
                lastGoodAccuracyElapsedMs = elapsedRealtimeMs
                return true
            }
        }

        val lastGood = lastGoodAccuracyElapsedMs
        if (lastGood != null && elapsedRealtimeMs - lastGood <= goodAccuracyRetentionMs) {
            return false
        }

        lastAcceptedElapsedMs = elapsedRealtimeMs
        return true
    }

    fun reset() {
        lastAcceptedElapsedMs = null
        lastGoodAccuracyElapsedMs = null
    }

    companion object {
        const val DEFAULT_GOOD_ACCURACY_METERS: Double = 35.0
        const val MAX_COLD_START_ACCURACY_METERS: Double = 150.0
        const val DEFAULT_GOOD_ACCURACY_RETENTION_MS: Long = 20_000L
    }
}
