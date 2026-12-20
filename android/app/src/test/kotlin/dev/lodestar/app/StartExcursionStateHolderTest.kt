package dev.lodestar.app

import android.hardware.SensorManager
import dev.lodestar.shared.CadenceMode
import dev.lodestar.shared.ClientEvent
import dev.lodestar.shared.ConnectionPhase
import dev.lodestar.shared.DeviceSensorEvent
import dev.lodestar.shared.ExcursionConnection
import dev.lodestar.shared.ExcursionSocketFactory
import dev.lodestar.shared.ExcursionSocketListener
import dev.lodestar.shared.GeoPoint
import dev.lodestar.shared.HeadingSource
import dev.lodestar.shared.HttpResult
import dev.lodestar.shared.HybridHeadingController
import dev.lodestar.shared.LodestarClient
import dev.lodestar.shared.LodestarError
import dev.lodestar.shared.MagnetometerAccuracy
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
        assertEquals(ConnectionPhase.RECONNECTING, holder.uiState.value.connectionPhase)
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
        val holder = StartExcursionStateHolder(
            client = client,
            socketFactory = sockets,
            scope = this,
            headingController = HybridHeadingController(smoothingAlpha = 1.0),
        )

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
        holder.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(0.0, 0.0, altMeters = 100.0),
                accuracyMeters = 5.0,
                courseDeg = 0.0,
                recordedAtIso = "2026-12-19T20:00:00Z",
                elapsedRealtimeMs = 1_000L,
            ),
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
        holder.onSensorEvent(DeviceSensorEvent.MagneticHeading(90.0, elapsedRealtimeMs = 2_000L))
        assertTrue(abs(0.0 - holder.uiState.value.targets.single().relativeBearingDeg!!) < 0.01)

        // Tap-to-focus locks Target, second tap unlocks
        holder.onSelectTarget("p-peer")
        assertEquals("p-peer", holder.uiState.value.focusedTarget?.targetId)
        holder.onSelectTarget("p-peer")
        assertNull(holder.uiState.value.focusedTarget)
    }

    @Test
    fun surfacesCalibrationPromptHidesDuringGpsCourseAndResetsOnLeave() = runTest {
        val client = LodestarClient {
            HttpResult(
                statusCode = 201,
                body = """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-20T20:00:00Z"}""",
            )
        }
        val sockets = FakeSocketFactory()
        val holder = StartExcursionStateHolder(client = client, socketFactory = sockets, scope = this)

        assertFalse(holder.uiState.value.showCalibrationPrompt)
        holder.onSensorEvent(DeviceSensorEvent.MagnetometerAccuracyChanged(MagnetometerAccuracy.LOW))
        assertTrue(holder.uiState.value.showCalibrationPrompt)
        holder.onSensorEvent(DeviceSensorEvent.MagnetometerAccuracyChanged(MagnetometerAccuracy.HIGH))
        assertFalse(holder.uiState.value.showCalibrationPrompt)

        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        advanceUntilIdle()

        // Low accuracy while cycling fast (GPS_COURSE) suppresses calibration banner
        holder.onSensorEvent(DeviceSensorEvent.MagnetometerAccuracyChanged(MagnetometerAccuracy.LOW))
        var t = 1_000L
        repeat(15) {
            holder.onSensorEvent(DeviceSensorEvent.MagneticHeading(0.0, elapsedRealtimeMs = t))
            holder.onSensorEvent(
                DeviceSensorEvent.PositionFix(
                    position = GeoPoint(37.7749, -122.4194),
                    courseDeg = 90.0,
                    speedMps = 6.0,
                    declinationDeg = 13.0,
                    recordedAtIso = "2026-12-19T20:00:00Z",
                    elapsedRealtimeMs = t + 100L,
                ),
            )
            t += 500L
        }

        assertEquals(HeadingSource.GPS_COURSE, holder.uiState.value.headingSource)
        assertTrue(abs(90.0 - holder.uiState.value.deviceHeadingDeg) < 3.0)
        assertFalse(holder.uiState.value.showCalibrationPrompt)

        // Leaving Excursion resets heading, source, calibration, and selfPosition
        holder.onLeaveExcursion()
        assertEquals(0.0, holder.uiState.value.deviceHeadingDeg)
        assertEquals(HeadingSource.MAGNETOMETER, holder.uiState.value.headingSource)
        assertFalse(holder.uiState.value.needsCalibration)
        assertNull(holder.uiState.value.selfPosition)
    }

    @Test
    fun mapsAllAndroidSensorAccuracyConstants() {
        assertEquals(
            MagnetometerAccuracy.UNRELIABLE,
            ExcursionSensorController.mapSensorAccuracy(SensorManager.SENSOR_STATUS_UNRELIABLE),
        )
        assertEquals(
            MagnetometerAccuracy.LOW,
            ExcursionSensorController.mapSensorAccuracy(SensorManager.SENSOR_STATUS_ACCURACY_LOW),
        )
        assertEquals(
            MagnetometerAccuracy.MEDIUM,
            ExcursionSensorController.mapSensorAccuracy(SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM),
        )
        assertEquals(
            MagnetometerAccuracy.HIGH,
            ExcursionSensorController.mapSensorAccuracy(SensorManager.SENSOR_STATUS_ACCURACY_HIGH),
        )
        assertEquals(
            MagnetometerAccuracy.UNRELIABLE,
            ExcursionSensorController.mapSensorAccuracy(SensorManager.SENSOR_STATUS_NO_CONTACT),
        )
        assertEquals(
            MagnetometerAccuracy.UNRELIABLE,
            ExcursionSensorController.mapSensorAccuracy(99),
        )
    }

    @Test
    fun marksStaleTargetPositionsWithHumanReadableAge() = runTest {
        var nowMs = java.time.Instant.parse("2026-12-20T10:04:10Z").toEpochMilli()
        val client = LodestarClient {
            HttpResult(
                statusCode = 201,
                body = """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-20T20:00:00Z"}""",
            )
        }
        val sockets = FakeSocketFactory()
        val holder = StartExcursionStateHolder(
            client = client,
            socketFactory = sockets,
            scope = this,
            nowEpochMsProvider = { nowMs },
        )

        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        advanceUntilIdle()

        holder.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(0.0, 0.0, altMeters = 10.0),
                recordedAtIso = "2026-12-20T10:04:00Z",
                elapsedRealtimeMs = 1_000L,
            ),
        )
        sockets.lastListener!!.onEvent(
            ServerEvent.Snapshot(
                excursionId = "exc-1",
                selfParticipantId = "p-self",
                participants = listOf(
                    ParticipantView("p-self", "Alex", isHost = true),
                    ParticipantView("p-peer", "Sam", isHost = false),
                ),
                positions = listOf(
                    PositionView(
                        targetId = "p-peer",
                        targetKind = TargetKind.PARTICIPANT,
                        lat = 0.0,
                        lng = 0.01,
                        altMeters = 25.0,
                        recordedAt = "2026-12-20T10:00:00Z",
                        serverReceivedAt = "2026-12-20T10:00:00Z",
                    ),
                ),
            ),
        )

        val target = holder.uiState.value.targets.single()
        assertTrue(target.isStale)
        assertEquals("4m ago", target.stalenessLabel)
        assertTrue(target.formattedSummary("Waiting").endsWith("4m ago"))

        // Clock ticks forward to 5m ago
        nowMs = java.time.Instant.parse("2026-12-20T10:05:10Z").toEpochMilli()
        holder.onClockTick()
        assertEquals("5m ago", holder.uiState.value.targets.single().stalenessLabel)
    }

    @Test
    fun notFound404EndsActiveExcursionCleanlyWithoutRetrying() = runTest {
        val client = LodestarClient {
            HttpResult(
                statusCode = 201,
                body = """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-20T20:00:00Z"}""",
            )
        }
        val sockets = FakeSocketFactory()
        val holder = StartExcursionStateHolder(
            client = client,
            socketFactory = sockets,
            scope = this,
        )

        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        advanceUntilIdle()

        sockets.lastListener!!.onFailure(LodestarError.NotFound("Excursion ended"))
        advanceUntilIdle()

        assertNull(holder.uiState.value.activeExcursion)
        assertEquals("Excursion ended — start or rejoin", holder.uiState.value.errorMessage)
        assertEquals(1, sockets.connectCount)
    }

    @Test
    fun enforcesAdaptiveCadenceAndPauseOnOutboundPositionUpdates() = runTest {
        val client = LodestarClient {
            HttpResult(
                statusCode = 201,
                body = """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-20T20:00:00Z"}""",
            )
        }
        val sockets = FakeSocketFactory()
        val holder = StartExcursionStateHolder(
            client = client,
            socketFactory = sockets,
            scope = this,
        )

        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        advanceUntilIdle()

        // First Position publishes
        holder.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(37.7749, -122.4194),
                speedMps = 4.0,
                recordedAtIso = "2026-12-20T10:00:00Z",
                elapsedRealtimeMs = 1_000L,
            ),
        )
        assertEquals(1, sockets.sentEvents.size)

        // 1s later same spot -> suppressed by cadence
        holder.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(37.7749, -122.4194),
                speedMps = 4.0,
                recordedAtIso = "2026-12-20T10:00:01Z",
                elapsedRealtimeMs = 2_000L,
            ),
        )
        assertEquals(1, sockets.sentEvents.size)

        // Low-battery switches profile to LOW_BATTERY (60s)
        holder.onDevicePowerOrAppState(isLowBattery = true)
        assertEquals(CadenceMode.LOW_BATTERY, holder.uiState.value.gpsRequestProfile.mode)

        // Pausing suppresses outbound updates even after 60s
        holder.onTogglePause()
        assertTrue(holder.uiState.value.isPaused)
        assertEquals(ClientEvent.SetPaused(paused = true), sockets.sentEvents.last())
        holder.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(37.7800, -122.4194),
                speedMps = 4.0,
                recordedAtIso = "2026-12-20T10:02:00Z",
                elapsedRealtimeMs = 120_000L,
            ),
        )
        assertEquals(2, sockets.sentEvents.size)
    }

    @Test
    fun reciprocalPauseHidesTargetsClearsCachedPositionsAndResumesOnSnapshot() = runTest {
        val client = LodestarClient {
            HttpResult(
                statusCode = 201,
                body = """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-20T20:00:00Z"}""",
            )
        }
        val sockets = FakeSocketFactory()
        val holder = StartExcursionStateHolder(
            client = client,
            socketFactory = sockets,
            scope = this,
        )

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
                positions = listOf(
                    PositionView(
                        targetId = "p-peer",
                        targetKind = TargetKind.PARTICIPANT,
                        lat = 37.78,
                        lng = -122.41,
                        recordedAt = "2026-12-20T10:00:00Z",
                        serverReceivedAt = "2026-12-20T10:00:00Z",
                    ),
                ),
            ),
        )
        holder.onSelectTarget("p-peer")
        assertEquals(1, holder.uiState.value.targets.size)
        assertNotNull(holder.uiState.value.focusedTarget)

        // Pause sharing -> sends SetPaused(true), hides targets, clears cached peer positions and focus
        holder.onTogglePause()
        assertTrue(holder.uiState.value.isPaused)
        assertEquals(ClientEvent.SetPaused(paused = true), sockets.sentEvents.last())
        assertTrue(holder.uiState.value.targets.isEmpty())
        assertTrue(holder.uiState.value.positions.isEmpty())
        assertNull(holder.uiState.value.focusedTarget)

        // Any in-flight PositionBroadcast received while paused is ignored
        listener.onEvent(
            ServerEvent.PositionBroadcast(
                position = PositionView(
                    targetId = "p-peer",
                    targetKind = TargetKind.PARTICIPANT,
                    lat = 37.79,
                    lng = -122.40,
                    recordedAt = "2026-12-20T10:00:05Z",
                    serverReceivedAt = "2026-12-20T10:00:05Z",
                ),
            ),
        )
        assertTrue(holder.uiState.value.targets.isEmpty())
        assertTrue(holder.uiState.value.positions.isEmpty())

        // Resume sharing -> sends SetPaused(false) and fresh Snapshot repopulates targets
        holder.onTogglePause()
        assertFalse(holder.uiState.value.isPaused)
        assertEquals(ClientEvent.SetPaused(paused = false), sockets.sentEvents.last())

        listener.onEvent(
            ServerEvent.Snapshot(
                excursionId = "exc-1",
                selfParticipantId = "p-self",
                participants = listOf(
                    ParticipantView("p-self", "Alex", isHost = true),
                    ParticipantView("p-peer", "Sam", isHost = false),
                ),
                positions = listOf(
                    PositionView(
                        targetId = "p-peer",
                        targetKind = TargetKind.PARTICIPANT,
                        lat = 37.79,
                        lng = -122.40,
                        recordedAt = "2026-12-20T10:00:05Z",
                        serverReceivedAt = "2026-12-20T10:00:05Z",
                    ),
                ),
            ),
        )
        assertEquals(1, holder.uiState.value.targets.size)
        assertEquals(1, holder.uiState.value.positions.size)
    }

    @Test
    fun hostControlsVisibilityUpdatesOnHostChangedAndReturnsToEntryOnExcursionEnded() = runTest {
        val paths = mutableListOf<String>()
        val client = LodestarClient { req ->
            paths += req.path
            when (req.path) {
                "/v1/excursions/join" -> HttpResult(
                    statusCode = 200,
                    body = """{"excursion_id":"exc-1","participant_id":"p-self","session_token":"tok-self","expires_at":"2026-12-21T12:00:00Z"}""",
                )
                "/v1/excursions/exc-1/rotate-code" -> HttpResult(200, """{"join_code":"N3W9CD"}""")
                "/v1/excursions/exc-1/extend" -> HttpResult(200, """{"expires_at":"2026-12-22T12:00:00Z"}""")
                "/v1/excursions/exc-1/end" -> HttpResult(204, "")
                "/v1/excursions/exc-1/leave" -> HttpResult(204, "")
                else -> HttpResult(404, """{"error":"not found"}""")
            }
        }
        val sockets = FakeSocketFactory()
        val holder = StartExcursionStateHolder(
            client = client,
            socketFactory = sockets,
            scope = this,
        )

        // Join as non-Host
        holder.onSelectMode(EntryMode.JOIN)
        holder.onDisplayNameChange("Sam")
        holder.onJoinCodeChange("K7M-9PX")
        holder.onSubmit()
        advanceUntilIdle()

        val listener = sockets.lastListener!!
        listener.onEvent(
            ServerEvent.Snapshot(
                excursionId = "exc-1",
                selfParticipantId = "p-self",
                participants = listOf(
                    ParticipantView("p-host", "Alex", isHost = true),
                    ParticipantView("p-self", "Sam", isHost = false),
                ),
                positions = listOf(
                    PositionView(
                        targetId = "p-host",
                        targetKind = TargetKind.PARTICIPANT,
                        lat = 37.77,
                        lng = -122.41,
                        recordedAt = "2026-12-20T12:00:00Z",
                        serverReceivedAt = "2026-12-20T12:00:00Z",
                    ),
                ),
            ),
        )
        assertFalse(holder.uiState.value.isSelfHost)
        holder.onSelectTarget("p-host")
        assertNotNull(holder.uiState.value.focusedTarget)

        // Original Host leaves and local Participant is promoted dynamically
        listener.onEvent(ServerEvent.ParticipantLeft(participantId = "p-host"))
        listener.onEvent(ServerEvent.HostChanged(hostParticipantId = "p-self"))
        assertTrue(holder.uiState.value.isSelfHost)
        assertTrue(holder.uiState.value.targets.isEmpty())
        assertNull(holder.uiState.value.focusedTarget)

        // Promoted Host rotates join code and extends Excursion
        holder.onRotateJoinCode()
        advanceUntilIdle()
        assertEquals("N3W-9CD", holder.uiState.value.activeExcursion?.formattedJoinCode)

        holder.onExtendExcursion()
        advanceUntilIdle()
        assertEquals("2026-12-22T12:00:00Z", holder.uiState.value.activeExcursion?.expiresAt)

        // ExcursionEnded event returns cleanly to Start/Join
        listener.onEvent(ServerEvent.ExcursionEnded(excursionId = "exc-1"))
        advanceUntilIdle()
        assertNull(holder.uiState.value.activeExcursion)
        assertEquals(StartExcursionStateHolder.EXCURSION_ENDED_MESSAGE, holder.uiState.value.errorMessage)
        assertTrue(paths.contains("/v1/excursions/exc-1/rotate-code"))
        assertTrue(paths.contains("/v1/excursions/exc-1/extend"))
    }

    @Test
    fun offlineResumeResyncsSetPausedFalseOnReconnectAndEndAndLeaveCallEndpoints() = runTest {
        val paths = mutableListOf<String>()
        var failRotateWith403 = false
        val client = LodestarClient { req ->
            paths += req.path
            when (req.path) {
                "/v1/excursions" -> HttpResult(
                    statusCode = 201,
                    body = """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-self","expires_at":"2026-12-21T12:00:00Z"}""",
                )
                "/v1/excursions/exc-1/rotate-code" -> if (failRotateWith403) {
                    HttpResult(403, """{"error":"only the Host can perform this action"}""")
                } else {
                    HttpResult(200, """{"join_code":"R4T8VN"}""")
                }
                "/v1/excursions/exc-1/end" -> HttpResult(204, "")
                "/v1/excursions/exc-1/leave" -> HttpResult(204, "")
                else -> HttpResult(404, """{"error":"not found"}""")
            }
        }
        val sockets = FakeSocketFactory()
        val holder = StartExcursionStateHolder(
            client = client,
            socketFactory = sockets,
            scope = this,
        )

        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        advanceUntilIdle()

        // Pause while connected
        holder.onTogglePause()
        assertEquals(ClientEvent.SetPaused(paused = true), sockets.sentEvents.last())

        // Simulate transient disconnect, then user taps Resume while offline
        sockets.lastListener!!.onFailure(LodestarError.NetworkError("dead zone"))
        holder.onTogglePause()
        assertFalse(holder.uiState.value.isPaused)

        // Advance past 1s reconnect backoff; server sends empty Snapshot (still paused server-side)
        testScheduler.advanceTimeBy(1_500L)
        testScheduler.runCurrent()
        sockets.lastListener!!.onEvent(
            ServerEvent.Snapshot(
                excursionId = "exc-1",
                selfParticipantId = "p-self",
                participants = listOf(ParticipantView("p-self", "Alex", isHost = true)),
                positions = emptyList(),
            ),
        )
        advanceUntilIdle()
        // Client must resync SetPaused(false) so server unpauses and pushes a fresh Snapshot!
        assertEquals(ClientEvent.SetPaused(paused = false), sockets.sentEvents.last())

        // Verify 403 Forbidden error surfaces cleanly on rotate-code
        failRotateWith403 = true
        holder.onRotateJoinCode()
        advanceUntilIdle()
        assertEquals("only the Host can perform this action", holder.uiState.value.errorMessage)

        // Verify onEndExcursion calls /end and clears Excursion
        holder.onEndExcursion()
        advanceUntilIdle()
        assertNull(holder.uiState.value.activeExcursion)
        assertTrue(paths.contains("/v1/excursions/exc-1/end"))

        // Start again and verify onLeaveExcursion calls /leave
        holder.onStartExcursion()
        advanceUntilIdle()
        holder.onLeaveExcursion()
        advanceUntilIdle()
        assertNull(holder.uiState.value.activeExcursion)
        assertTrue(paths.contains("/v1/excursions/exc-1/leave"))
    }
}
