package dev.lodestar.app

import dev.lodestar.shared.ClientEvent
import dev.lodestar.shared.ExcursionConnection
import dev.lodestar.shared.ExcursionSocketFactory
import dev.lodestar.shared.ExcursionSocketListener
import dev.lodestar.shared.GeoPoint
import dev.lodestar.shared.HttpResult
import dev.lodestar.shared.LodestarClient
import dev.lodestar.shared.LodestarError
import dev.lodestar.shared.ParticipantView
import dev.lodestar.shared.PositionView
import dev.lodestar.shared.ServerEvent
import dev.lodestar.shared.TargetKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class StartExcursionStateHolderTest {
    private class FakeSocketFactory : ExcursionSocketFactory {
        var lastListener: ExcursionSocketListener? = null
        var closedCount: Int = 0
        var connectCount: Int = 0
        val sentEvents: MutableList<ClientEvent> = mutableListOf()

        override fun connect(
            excursionId: String,
            sessionToken: String,
            listener: ExcursionSocketListener,
        ): ExcursionConnection {
            connectCount += 1
            lastListener = listener
            return object : ExcursionConnection {
                override fun send(event: ClientEvent): Boolean {
                    sentEvents.add(event)
                    return true
                }

                override fun close() {
                    closedCount += 1
                }
            }
        }
    }

    @Test
    fun transitionsFromIdleToActiveExcursionAndUpdatesLiveRoster() = runTest {
        val client = LodestarClient {
            HttpResult(
                statusCode = 201,
                body = """
                    {
                      "excursion_id": "11111111-2222-4333-8444-555555555555",
                      "join_code": "K7M9PX",
                      "participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                      "session_token": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                      "expires_at": "2026-12-20T20:00:00Z"
                    }
                """.trimIndent(),
            )
        }
        val sockets = FakeSocketFactory()

        val holder = StartExcursionStateHolder(client = client, socketFactory = sockets, scope = this)
        assertFalse(holder.uiState.value.canSubmit)

        holder.onDisplayNameChange("Alex")
        assertTrue(holder.uiState.value.canSubmit)

        holder.onStartExcursion()
        advanceUntilIdle()

        val state = holder.uiState.value
        assertFalse(state.isLoading)
        assertNull(state.errorMessage)
        val active = assertNotNull(state.activeExcursion)
        assertEquals("K7M-9PX", active.formattedJoinCode)
        assertEquals(1, sockets.connectCount)

        // Deliver Snapshot + live ParticipantJoined
        sockets.lastListener!!.onEvent(
            ServerEvent.Snapshot(
                excursionId = active.excursionId,
                selfParticipantId = active.participantId,
                participants = listOf(
                    ParticipantView(active.participantId, "Alex", isHost = true),
                ),
            ),
        )
        assertEquals(1, holder.uiState.value.participants.size)

        sockets.lastListener!!.onEvent(
            ServerEvent.ParticipantJoined(
                participant = ParticipantView("p-2", "Sam", isHost = false),
            ),
        )
        assertEquals(listOf("Alex", "Sam"), holder.uiState.value.participants.map { it.displayName })
    }

    @Test
    fun joiningNewExcursionClosesPreviousConnection() = runTest {
        var reqNum = 0
        val client = LodestarClient {
            reqNum += 1
            if (reqNum == 1) {
                HttpResult(
                    statusCode = 201,
                    body = """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-1","session_token":"tok-1","expires_at":"2026-12-20T20:00:00Z"}""",
                )
            } else {
                HttpResult(
                    statusCode = 200,
                    body = """{"excursion_id":"exc-2","participant_id":"p-2","session_token":"tok-2","expires_at":"2026-12-20T20:00:00Z"}""",
                )
            }
        }
        val sockets = FakeSocketFactory()

        val holder = StartExcursionStateHolder(client = client, socketFactory = sockets, scope = this)
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        advanceUntilIdle()
        assertEquals(1, sockets.connectCount)
        assertEquals(0, sockets.closedCount)

        holder.onSelectMode(EntryMode.JOIN)
        holder.onJoinCodeChange("R4T-8VN")
        holder.onSubmit()
        advanceUntilIdle()

        assertEquals(1, sockets.closedCount)
        assertEquals(2, sockets.connectCount)
        assertEquals("exc-2", holder.uiState.value.activeExcursion?.excursionId)
    }

    @Test
    fun surfacesServerErrorAndClearsItWhenUserEditsDisplayName() = runTest {
        val client = LodestarClient {
            HttpResult(
                statusCode = 429,
                body = """{"error":"too many requests"}""",
            )
        }
        val sockets = FakeSocketFactory()

        val holder = StartExcursionStateHolder(client = client, socketFactory = sockets, scope = this)
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        advanceUntilIdle()

        assertEquals("too many requests", holder.uiState.value.errorMessage)
        assertNull(holder.uiState.value.activeExcursion)

        holder.onDisplayNameChange("Alex 2")
        assertNull(holder.uiState.value.errorMessage)
    }

    @Test
    fun ignoresDuplicateSubmitWhileRequestIsInFlight() = runTest {
        var callCount = 0
        val client = LodestarClient {
            callCount += 1
            HttpResult(
                statusCode = 201,
                body = """{"excursion_id":"id","join_code":"K7M9PX","participant_id":"pid","session_token":"tok","expires_at":"2026-12-20T20:00:00Z"}""",
            )
        }
        val sockets = FakeSocketFactory()

        val holder = StartExcursionStateHolder(client = client, socketFactory = sockets, scope = this)
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        holder.onStartExcursion()
        advanceUntilIdle()

        assertEquals(1, callCount)
    }

    @Test
    fun leaveExcursionClosesConnectionAndIgnoresLateCallbacks() = runTest {
        val client = LodestarClient {
            HttpResult(
                statusCode = 201,
                body = """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-1","session_token":"tok-1","expires_at":"2026-12-20T20:00:00Z"}""",
            )
        }
        val sockets = FakeSocketFactory()
        val holder = StartExcursionStateHolder(client = client, socketFactory = sockets, scope = this)

        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        advanceUntilIdle()

        val staleListener = sockets.lastListener!!
        staleListener.onEvent(
            ServerEvent.Snapshot(
                excursionId = "exc-1",
                selfParticipantId = "p-1",
                participants = listOf(ParticipantView("p-1", "Alex", isHost = true)),
            ),
        )
        assertEquals(1, holder.uiState.value.participants.size)

        holder.onLeaveExcursion()
        assertEquals(1, sockets.closedCount)
        assertNull(holder.uiState.value.activeExcursion)
        assertTrue(holder.uiState.value.participants.isEmpty())

        // Late events and failures from closed connection are ignored
        staleListener.onEvent(
            ServerEvent.ParticipantJoined(
                participant = ParticipantView("p-2", "Sam", isHost = false),
            ),
        )
        staleListener.onFailure(LodestarError.NetworkError("late failure"))
        assertTrue(holder.uiState.value.participants.isEmpty())
        assertNull(holder.uiState.value.errorMessage)
    }

    @Test
    fun rejoiningSameExcursionIgnoresLateCallbacksFromPreviousConnection() = runTest {
        var reqNum = 0
        val client = LodestarClient {
            reqNum += 1
            if (reqNum == 1) {
                HttpResult(
                    statusCode = 200,
                    body = """{"excursion_id":"exc-same","participant_id":"p-old","session_token":"tok-old","expires_at":"2026-12-20T20:00:00Z"}""",
                )
            } else {
                HttpResult(
                    statusCode = 200,
                    body = """{"excursion_id":"exc-same","participant_id":"p-new","session_token":"tok-new","expires_at":"2026-12-20T20:00:00Z"}""",
                )
            }
        }
        val sockets = FakeSocketFactory()
        val holder = StartExcursionStateHolder(client = client, socketFactory = sockets, scope = this)

        holder.onSelectMode(EntryMode.JOIN)
        holder.onDisplayNameChange("Alex")
        holder.onJoinCodeChange("K7M-9PX")
        holder.onSubmit()
        advanceUntilIdle()
        val oldListener = sockets.lastListener!!

        holder.onLeaveExcursion()
        holder.onSubmit()
        advanceUntilIdle()
        val newListener = sockets.lastListener!!

        // Old connection firing events or failures for the SAME excursion_id must be ignored
        oldListener.onEvent(
            ServerEvent.ParticipantJoined(
                participant = ParticipantView("p-ghost", "Ghost", isHost = false),
            ),
        )
        oldListener.onFailure(LodestarError.NetworkError("stale disconnect"))
        assertTrue(holder.uiState.value.participants.isEmpty())
        assertNull(holder.uiState.value.errorMessage)

        // New connection works normally and deduplicates duplicate ParticipantJoined
        newListener.onEvent(
            ServerEvent.Snapshot(
                excursionId = "exc-same",
                selfParticipantId = "p-new",
                participants = listOf(ParticipantView("p-new", "Alex", isHost = false)),
            ),
        )
        newListener.onEvent(
            ServerEvent.ParticipantJoined(
                participant = ParticipantView("p-new", "Alex", isHost = false),
            ),
        )
        assertEquals(1, holder.uiState.value.participants.size)

        newListener.onFailure(LodestarError.NetworkError("live disconnect"))
        assertEquals("live disconnect", holder.uiState.value.errorMessage)
    }

    @Test
    fun streamsSelfPositionAndComputesTargetCompassVectorsAndFocusLock() = runTest {
        val client = LodestarClient {
            HttpResult(
                statusCode = 201,
                body = """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-20T20:00:00Z"}""",
            )
        }
        val sockets = FakeSocketFactory()
        val holder = StartExcursionStateHolder(client = client, socketFactory = sockets, scope = this)

        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        advanceUntilIdle()

        val listener = sockets.lastListener!!
        listener.onEvent(
            ServerEvent.Snapshot(
                excursionId = "exc-1",
                selfParticipantId = "p-self",
                participants = listOf(
                    ParticipantView("p-self", "Alex", isHost = true),
                    ParticipantView("p-peer", "Sam", isHost = false),
                ),
            ),
        )

        // Update self Position at (0, 0, alt=100m); verifies PositionUpdate sent over WS
        holder.onSelfPositionChanged(
            position = GeoPoint(0.0, 0.0, altMeters = 100.0),
            accuracyMeters = 5.0,
            headingDeg = 0.0,
            recordedAt = "2026-12-19T20:00:00Z",
        )
        assertEquals(1, sockets.sentEvents.size)
        val sent = assertIs<ClientEvent.PositionUpdate>(sockets.sentEvents.single())
        assertEquals(0.0, sent.lat)
        assertEquals(100.0, sent.altMeters)

        // Receive peer Position due East at (0, 1, alt=145m)
        listener.onEvent(
            ServerEvent.PositionBroadcast(
                position = PositionView(
                    targetId = "p-peer",
                    targetKind = TargetKind.PARTICIPANT,
                    lat = 0.0,
                    lng = 1.0,
                    altMeters = 145.0,
                    recordedAt = "2026-12-19T20:00:01Z",
                    serverReceivedAt = "2026-12-19T20:00:01Z",
                ),
            ),
        )

        val target = holder.uiState.value.targets.single()
        assertEquals("p-peer", target.targetId)
        assertTrue(abs(90.0 - target.relativeBearingDeg!!) < 0.01)
        assertTrue(abs(111_195.0 - target.distanceMeters!!) < 50.0)
        assertEquals(45.0, target.elevationDeltaMeters)

        // Rotating device heading to 90° East puts peer straight ahead (0° relative)
        holder.onDeviceHeadingChanged(90.0)
        assertTrue(abs(0.0 - holder.uiState.value.targets.single().relativeBearingDeg!!) < 0.01)

        // Tap-to-focus locks Target, second tap unlocks
        holder.onSelectTarget("p-peer")
        assertEquals("p-peer", holder.uiState.value.focusedTarget?.targetId)
        holder.onSelectTarget("p-peer")
        assertNull(holder.uiState.value.focusedTarget)
    }
}
