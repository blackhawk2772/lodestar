package dev.lodestar.shared

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ExcursionControllerTest {

    @Test
    fun deadZonePreservesLastKnownPositionAgesStalenessAndRecoversOnNetworkAvailable() = runTest {
        var nowMs = 1_700_000_000_000L
        var failSync = false
        var syncCalls = 0

        val transport = HttpTransport { req ->
            when {
                req.path == "/v1/excursions" -> HttpResult(
                    201,
                    """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> {
                    syncCalls += 1
                    if (failSync) {
                        HttpResult(503, """{"error":"unavailable"}""")
                    } else {
                        HttpResult(
                            200,
                            """{
                                "v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-24T12:00:00Z",
                                "excursion_id":"exc-1","self_participant_id":"p-self","host_participant_id":"p-self",
                                "join_code":"K7M9PX",
                                "participants":[
                                    {"participant_id":"p-self","display_name":"Alex","is_host":true,"is_paused":false,"connected":true},
                                    {"participant_id":"p-buddy","display_name":"Buddy","is_host":false,"is_paused":false,"connected":true}
                                ],
                                "positions":[
                                    {"target_id":"p-buddy","target_kind":"participant","lat":37.7758,"lng":-122.4194,"recorded_at":"2023-11-14T22:13:20Z","server_received_at":"2023-11-14T22:13:20Z"}
                                ]
                            }""",
                        )
                    }
                }
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        val controller = ExcursionController(
            client = LodestarClient(transport),
            scope = backgroundScope,
            nowEpochMsProvider = { nowMs },
        )
        controller.createExcursion("Alex")
        runCurrent()
        assertEquals(ConnectionPhase.CONNECTED, controller.state.value.connectionPhase)
        assertEquals(1, controller.state.value.targets.size)
        assertFalse(controller.state.value.targets.first().isStale)

        // Enter dead zone (transient 503).
        failSync = true
        advanceTimeBy(4_000L)
        runCurrent()
        assertEquals(ConnectionPhase.RECONNECTING, controller.state.value.connectionPhase)
        assertEquals(1, controller.state.value.targets.size)

        // Clock advances 3 minutes -> last-known Target ages to stale.
        nowMs += 180_000L
        controller.onClockTick()
        assertTrue(controller.state.value.targets.first().isStale)
        assertEquals("3m ago", controller.state.value.targets.first().stalenessLabel)

        // Signal returns -> immediate sync recovers to CONNECTED without waiting for max backoff.
        val callsBeforeRecovery = syncCalls
        failSync = false
        controller.onNetworkAvailable()
        runCurrent()
        assertTrue(syncCalls > callsBeforeRecovery)
        assertEquals(ConnectionPhase.CONNECTED, controller.state.value.connectionPhase)
        controller.dispose()
    }

    @Test
    fun unauthorized401StopsPollingAndSurfacesError() = runTest {
        var syncCalls = 0
        val transport = HttpTransport { req ->
            when {
                req.path == "/v1/excursions" -> HttpResult(
                    201,
                    """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> {
                    syncCalls += 1
                    HttpResult(401, """{"error":"invalid token"}""")
                }
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        val controller = ExcursionController(
            client = LodestarClient(transport),
            scope = backgroundScope,
        )
        controller.createExcursion("Alex")
        runCurrent()
        assertNull(controller.state.value.activeExcursion)
        assertNotNull(controller.state.value.errorMessage)
        assertEquals(1, syncCalls)

        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(1, syncCalls)
        controller.dispose()
    }

    @Test
    fun notFound404StopsPollingClearsActiveExcursionAndSurfacesEndedMessage() = runTest {
        var syncCalls = 0
        val transport = HttpTransport { req ->
            when {
                req.path == "/v1/excursions" -> HttpResult(
                    201,
                    """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> {
                    syncCalls += 1
                    HttpResult(404, """{"error":"excursion_not_found"}""")
                }
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        val controller = ExcursionController(
            client = LodestarClient(transport),
            scope = backgroundScope,
        )
        controller.createExcursion("Alex")
        runCurrent()
        assertNull(controller.state.value.activeExcursion)
        assertEquals(ExcursionController.EXCURSION_ENDED_MESSAGE, controller.state.value.errorMessage)
        assertEquals(1, syncCalls)

        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(1, syncCalls)
        controller.dispose()
    }

    @Test
    fun pauseEnforcesReciprocitySuppressesPositionUploadAndResumeRestoresTargets() = runTest {
        val syncBodies = mutableListOf<String>()
        val transport = HttpTransport { req ->
            when {
                req.path == "/v1/excursions" -> HttpResult(
                    201,
                    """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> {
                    val body = req.jsonBody.orEmpty()
                    syncBodies.add(body)
                    val paused = body.contains("\"is_paused\":true")
                    val positionsJson = if (paused) {
                        "[]"
                    } else {
                        """[{"target_id":"p-buddy","target_kind":"participant","lat":37.7758,"lng":-122.4194,"recorded_at":"2023-11-14T22:13:20Z","server_received_at":"2023-11-14T22:13:20Z"}]"""
                    }
                    HttpResult(
                        200,
                        """{"v":1,"revision":${syncBodies.size},"unchanged":false,"expires_at":"2026-12-24T12:00:00Z","excursion_id":"exc-1","self_participant_id":"p-self","host_participant_id":"p-self","join_code":"K7M9PX","participants":[{"participant_id":"p-self","display_name":"Alex","is_host":true,"is_paused":$paused,"connected":true},{"participant_id":"p-buddy","display_name":"Buddy","is_host":false,"is_paused":false,"connected":true}],"positions":$positionsJson}""",
                    )
                }
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        val controller = ExcursionController(
            client = LodestarClient(transport),
            scope = backgroundScope,
        )
        controller.createExcursion("Alex")
        runCurrent()
        assertEquals(1, controller.state.value.targets.size)

        controller.togglePause()
        assertTrue(controller.state.value.isPaused)
        assertTrue(controller.state.value.positions.isEmpty())
        assertTrue(controller.state.value.targets.isEmpty())

        // While paused, incoming GPS fixes must NOT be uploaded.
        controller.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(37.7749, -122.4194),
                speedMps = 4.0,
                recordedAtIso = "2023-11-14T22:13:20Z",
                elapsedRealtimeMs = 1_000L,
            ),
        )
        runCurrent()
        val pausedBody = syncBodies.last()
        assertTrue(pausedBody.contains("\"is_paused\":true"))
        assertFalse(pausedBody.contains("37.7749"))
        assertTrue(controller.state.value.targets.isEmpty())

        controller.togglePause()
        runCurrent()
        assertFalse(controller.state.value.isPaused)
        assertTrue(syncBodies.last().contains("\"is_paused\":false"))
        assertEquals(1, controller.state.value.targets.size)
        controller.dispose()
    }

    @Test
    fun leaveExcursionCallsBackendStopsSyncAndResetsState() = runTest {
        var leaveCalls = 0
        var syncCalls = 0
        val transport = HttpTransport { req ->
            when {
                req.path == "/v1/excursions" -> HttpResult(
                    201,
                    """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> {
                    syncCalls += 1
                    HttpResult(
                        200,
                        """{"v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-24T12:00:00Z","excursion_id":"exc-1","self_participant_id":"p-self","host_participant_id":"p-self","join_code":"K7M9PX","participants":[{"participant_id":"p-self","display_name":"Alex","is_host":true,"is_paused":false,"connected":true}],"positions":[]}""",
                    )
                }
                req.path == "/v1/excursions/exc-1/leave" -> {
                    leaveCalls += 1
                    HttpResult(204, "")
                }
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        val controller = ExcursionController(
            client = LodestarClient(transport),
            scope = backgroundScope,
        )
        controller.createExcursion("Alex")
        runCurrent()
        assertNotNull(controller.state.value.activeExcursion)
        val syncBeforeLeave = syncCalls

        controller.leaveExcursion()
        runCurrent()
        assertEquals(1, leaveCalls)
        assertNull(controller.state.value.activeExcursion)
        assertTrue(controller.state.value.participants.isEmpty())
        assertTrue(controller.state.value.positions.isEmpty())

        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals(syncBeforeLeave, syncCalls)
        controller.dispose()
    }

    @Test
    fun syncUpdatesHostPromotionJoinCodeAndExpiry() = runTest {
        var step = 0
        val transport = HttpTransport { req ->
            when {
                req.path == "/v1/excursions/join" -> HttpResult(
                    200,
                    """{"excursion_id":"exc-1","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> {
                    step += 1
                    if (step == 1) {
                        HttpResult(
                            200,
                            """{"v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-24T12:00:00Z","excursion_id":"exc-1","self_participant_id":"p-self","host_participant_id":"p-other","participants":[{"participant_id":"p-other","display_name":"Other","is_host":true,"is_paused":false,"connected":true},{"participant_id":"p-self","display_name":"Alex","is_host":false,"is_paused":false,"connected":true}],"positions":[]}""",
                        )
                    } else {
                        HttpResult(
                            200,
                            """{"v":1,"revision":2,"unchanged":false,"expires_at":"2026-12-25T12:00:00Z","excursion_id":"exc-1","self_participant_id":"p-self","host_participant_id":"p-self","join_code":"NEW999","participants":[{"participant_id":"p-self","display_name":"Alex","is_host":true,"is_paused":false,"connected":true}],"positions":[]}""",
                        )
                    }
                }
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        val controller = ExcursionController(
            client = LodestarClient(transport),
            scope = backgroundScope,
        )
        controller.joinExcursion("K7M9PX", "Alex")
        runCurrent()
        assertFalse(controller.state.value.isSelfHost)

        advanceTimeBy(4_000L)
        runCurrent()
        assertTrue(controller.state.value.isSelfHost)
        assertEquals("NEW999", controller.state.value.activeExcursion?.joinCode)
        assertEquals("NEW-999", controller.state.value.activeExcursion?.formattedJoinCode)
        assertEquals("2026-12-25T12:00:00Z", controller.state.value.activeExcursion?.expiresAt)
        controller.dispose()
    }

    @Test
    fun inFlightCreateAndJoinPreventDoubleSubmit() = runTest {
        val gate = CompletableDeferred<HttpResult>()
        var createCalls = 0
        var joinCalls = 0
        val transport = HttpTransport { req ->
            when (req.path) {
                "/v1/excursions" -> {
                    createCalls += 1
                    gate.await()
                }
                "/v1/excursions/join" -> {
                    joinCalls += 1
                    gate.await()
                }
                "/v1/excursions/exc-1/sync" -> HttpResult(
                    200,
                    """{"v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-24T12:00:00Z","participants":[],"positions":[]}""",
                )
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        val controller = ExcursionController(
            client = LodestarClient(transport),
            scope = backgroundScope,
        )
        controller.createExcursion("Alex")
        runCurrent()
        assertTrue(controller.state.value.isLoading)

        // Duplicate create or join while in-flight is ignored.
        controller.createExcursion("Alex")
        controller.joinExcursion("K7M9PX", "Alex")
        runCurrent()
        assertEquals(1, createCalls)
        assertEquals(0, joinCalls)

        gate.complete(
            HttpResult(
                201,
                """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
            ),
        )
        runCurrent()
        assertFalse(controller.state.value.isLoading)
        assertNotNull(controller.state.value.activeExcursion)
        controller.dispose()
    }

    @Test
    fun staleExcursionIdGuardsIgnoreMismatchedIdAndApplyMatchingId() = runTest {
        val transport = HttpTransport { req ->
            when {
                req.path == "/v1/excursions" -> HttpResult(
                    201,
                    """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> HttpResult(
                    200,
                    """{"v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-24T12:00:00Z","participants":[],"positions":[]}""",
                )
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        val controller = ExcursionController(
            client = LodestarClient(transport),
            scope = backgroundScope,
        )
        controller.createExcursion("Alex")
        runCurrent()

        assertFalse(
            controller.updateActiveExcursion("exc-stale") {
                it.copy(joinCode = "BAD000", formattedJoinCode = "BAD-000")
            },
        )
        assertEquals("K7M9PX", controller.state.value.activeExcursion?.joinCode)

        controller.setErrorForExcursion("exc-stale", "stale error")
        assertNull(controller.state.value.errorMessage)

        controller.endExcursionLocally("exc-stale")
        assertNotNull(controller.state.value.activeExcursion)

        assertTrue(
            controller.updateActiveExcursion("exc-1") {
                it.copy(joinCode = "NEW123", formattedJoinCode = "NEW-123")
            },
        )
        assertEquals("NEW123", controller.state.value.activeExcursion?.joinCode)

        controller.setErrorForExcursion("exc-1", "real error")
        assertEquals("real error", controller.state.value.errorMessage)

        controller.endExcursionLocally("exc-1")
        assertNull(controller.state.value.activeExcursion)
        controller.dispose()
    }

    @Test
    fun displacementGateSuppressesSmallMovesAndPublishesOnThresholdOrHeartbeat() = runTest {
        val syncBodies = mutableListOf<String>()
        val transport = HttpTransport { req ->
            when {
                req.path == "/v1/excursions" -> HttpResult(
                    201,
                    """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> {
                    syncBodies.add(req.jsonBody.orEmpty())
                    HttpResult(
                        200,
                        """{"v":1,"revision":${syncBodies.size},"unchanged":false,"expires_at":"2026-12-24T12:00:00Z","participants":[],"positions":[]}""",
                    )
                }
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        val controller = ExcursionController(
            client = LodestarClient(transport),
            scope = backgroundScope,
        )
        controller.createExcursion("Alex")
        runCurrent()

        // First fix always publishes.
        controller.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(latDeg = 37.774900, lngDeg = -122.419400),
                speedMps = 4.0,
                recordedAtIso = "2023-11-14T22:13:20Z",
                elapsedRealtimeMs = 1_000L,
            ),
        )
        advanceTimeBy(4_000L)
        runCurrent()
        assertTrue(syncBodies.any { it.contains("2023-11-14T22:13:20Z") })

        // Tiny <3m move inside heartbeat window does NOT replace published position.
        syncBodies.clear()
        controller.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(latDeg = 37.774905, lngDeg = -122.419400),
                speedMps = 4.0,
                recordedAtIso = "2023-11-14T22:13:25Z",
                elapsedRealtimeMs = 6_000L,
            ),
        )
        advanceTimeBy(4_000L)
        runCurrent()
        assertTrue(syncBodies.none { it.contains("2023-11-14T22:13:25Z") })

        // Move >=3m publishes immediately.
        syncBodies.clear()
        controller.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(latDeg = 37.775000, lngDeg = -122.419400),
                speedMps = 4.0,
                recordedAtIso = "2023-11-14T22:13:30Z",
                elapsedRealtimeMs = 11_000L,
            ),
        )
        advanceTimeBy(4_000L)
        runCurrent()
        assertTrue(syncBodies.any { it.contains("2023-11-14T22:13:30Z") })

        // Small move after 30s heartbeat also publishes.
        syncBodies.clear()
        controller.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(latDeg = 37.775005, lngDeg = -122.419400),
                speedMps = 4.0,
                recordedAtIso = "2023-11-14T22:14:02Z",
                elapsedRealtimeMs = 43_000L,
            ),
        )
        advanceTimeBy(4_000L)
        runCurrent()
        assertTrue(syncBodies.any { it.contains("2023-11-14T22:14:02Z") })
        controller.dispose()
    }

    @Test
    fun adaptiveCadenceTransitionsAcrossBackgroundLowBatteryAndStationary() = runTest {
        val transport = HttpTransport { HttpResult(404, """{"error":"not_found"}""") }
        val controller = ExcursionController(
            client = LodestarClient(transport),
            scope = backgroundScope,
        )

        assertEquals(CadenceMode.MOVING_ACTIVE, controller.state.value.gpsRequestProfile.mode)

        controller.onDevicePowerOrAppState(isBackgrounded = true)
        assertEquals(CadenceMode.BACKGROUND, controller.state.value.gpsRequestProfile.mode)
        assertEquals(20_000L, controller.state.value.gpsRequestProfile.minIntervalMs)

        controller.onDevicePowerOrAppState(isLowBattery = true)
        assertEquals(CadenceMode.LOW_BATTERY, controller.state.value.gpsRequestProfile.mode)

        controller.onDevicePowerOrAppState(isBackgrounded = false, isLowBattery = false)
        assertEquals(CadenceMode.MOVING_ACTIVE, controller.state.value.gpsRequestProfile.mode)

        controller.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(37.7749, -122.4194),
                speedMps = 0.0,
                recordedAtIso = "2023-11-14T22:13:20Z",
                elapsedRealtimeMs = 1_000L,
            ),
        )
        assertEquals(CadenceMode.STATIONARY_FOREGROUND, controller.state.value.gpsRequestProfile.mode)
        assertEquals(10_000L, controller.state.value.gpsRequestProfile.minIntervalMs)
        controller.dispose()
    }

    @Test
    fun multipathTeleportIsDiscardedBeforeStateUpdateOrSyncUpload() = runTest {
        val syncBodies = mutableListOf<String>()
        val transport = HttpTransport { req ->
            when {
                req.path == "/v1/excursions" -> HttpResult(
                    201,
                    """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> {
                    syncBodies.add(req.jsonBody.orEmpty())
                    HttpResult(
                        200,
                        """{"v":1,"revision":${syncBodies.size},"unchanged":false,"expires_at":"2026-12-24T12:00:00Z","excursion_id":"exc-1","self_participant_id":"p-self","host_participant_id":"p-self","join_code":"K7M9PX","participants":[{"participant_id":"p-self","display_name":"Alex","is_host":true,"is_paused":false,"connected":true}],"positions":[]}""",
                    )
                }
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        val controller = ExcursionController(
            client = LodestarClient(transport),
            scope = backgroundScope,
        )
        controller.createExcursion("Alex")
        runCurrent()

        val origin = GeoPoint(latDeg = 37.7749, lngDeg = -122.4194)
        controller.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = origin,
                accuracyMeters = 5.0,
                speedMps = 0.0,
                recordedAtIso = "2023-11-14T22:13:20Z",
                elapsedRealtimeMs = 1_000L,
            ),
        )
        assertEquals(origin, controller.state.value.selfPosition)

        // ~500 m multipath jump in 2 s must be dropped without feeding hybrid heading.
        syncBodies.clear()
        val spike = GeoPoint(latDeg = 37.7794, lngDeg = -122.4194)
        controller.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = spike,
                accuracyMeters = 10.0,
                courseDeg = 180.0,
                speedMps = 10.0,
                recordedAtIso = "2023-11-14T22:13:22Z",
                elapsedRealtimeMs = 3_000L,
            ),
        )
        advanceTimeBy(4_000L)
        runCurrent()
        assertEquals(origin, controller.state.value.selfPosition)
        assertEquals(HeadingSource.MAGNETOMETER, controller.state.value.headingSource)
        assertTrue(syncBodies.none { it.contains("37.7794") })

        // Leaving an Excursion resets positionFilter so a fresh distant Position is accepted verbatim.
        controller.leaveExcursion()
        runCurrent()
        val relocated = GeoPoint(latDeg = 40.7128, lngDeg = -74.0060)
        controller.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = relocated,
                accuracyMeters = 5.0,
                speedMps = 0.0,
                recordedAtIso = "2023-11-14T22:13:25Z",
                elapsedRealtimeMs = 4_000L,
            ),
        )
        assertEquals(relocated, controller.state.value.selfPosition)
        controller.dispose()
    }
}
