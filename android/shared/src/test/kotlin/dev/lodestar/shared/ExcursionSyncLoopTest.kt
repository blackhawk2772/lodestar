package dev.lodestar.shared

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ExcursionSyncLoopTest {
    private fun fullResponse(
        revision: Long = 5L,
        participantsJson: String = """[{ "participant_id": "p-1", "display_name": "Alex", "is_host": true, "is_paused": false, "connected": true }]""",
        positionsJson: String = "[]",
        joinCode: String? = "K7M9PX",
    ): HttpResult {
        val codeField = joinCode?.let { """"join_code": "$it",""" }.orEmpty()
        return HttpResult(
            statusCode = 200,
            body = """
                {
                  "v": 1,
                  "revision": $revision,
                  "unchanged": false,
                  "expires_at": "2026-12-22T12:00:00Z",
                  "excursion_id": "exc-1",
                  "self_participant_id": "p-1",
                  "host_participant_id": "p-1",
                  $codeField
                  "participants": $participantsJson,
                  "positions": $positionsJson
                }
            """.trimIndent(),
        )
    }

    @Test
    fun pollsWithSinceRevisionReducesStateAndPreservesTargetsOnUnchanged() = runTest {
        val requests = mutableListOf<SyncRequest>()
        var call = 0
        val client = LodestarClient { req ->
            requests.add(LodestarJson.decodeFromString(SyncRequest.serializer(), req.jsonBody!!))
            call += 1
            if (call == 1) {
                fullResponse(revision = 5L)
            } else {
                HttpResult(
                    statusCode = 200,
                    body = """{"v":1,"revision":5,"unchanged":true,"expires_at":"2026-12-22T12:00:00Z"}""",
                )
            }
        }

        val loop = ExcursionSyncLoop("exc-1", "tok-1", client, this, initialIntervalMs = 4_000L)
        loop.start()
        runCurrent()

        assertEquals(1, requests.size)
        assertNull(requests[0].sinceRevision)
        assertEquals(ConnectionPhase.CONNECTED, loop.state.value.phase)
        assertEquals(1, loop.state.value.participants.size)
        assertEquals("K7M9PX", loop.state.value.joinCode)

        advanceTimeBy(4_000L)
        runCurrent()
        assertEquals(2, requests.size)
        assertEquals(5L, requests[1].sinceRevision)
        assertEquals(1, loop.state.value.participants.size)
        assertEquals("K7M9PX", loop.state.value.joinCode)

        loop.close()
    }

    @Test
    fun updatePositionDoesNotBypassBackoffWhileTriggerImmediateSyncDoes() = runTest {
        var attempts = 0
        val client = LodestarClient {
            attempts += 1
            if (attempts == 1) {
                HttpResult(503, """{"error":"busy"}""")
            } else {
                fullResponse(revision = 2L)
            }
        }

        val loop = ExcursionSyncLoop(
            excursionId = "exc-1",
            sessionToken = "tok-1",
            client = client,
            scope = this,
            initialIntervalMs = 4_000L,
            initialBackoffMs = 5_000L,
            jitterProvider = { 1.0 },
        )

        loop.start()
        runCurrent()
        assertEquals(1, attempts)
        assertEquals(ConnectionPhase.RECONNECTING, loop.state.value.phase)

        // Incoming GPS Position must NOT wake the backoff sleep
        loop.updatePosition(SyncPositionInput(37.77, -122.42, recordedAt = "2026-12-21T12:00:00Z"))
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(1, attempts)

        // NetworkCallback / urgent wake DOES bypass backoff immediately
        loop.triggerImmediateSync()
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(ConnectionPhase.CONNECTED, loop.state.value.phase)

        loop.close()
    }

    @Test
    fun retainsUnsentPositionOnFailureAndOverwritesWithNewerPosition() = runTest {
        val requests = mutableListOf<SyncRequest>()
        var attempts = 0
        val client = LodestarClient { req ->
            requests.add(LodestarJson.decodeFromString(SyncRequest.serializer(), req.jsonBody!!))
            attempts += 1
            if (attempts == 1) HttpResult(503, """{"error":"busy"}""") else fullResponse(revision = 3L)
        }

        val loop = ExcursionSyncLoop(
            "exc-1", "tok-1", client, this,
            initialIntervalMs = 4_000L, initialBackoffMs = 2_000L, jitterProvider = { 1.0 },
        )
        loop.updatePosition(SyncPositionInput(10.0, 20.0, recordedAt = "2026-12-21T12:00:00Z"))
        loop.start()
        runCurrent()
        assertEquals(10.0, requests[0].position?.lat)

        // Newer Position arrives while backing off -> retry must send the newer one (30.0)
        loop.updatePosition(SyncPositionInput(30.0, 40.0, recordedAt = "2026-12-21T12:00:01Z"))
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(2, requests.size)
        assertEquals(30.0, requests[1].position?.lat)

        loop.close()
    }

    @Test
    fun setPausedDuringInFlightSyncDiscardsStaleResponseAndResyncs() = runTest {
        val firstFlight = CompletableDeferred<HttpResult>()
        val requests = mutableListOf<SyncRequest>()
        var call = 0
        val client = LodestarClient { req ->
            requests.add(LodestarJson.decodeFromString(SyncRequest.serializer(), req.jsonBody!!))
            call += 1
            if (call == 1) {
                firstFlight.await()
            } else {
                fullResponse(
                    revision = 10L,
                    positionsJson = """[{"target_id":"p-2","target_kind":"participant","lat":37.77,"lng":-122.42,"recorded_at":"2026-12-21T12:00:00Z","server_received_at":"2026-12-21T12:00:00Z"}]""",
                )
            }
        }

        val loop = ExcursionSyncLoop("exc-1", "tok-1", client, this, initialIntervalMs = 20_000L)
        loop.start()
        runCurrent()
        assertEquals(1, requests.size)

        // User pauses while first unpaused sync is still in flight
        loop.setPaused(true)
        assertTrue(loop.state.value.isPaused)
        assertTrue(loop.state.value.positions.isEmpty())

        // Stale unpaused response with positions arrives -> MUST be discarded!
        firstFlight.complete(
            fullResponse(
                revision = 9L,
                positionsJson = """[{"target_id":"p-2","target_kind":"participant","lat":37.77,"lng":-122.42,"recorded_at":"2026-12-21T12:00:00Z","server_received_at":"2026-12-21T12:00:00Z"}]""",
            ),
        )
        runCurrent()
        assertEquals(2, requests.size)
        assertEquals(true, requests[1].isPaused)
        assertNull(requests[1].sinceRevision)
        assertTrue(loop.state.value.positions.isEmpty())

        loop.close()
    }

    @Test
    fun onCadenceChangedShorteningWakesLongSleepImmediately() = runTest {
        var calls = 0
        val client = LodestarClient {
            calls += 1
            fullResponse(revision = 1L)
        }

        val loop = ExcursionSyncLoop("exc-1", "tok-1", client, this, initialIntervalMs = 60_000L)
        loop.start()
        runCurrent()
        assertEquals(1, calls)

        loop.onCadenceChanged(4_000L)
        runCurrent()
        assertEquals(2, calls)

        loop.close()
    }

    @Test
    fun stopsPermanentlyOn404And401AndIgnoresPostClose() = runTest {
        for (code in listOf(404, 401)) {
            var calls = 0
            val client = LodestarClient {
                calls += 1
                HttpResult(code, """{"error":"terminal"}""")
            }
            val loop = ExcursionSyncLoop("exc-1", "tok-1", client, this, initialIntervalMs = 4_000L)
            loop.start()
            runCurrent()
            assertEquals(1, calls)
            assertEquals(ConnectionPhase.TERMINATED, loop.state.value.phase)
            if (code == 404) {
                assertIs<LodestarError.NotFound>(loop.state.value.terminalError)
            } else {
                assertIs<LodestarError.Unauthorized>(loop.state.value.terminalError)
            }
            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals(1, calls)
        }

        var closedCalls = 0
        val closedClient = LodestarClient {
            closedCalls += 1
            fullResponse(revision = 1L)
        }
        val loop = ExcursionSyncLoop("exc-1", "tok-1", closedClient, this)
        loop.start()
        runCurrent()
        loop.close()
        val before = closedCalls
        loop.triggerImmediateSync()
        loop.setPaused(true)
        assertFalse(loop.state.value.isPaused)
        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals(before, closedCalls)
    }
}
