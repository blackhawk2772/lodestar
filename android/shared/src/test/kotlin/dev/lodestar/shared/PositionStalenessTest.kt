package dev.lodestar.shared

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PositionStalenessTest {
    @Test
    fun classifiesFreshAndStalePositionsWithHumanReadableAge() {
        val base = Instant.parse("2026-12-20T10:00:00Z").toEpochMilli()
        val iso = "2026-12-20T10:00:00Z"

        val fresh = PositionStaleness.evaluate(iso, nowEpochMs = base + 30_000L)
        assertFalse(fresh.isStale)
        assertNull(fresh.label)

        val oneMin = PositionStaleness.evaluate(iso, nowEpochMs = base + 60_000L)
        assertTrue(oneMin.isStale)
        assertEquals("1m ago", oneMin.label)

        val fourMin = PositionStaleness.evaluate(iso, nowEpochMs = base + 4 * 60_000L + 15_000L)
        assertTrue(fourMin.isStale)
        assertEquals("4m ago", fourMin.label)

        val oneHour = PositionStaleness.evaluate(iso, nowEpochMs = base + 65 * 60_000L)
        assertTrue(oneHour.isStale)
        assertEquals("1h ago", oneHour.label)
    }

    @Test
    fun handlesExactBoundariesFutureTimestampsAndMalformedIso() {
        val base = Instant.parse("2026-12-20T10:00:00Z").toEpochMilli()
        val iso = "2026-12-20T10:00:00Z"

        // 59s is still fresh; 60s transitions to stale
        assertFalse(PositionStaleness.evaluate(iso, nowEpochMs = base + 59_000L).isStale)
        assertEquals("1m ago", PositionStaleness.evaluate(iso, nowEpochMs = base + 60_000L).label)

        // 59m59s stays in minutes; 3600s transitions to hours
        assertEquals("59m ago", PositionStaleness.evaluate(iso, nowEpochMs = base + 3_599_000L).label)
        assertEquals("1h ago", PositionStaleness.evaluate(iso, nowEpochMs = base + 3_600_000L).label)

        // Future timestamp clamps safely to 0s fresh
        val future = PositionStaleness.evaluate(iso, nowEpochMs = base - 10_000L)
        assertFalse(future.isStale)
        assertEquals(0L, future.ageSeconds)

        // Malformed ISO degrades safely without throwing
        val malformed = PositionStaleness.evaluate("not-an-iso-timestamp", nowEpochMs = base)
        assertFalse(malformed.isStale)
        assertNull(malformed.label)
    }
}
