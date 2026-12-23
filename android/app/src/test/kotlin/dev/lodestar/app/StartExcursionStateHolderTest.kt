package dev.lodestar.app

import dev.lodestar.shared.CadenceMode
import dev.lodestar.shared.ConnectionPhase
import dev.lodestar.shared.DeviceSensorEvent
import dev.lodestar.shared.GeoPoint
import dev.lodestar.shared.HeadingSource
import dev.lodestar.shared.HttpRequest
import dev.lodestar.shared.HttpResult
import dev.lodestar.shared.HttpTransport
import dev.lodestar.shared.HybridHeadingController
import dev.lodestar.shared.LodestarClient
import dev.lodestar.shared.MagnetometerAccuracy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class StartExcursionStateHolderTest {
    private class FakeBackend(
        private val handler: (HttpRequest) -> HttpResult,
    ) : HttpTransport {
        val requests = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResult {
            requests.add(request)
            return handler(request)
        }
    }

    private fun createJson(
        excursionId: String = "11111111-2222-4333-8444-555555555555",
        joinCode: String = "K7M9PX",
        participantId: String = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
        expiresAt: String = "2026-12-22T20:00:00Z",
    ): String = """
        {
          "excursion_id": "$excursionId",
          "join_code": "$joinCode",
          "participant_id": "$participantId",
          "session_token": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
          "expires_at": "$expiresAt"
        }
    """.trimIndent()

    @Test
    fun transitionsFromIdleToActiveExcursionAndUpdatesLiveRoster() = runTest {
        var syncCalls = 0
        val backend = FakeBackend { req ->
            when (req.path) {
                "/v1/excursions" -> HttpResult(201, createJson())
                "/v1/excursions/11111111-2222-4333-8444-555555555555/sync" -> {
                    syncCalls += 1
                    if (syncCalls == 1) {
                        HttpResult(
                            200,
                            """
                            {
                              "v": 1,
                              "revision": 2,
                              "unchanged": false,
                              "expires_at": "2026-12-22T20:00:00Z",
                              "excursion_id": "11111111-2222-4333-8444-555555555555",
                              "self_participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                              "host_participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                              "join_code": "K7M9PX",
                              "participants": [
                                { "participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", "display_name": "Alex", "is_host": true, "is_paused": false, "connected": true },
                                { "participant_id": "p-2", "display_name": "Sam", "is_host": false, "is_paused": false, "connected": true }
                              ],
                              "positions": []
                            }
                            """.trimIndent(),
                        )
                    } else {
                        HttpResult(
                            200,
                            """
                            {
                              "v": 1,
                              "revision": 2,
                              "unchanged": true,
                              "expires_at": "2026-12-22T20:00:00Z"
                            }
                            """.trimIndent(),
                        )
                    }
                }
                else -> HttpResult(404, """{"error":"not found"}""")
            }
        }

        val holder = StartExcursionStateHolder(client = LodestarClient(backend), scope = this)
        assertFalse(holder.uiState.value.canSubmit)

        holder.onDisplayNameChange("Alex")
        assertTrue(holder.uiState.value.canSubmit)

        holder.onStartExcursion()
        runCurrent()

        val state = holder.uiState.value
        assertFalse(state.isLoading)
        assertNull(state.errorMessage)
        assertEquals("K7M-9PX", assertNotNull(state.activeExcursion).formattedJoinCode)
        assertEquals(ConnectionPhase.CONNECTED, state.connectionPhase)
        assertEquals(listOf("Alex", "Sam"), state.participants.map { it.displayName })

        // Unchanged poll keeps roster intact
        advanceTimeBy(4_000L)
        runCurrent()
        assertEquals(2, syncCalls)
        assertEquals(listOf("Alex", "Sam"), holder.uiState.value.participants.map { it.displayName })

        holder.dispose()
    }

    @Test
    fun streamsSelfPositionAndComputesTargetCompassVectorsAndFocusLock() = runTest {
        val syncBodies = mutableListOf<String>()
        val backend = FakeBackend { req ->
            when (req.path) {
                "/v1/excursions" -> HttpResult(201, createJson())
                "/v1/excursions/11111111-2222-4333-8444-555555555555/sync" -> {
                    syncBodies.add(req.jsonBody.orEmpty())
                    HttpResult(
                        200,
                        """
                        {
                          "v": 1,
                          "revision": 3,
                          "unchanged": false,
                          "expires_at": "2026-12-22T20:00:00Z",
                          "excursion_id": "11111111-2222-4333-8444-555555555555",
                          "self_participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                          "host_participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                          "join_code": "K7M9PX",
                          "participants": [
                            { "participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", "display_name": "Alex", "is_host": true, "is_paused": false, "connected": true },
                            { "participant_id": "p-2", "display_name": "Sam", "is_host": false, "is_paused": false, "connected": true }
                          ],
                          "positions": [
                            {
                              "target_id": "p-2",
                              "target_kind": "participant",
                              "lat": 37.7759,
                              "lng": -122.4194,
                              "alt_m": 150.0,
                              "recorded_at": "2026-12-21T20:00:00Z",
                              "server_received_at": "2026-12-21T20:00:00Z"
                            }
                          ]
                        }
                        """.trimIndent(),
                    )
                }
                else -> HttpResult(404, """{"error":"not found"}""")
            }
        }

        val holder = StartExcursionStateHolder(
            client = LodestarClient(backend),
            scope = this,
            nowEpochMsProvider = { 1797883200000L },
        )
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        runCurrent()

        holder.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(latDeg = 37.7749, lngDeg = -122.4194, altMeters = 100.0),
                speedMps = 4.0,
                courseDeg = 0.0,
                accuracyMeters = 5.0,
                elapsedRealtimeMs = 1_000L,
                recordedAtIso = "2026-12-21T20:00:00Z",
            ),
        )
        runCurrent()

        val uploaded = syncBodies.lastOrNull { it.contains("37.7749") }
        assertNotNull(uploaded)
        assertTrue(uploaded.contains("-122.4194"))
        assertEquals(CadenceMode.MOVING_ACTIVE, holder.uiState.value.gpsRequestProfile.mode)

        val target = holder.uiState.value.targets.single()
        assertEquals("Sam", target.displayName)
        assertTrue(abs(target.distanceMeters!! - 111.2) < 5.0)
        assertEquals(50.0, target.elevationDeltaMeters)

        holder.onSelectTarget("p-2")
        assertEquals("p-2", holder.uiState.value.focusedTarget?.targetId)
        holder.onSelectTarget("p-2")
        assertNull(holder.uiState.value.focusedTarget)

        holder.dispose()
    }

    @Test
    fun reciprocalPauseHidesTargetsAndImmediateResumeRestoresThem() = runTest {
        val syncBodies = mutableListOf<String>()
        val backend = FakeBackend { req ->
            when (req.path) {
                "/v1/excursions" -> HttpResult(201, createJson())
                "/v1/excursions/11111111-2222-4333-8444-555555555555/sync" -> {
                    val rawBody = req.jsonBody.orEmpty()
                    syncBodies.add(rawBody)
                    val isPausedReq = rawBody.contains("\"is_paused\":true")
                    val positionsJson = if (isPausedReq) {
                        "[]"
                    } else {
                        """
                        [
                          {
                            "target_id": "p-2",
                            "target_kind": "participant",
                            "lat": 37.7759,
                            "lng": -122.4194,
                            "recorded_at": "2026-12-21T20:00:00Z",
                            "server_received_at": "2026-12-21T20:00:00Z"
                          }
                        ]
                        """.trimIndent()
                    }
                    HttpResult(
                        200,
                        """
                        {
                          "v": 1,
                          "revision": ${syncBodies.size},
                          "unchanged": false,
                          "expires_at": "2026-12-22T20:00:00Z",
                          "excursion_id": "11111111-2222-4333-8444-555555555555",
                          "self_participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                          "host_participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                          "join_code": "K7M9PX",
                          "participants": [
                            { "participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", "display_name": "Alex", "is_host": true, "is_paused": $isPausedReq, "connected": true },
                            { "participant_id": "p-2", "display_name": "Sam", "is_host": false, "is_paused": false, "connected": true }
                          ],
                          "positions": $positionsJson
                        }
                        """.trimIndent(),
                    )
                }
                else -> HttpResult(404, """{"error":"not found"}""")
            }
        }

        val holder = StartExcursionStateHolder(client = LodestarClient(backend), scope = this)
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        runCurrent()
        assertEquals(1, holder.uiState.value.positions.size)

        holder.onTogglePause()
        runCurrent()
        assertTrue(holder.uiState.value.isPaused)
        assertTrue(holder.uiState.value.positions.isEmpty())
        assertTrue(holder.uiState.value.targets.isEmpty())
        assertTrue(syncBodies.last().contains("\"is_paused\":true"))

        holder.onTogglePause()
        runCurrent()
        assertFalse(holder.uiState.value.isPaused)
        assertTrue(syncBodies.last().contains("\"is_paused\":false"))
        assertEquals(1, holder.uiState.value.positions.size)

        holder.dispose()
    }

    @Test
    fun hostPromotionRotateAndExtendUpdateFromSyncAnd404EndsExcursion() = runTest {
        var syncStep = 0
        val backend = FakeBackend { req ->
            when (req.path) {
                "/v1/excursions" -> HttpResult(201, createJson())
                "/v1/excursions/11111111-2222-4333-8444-555555555555/sync" -> {
                    syncStep += 1
                    when (syncStep) {
                        1 -> HttpResult(
                            200,
                            """
                            {
                              "v": 1,
                              "revision": 1,
                              "unchanged": false,
                              "expires_at": "2026-12-22T20:00:00Z",
                              "excursion_id": "11111111-2222-4333-8444-555555555555",
                              "self_participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                              "host_participant_id": "p-old-host",
                              "participants": [
                                { "participant_id": "p-old-host", "display_name": "Old", "is_host": true, "is_paused": false, "connected": true },
                                { "participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", "display_name": "Alex", "is_host": false, "is_paused": false, "connected": true }
                              ],
                              "positions": []
                            }
                            """.trimIndent(),
                        )
                        2 -> HttpResult(
                            200,
                            """
                            {
                              "v": 1,
                              "revision": 2,
                              "unchanged": false,
                              "expires_at": "2026-12-23T20:00:00Z",
                              "excursion_id": "11111111-2222-4333-8444-555555555555",
                              "self_participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                              "host_participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
                              "join_code": "NEW777",
                              "participants": [
                                { "participant_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", "display_name": "Alex", "is_host": true, "is_paused": false, "connected": true }
                              ],
                              "positions": []
                            }
                            """.trimIndent(),
                        )
                        else -> HttpResult(404, """{"error":"excursion not found"}""")
                    }
                }
                else -> HttpResult(404, """{"error":"not found"}""")
            }
        }

        val holder = StartExcursionStateHolder(client = LodestarClient(backend), scope = this)
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        runCurrent()
        assertFalse(holder.uiState.value.isSelfHost)

        advanceTimeBy(4_000L)
        runCurrent()
        assertTrue(holder.uiState.value.isSelfHost)
        assertEquals("NEW-777", holder.uiState.value.activeExcursion?.formattedJoinCode)
        assertEquals("2026-12-23T20:00:00Z", holder.uiState.value.activeExcursion?.expiresAt)

        advanceTimeBy(4_000L)
        runCurrent()
        assertNull(holder.uiState.value.activeExcursion)
        assertEquals(StartExcursionStateHolder.EXCURSION_ENDED_MESSAGE, holder.uiState.value.errorMessage)
        holder.dispose()
    }

    @Test
    fun surfacesCalibrationPromptHidesDuringGpsCourseAndResetsOnLeave() = runTest {
        val backend = FakeBackend { req ->
            when (req.path) {
                "/v1/excursions" -> HttpResult(201, createJson())
                "/v1/excursions/11111111-2222-4333-8444-555555555555/sync" -> HttpResult(
                    200,
                    """
                    {
                      "v": 1,
                      "revision": 1,
                      "unchanged": false,
                      "expires_at": "2026-12-22T20:00:00Z",
                      "participants": [],
                      "positions": []
                    }
                    """.trimIndent(),
                )
                "/v1/excursions/11111111-2222-4333-8444-555555555555/leave" -> HttpResult(204, "")
                else -> HttpResult(404, """{"error":"not found"}""")
            }
        }
        val holder = StartExcursionStateHolder(
            client = LodestarClient(backend),
            scope = this,
            headingController = HybridHeadingController(weightSmoothingAlpha = 1.0),
        )
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        runCurrent()

        holder.onSensorEvent(DeviceSensorEvent.MagnetometerAccuracyChanged(MagnetometerAccuracy.LOW))
        assertTrue(holder.uiState.value.showCalibrationPrompt)

        holder.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(37.7749, -122.4194),
                speedMps = 4.0,
                courseDeg = 120.0,
                accuracyMeters = 4.0,
                elapsedRealtimeMs = 1_000L,
                recordedAtIso = "2026-12-21T20:00:00Z",
            ),
        )
        assertEquals(HeadingSource.GPS_COURSE, holder.uiState.value.headingSource)
        assertFalse(holder.uiState.value.showCalibrationPrompt)

        holder.onLeaveExcursion()
        runCurrent()
        assertNull(holder.uiState.value.activeExcursion)
        assertFalse(holder.uiState.value.needsCalibration)
        assertTrue(backend.requests.any { it.path.endsWith("/leave") })
        holder.dispose()
    }

    @Test
    fun hostActionsUpdateExcursionAndEndClearsActiveState() = runTest {
        val backend = FakeBackend { req ->
            when (req.path) {
                "/v1/excursions" -> HttpResult(201, createJson())
                "/v1/excursions/11111111-2222-4333-8444-555555555555/sync" -> HttpResult(
                    200,
                    """{"v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-22T20:00:00Z","participants":[{"participant_id":"aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee","display_name":"Alex","is_host":true,"is_paused":false,"connected":true}],"positions":[]}""",
                )
                "/v1/excursions/11111111-2222-4333-8444-555555555555/rotate-code" -> HttpResult(200, """{"join_code":"ROT123"}""")
                "/v1/excursions/11111111-2222-4333-8444-555555555555/extend" -> HttpResult(200, """{"expires_at":"2026-12-23T20:00:00Z"}""")
                "/v1/excursions/11111111-2222-4333-8444-555555555555/end" -> HttpResult(204, "")
                else -> HttpResult(404, """{"error":"not found"}""")
            }
        }
        val holder = StartExcursionStateHolder(client = LodestarClient(backend), scope = this)
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        runCurrent()
        assertTrue(holder.uiState.value.isSelfHost)

        holder.onRotateJoinCode()
        runCurrent()
        assertEquals("ROT-123", holder.uiState.value.activeExcursion?.formattedJoinCode)

        holder.onExtendExcursion()
        runCurrent()
        assertEquals("2026-12-23T20:00:00Z", holder.uiState.value.activeExcursion?.expiresAt)

        holder.onRequestEndExcursion()
        holder.onConfirmEndExcursion()
        runCurrent()
        assertNull(holder.uiState.value.activeExcursion)
        holder.dispose()
    }

    @Test
    fun endExcursionRequiresExplicitConfirmationBeforeCallingBackend() = runTest {
        val backend = FakeBackend { req ->
            when (req.path) {
                "/v1/excursions" -> HttpResult(201, createJson())
                "/v1/excursions/11111111-2222-4333-8444-555555555555/sync" -> HttpResult(
                    200,
                    """{"v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-22T20:00:00Z","participants":[{"participant_id":"aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee","display_name":"Alex","is_host":true,"is_paused":false,"connected":true}],"positions":[]}""",
                )
                "/v1/excursions/11111111-2222-4333-8444-555555555555/end" -> HttpResult(204, "")
                else -> HttpResult(404, """{"error":"not found"}""")
            }
        }
        val holder = StartExcursionStateHolder(client = LodestarClient(backend), scope = this)
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        runCurrent()

        holder.onRequestEndExcursion()
        assertTrue(holder.uiState.value.isEndConfirmationVisible)
        assertEquals(0, backend.requests.count { it.path.endsWith("/end") })

        holder.onDismissEndExcursionConfirmation()
        assertFalse(holder.uiState.value.isEndConfirmationVisible)
        assertEquals(0, backend.requests.count { it.path.endsWith("/end") })

        // Confirm without requesting first is a no-op.
        holder.onConfirmEndExcursion()
        runCurrent()
        assertEquals(0, backend.requests.count { it.path.endsWith("/end") })
        assertNotNull(holder.uiState.value.activeExcursion)

        holder.onRequestEndExcursion()
        assertTrue(holder.uiState.value.isEndConfirmationVisible)
        holder.onConfirmEndExcursion()
        runCurrent()
        assertFalse(holder.uiState.value.isEndConfirmationVisible)
        assertEquals(1, backend.requests.count { it.path.endsWith("/end") })
        assertNull(holder.uiState.value.activeExcursion)
        holder.dispose()
    }

    @Test
    fun emitsActionFeedbackForCopyRotateAndExtendAndConsumesById() = runTest {
        val backend = FakeBackend { req ->
            when (req.path) {
                "/v1/excursions" -> HttpResult(201, createJson())
                "/v1/excursions/11111111-2222-4333-8444-555555555555/sync" -> HttpResult(
                    200,
                    """{"v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-22T20:00:00Z","participants":[{"participant_id":"aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee","display_name":"Alex","is_host":true,"is_paused":false,"connected":true}],"positions":[]}""",
                )
                "/v1/excursions/11111111-2222-4333-8444-555555555555/rotate-code" -> HttpResult(200, """{"join_code":"ROT123"}""")
                "/v1/excursions/11111111-2222-4333-8444-555555555555/extend" -> HttpResult(200, """{"expires_at":"2026-12-23T20:00:00Z"}""")
                else -> HttpResult(404, """{"error":"not found"}""")
            }
        }
        val holder = StartExcursionStateHolder(client = LodestarClient(backend), scope = this)
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        runCurrent()

        holder.onJoinCodeCopied()
        val copied = assertNotNull(holder.uiState.value.feedbackEvent)
        assertEquals(FeedbackKind.JOIN_CODE_COPIED, copied.kind)

        holder.onRotateJoinCode()
        runCurrent()
        val rotated = assertNotNull(holder.uiState.value.feedbackEvent)
        assertEquals(FeedbackKind.JOIN_CODE_ROTATED, rotated.kind)
        assertTrue(rotated.id > copied.id)

        // Consuming stale ID must not clear the newer event.
        holder.onConsumeFeedback(copied.id)
        assertEquals(rotated, holder.uiState.value.feedbackEvent)

        holder.onExtendExcursion()
        runCurrent()
        val extended = assertNotNull(holder.uiState.value.feedbackEvent)
        assertEquals(FeedbackKind.EXCURSION_EXTENDED, extended.kind)
        assertTrue(extended.id > rotated.id)

        holder.onConsumeFeedback(extended.id)
        assertNull(holder.uiState.value.feedbackEvent)
        holder.dispose()
    }

    @Test
    fun doesNotEmitSuccessFeedbackWhenHostActionFails() = runTest {
        val backend = FakeBackend { req ->
            when (req.path) {
                "/v1/excursions" -> HttpResult(201, createJson())
                "/v1/excursions/11111111-2222-4333-8444-555555555555/sync" -> HttpResult(
                    200,
                    """{"v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-22T20:00:00Z","participants":[{"participant_id":"aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee","display_name":"Alex","is_host":true,"is_paused":false,"connected":true}],"positions":[]}""",
                )
                "/v1/excursions/11111111-2222-4333-8444-555555555555/rotate-code" -> HttpResult(403, """{"error":"forbidden"}""")
                "/v1/excursions/11111111-2222-4333-8444-555555555555/extend" -> HttpResult(500, """{"error":"server error"}""")
                else -> HttpResult(404, """{"error":"not found"}""")
            }
        }
        val holder = StartExcursionStateHolder(client = LodestarClient(backend), scope = this)
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        runCurrent()

        holder.onRotateJoinCode()
        runCurrent()
        assertNotNull(holder.uiState.value.errorMessage)
        assertNull(holder.uiState.value.feedbackEvent)

        holder.onExtendExcursion()
        runCurrent()
        assertNotNull(holder.uiState.value.errorMessage)
        assertNull(holder.uiState.value.feedbackEvent)
        holder.dispose()
    }

    @Test
    fun nonHostCannotRequestEndConfirmationAndDemotionAutoDismissesDialog() = runTest {
        var syncStep = 0
        val backend = FakeBackend { req ->
            when (req.path) {
                "/v1/excursions" -> HttpResult(201, createJson())
                "/v1/excursions/11111111-2222-4333-8444-555555555555/sync" -> {
                    syncStep += 1
                    val isHost = syncStep == 2
                    HttpResult(
                        200,
                        """{"v":1,"revision":$syncStep,"unchanged":false,"expires_at":"2026-12-22T20:00:00Z","participants":[{"participant_id":"aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee","display_name":"Alex","is_host":$isHost,"is_paused":false,"connected":true}],"positions":[]}""",
                    )
                }
                else -> HttpResult(404, """{"error":"not found"}""")
            }
        }
        val holder = StartExcursionStateHolder(client = LodestarClient(backend), scope = this)
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        runCurrent()

        // Step 1: non-Host cannot open confirmation dialog.
        assertFalse(holder.uiState.value.isSelfHost)
        holder.onRequestEndExcursion()
        assertFalse(holder.uiState.value.isEndConfirmationVisible)

        // Step 2: promoted to Host -> can open confirmation dialog.
        advanceTimeBy(4_000L)
        runCurrent()
        assertTrue(holder.uiState.value.isSelfHost)
        holder.onRequestEndExcursion()
        assertTrue(holder.uiState.value.isEndConfirmationVisible)

        // Step 3: demoted while dialog is open -> auto-dismissed.
        advanceTimeBy(4_000L)
        runCurrent()
        assertFalse(holder.uiState.value.isSelfHost)
        assertFalse(holder.uiState.value.isEndConfirmationVisible)
        holder.dispose()
    }

    @Test
    fun failedEndExcursionKeepsExcursionActiveAndSurfacesError() = runTest {
        val backend = FakeBackend { req ->
            when (req.path) {
                "/v1/excursions" -> HttpResult(201, createJson())
                "/v1/excursions/11111111-2222-4333-8444-555555555555/sync" -> HttpResult(
                    200,
                    """{"v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-22T20:00:00Z","participants":[{"participant_id":"aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee","display_name":"Alex","is_host":true,"is_paused":false,"connected":true}],"positions":[]}""",
                )
                "/v1/excursions/11111111-2222-4333-8444-555555555555/end" -> HttpResult(500, """{"error":"end failed"}""")
                else -> HttpResult(404, """{"error":"not found"}""")
            }
        }
        val holder = StartExcursionStateHolder(client = LodestarClient(backend), scope = this)
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        runCurrent()

        holder.onRequestEndExcursion()
        holder.onConfirmEndExcursion()
        runCurrent()

        assertFalse(holder.uiState.value.isEndConfirmationVisible)
        assertNotNull(holder.uiState.value.activeExcursion)
        assertEquals("end failed", holder.uiState.value.errorMessage)
        holder.dispose()
    }

    @Test
    fun confirmEndExcursionCancelsInFlightRotateAndEndsExcursion() = runTest {
        val rotateGate = CompletableDeferred<HttpResult>()
        val requestedPaths = mutableListOf<String>()
        val transport = object : HttpTransport {
            override suspend fun execute(request: HttpRequest): HttpResult {
                requestedPaths.add(request.path)
                return when (request.path) {
                    "/v1/excursions" -> HttpResult(201, createJson())
                    "/v1/excursions/11111111-2222-4333-8444-555555555555/sync" -> HttpResult(
                        200,
                        """{"v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-22T20:00:00Z","participants":[{"participant_id":"aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee","display_name":"Alex","is_host":true,"is_paused":false,"connected":true}],"positions":[]}""",
                    )
                    "/v1/excursions/11111111-2222-4333-8444-555555555555/rotate-code" -> rotateGate.await()
                    "/v1/excursions/11111111-2222-4333-8444-555555555555/end" -> HttpResult(204, "")
                    else -> HttpResult(404, """{"error":"not found"}""")
                }
            }
        }
        val holder = StartExcursionStateHolder(client = LodestarClient(transport), scope = this)
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        runCurrent()

        holder.onRotateJoinCode()
        runCurrent()
        assertTrue(requestedPaths.any { it.endsWith("/rotate-code") })

        holder.onRequestEndExcursion()
        holder.onConfirmEndExcursion()
        runCurrent()

        assertTrue(requestedPaths.any { it.endsWith("/end") })
        assertNull(holder.uiState.value.activeExcursion)
        assertFalse(holder.uiState.value.isEndConfirmationVisible)
        rotateGate.cancel()
        holder.dispose()
    }

    @Test
    fun leaveClearsFeedbackAndConfirmationAndIdleCopyEmitsNothing() = runTest {
        val backend = FakeBackend { req ->
            when (req.path) {
                "/v1/excursions" -> HttpResult(201, createJson())
                "/v1/excursions/11111111-2222-4333-8444-555555555555/sync" -> HttpResult(
                    200,
                    """{"v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-22T20:00:00Z","participants":[{"participant_id":"aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee","display_name":"Alex","is_host":true,"is_paused":false,"connected":true}],"positions":[]}""",
                )
                "/v1/excursions/11111111-2222-4333-8444-555555555555/leave" -> HttpResult(204, "")
                else -> HttpResult(404, """{"error":"not found"}""")
            }
        }
        val holder = StartExcursionStateHolder(client = LodestarClient(backend), scope = this)
        // Idle copy emits nothing.
        holder.onJoinCodeCopied()
        assertNull(holder.uiState.value.feedbackEvent)

        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        runCurrent()

        // Consecutive identical feedback events get strictly increasing IDs.
        holder.onJoinCodeCopied()
        val first = assertNotNull(holder.uiState.value.feedbackEvent)
        holder.onJoinCodeCopied()
        val second = assertNotNull(holder.uiState.value.feedbackEvent)
        assertEquals(FeedbackKind.JOIN_CODE_COPIED, second.kind)
        assertTrue(second.id > first.id)

        holder.onRequestEndExcursion()
        assertTrue(holder.uiState.value.isEndConfirmationVisible)

        holder.onLeaveExcursion()
        runCurrent()
        assertNull(holder.uiState.value.feedbackEvent)
        assertFalse(holder.uiState.value.isEndConfirmationVisible)
        assertNull(holder.uiState.value.activeExcursion)
        holder.dispose()
    }

    @Test
    fun surfacesServerErrorAndClearsItWhenUserEditsDisplayName() = runTest {
        val backend = FakeBackend {
            HttpResult(400, """{"error":"bad name"}""")
        }
        val holder = StartExcursionStateHolder(client = LodestarClient(backend), scope = this)
        holder.onDisplayNameChange("Alex")
        holder.onStartExcursion()
        runCurrent()
        assertEquals("bad name", holder.uiState.value.errorMessage)

        holder.onDisplayNameChange("Alex 2")
        assertNull(holder.uiState.value.errorMessage)
        holder.dispose()
    }
}
