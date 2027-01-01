package dev.lodestar.shared

/**
 * Tiered accuracy and monotonic-timestamp gate for incoming **Position** fixes.
 *
 * Accepts sharp fixes (`<= goodAccuracyMeters`) and refreshes a retention window during which
 * coarser fixes (`goodAccuracyMeters..maxColdStartAccuracyMeters` or missing accuracy) are
 * suppressed so weak locks cannot overwrite a recent sharp fix. Always rejects non-finite,
 * negative, over-ceiling, duplicate, or out-of-order monotonic fixes.
 */
class LocationFixGate(
    private val goodAccuracyMeters: Double = 35.0,
    private val maxColdStartAccuracyMeters: Double = 150.0,
    private val goodFixRetentionMs: Long = 20_000L,
) {
    init {
        require(goodAccuracyMeters.isFinite() && goodAccuracyMeters > 0.0) {
            "goodAccuracyMeters must be finite and > 0"
        }
        require(maxColdStartAccuracyMeters.isFinite() && maxColdStartAccuracyMeters >= goodAccuracyMeters) {
            "maxColdStartAccuracyMeters must be finite and >= goodAccuracyMeters"
        }
        require(goodFixRetentionMs > 0L) {
            "goodFixRetentionMs must be > 0"
        }
    }

    private var lastAcceptedElapsedMs: Long? = null
    private var lastGoodFixElapsedMs: Long? = null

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
                lastGoodFixElapsedMs = elapsedRealtimeMs
                return true
            }
        }

        val lastGood = lastGoodFixElapsedMs
        if (lastGood != null && elapsedRealtimeMs - lastGood <= goodFixRetentionMs) {
            return false
        }

        lastAcceptedElapsedMs = elapsedRealtimeMs
        return true
    }

    fun reset() {
        lastAcceptedElapsedMs = null
        lastGoodFixElapsedMs = null
    }
}
