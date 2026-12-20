package dev.lodestar.shared

import java.time.Instant

data class StalenessInfo(
    val ageSeconds: Long,
    val isStale: Boolean,
    val label: String?,
)

object PositionStaleness {
    const val STALE_THRESHOLD_SECONDS: Long = 60L

    fun evaluate(serverReceivedAtIso: String, nowEpochMs: Long): StalenessInfo {
        val receivedMs = runCatching { Instant.parse(serverReceivedAtIso).toEpochMilli() }
            .getOrElse { return StalenessInfo(ageSeconds = 0L, isStale = false, label = null) }
        val ageSeconds = ((nowEpochMs - receivedMs) / 1_000L).coerceAtLeast(0L)
        if (ageSeconds < STALE_THRESHOLD_SECONDS) {
            return StalenessInfo(ageSeconds = ageSeconds, isStale = false, label = null)
        }
        val label = if (ageSeconds < 3_600L) {
            "${ageSeconds / 60L}m ago"
        } else {
            "${ageSeconds / 3_600L}h ago"
        }
        return StalenessInfo(ageSeconds = ageSeconds, isStale = true, label = label)
    }
}
