package dev.lodestar.wear

import dev.lodestar.shared.DeviceSensorEvent
import dev.lodestar.shared.GeoPoint
import dev.lodestar.shared.HeadingSource
import dev.lodestar.shared.HttpMethod
import dev.lodestar.shared.HttpRequest
import dev.lodestar.shared.HttpResult
import dev.lodestar.shared.HttpTransport
import dev.lodestar.shared.LodestarClient
import dev.lodestar.shared.MagnetometerAccuracy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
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
class WearExcursionStateHolderTest {

    @Test
    fun displayNamePersistsAcrossColdStarts() = runTest {
        val store = InMemoryDisplayNameStore()
        val transport = ScriptedTransport()

        val firstLaunch = newHolder(store, transport)
        firstLaunch.onDisplayNameChange("Alex")
        assertEquals("Alex", store.load())
        assertEquals("Alex", firstLaunch.uiState.value.displayName)
        firstLaunch.dispose()

        val secondLaunch = newHolder(store, transport)
        assertEquals("Alex", secondLaunch.uiState.value.displayName)
        assertTrue(secondLaunch.uiState.value.canCreate)
        assertFalse(secondLaunch.uiState.value.canJoin)
        secondLaunch.dispose()
    }

    @Test
    fun joinNormalizesCrockfordBase32AndRejectsInvalidCodes() = runTest {
        val store = InMemoryDisplayNameStore("Maya")
        val transport = ScriptedTransport()
        val holder = newHolder(store, transport)

        holder.onJoinCodeChange("ab-12")
        assertFalse(holder.uiState.value.canJoin)

        holder.onJoinCodeChange("k7m-olx")
        assertTrue(holder.uiState.value.canJoin)

        transport.enqueue { req ->
            when {
                req.method == HttpMethod.POST && req.path == "/v1/excursions/join" -> {
                    assertTrue(req.jsonBody!!.contains("\"join_code\":\"K7M01X\""))
                    assertTrue(req.jsonBody!!.contains("\"display_name\":\"Maya\""))
                    HttpResult(
                        200,
                        """{"excursion_id":"exc-1","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                    )
                }
                req.path == "/v1/excursions/exc-1/sync" -> HttpResult(
                    200,
                    """{"v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-24T12:00:00Z","excursion_id":"exc-1","self_participant_id":"p-self","host_participant_id":"p-host","participants":[{"participant_id":"p-self","display_name":"Maya","is_host":false,"is_paused":false,"connected":true},{"participant_id":"p-host","display_name":"Ben","is_host":true,"is_paused":false,"connected":true}],"positions":[]}""",
                )
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        holder.onJoinExcursion()
        runCurrent()

        val active = holder.uiState.value.activeExcursion
        assertNotNull(active)
        assertEquals("K7M01X", active.joinCode)
        assertEquals("K7M-01X", active.formattedJoinCode)
        assertEquals(WearScreen.COMPASS, holder.uiState.value.currentScreen)
        holder.dispose()
    }

    @Test
    fun createStartsExcursionAsHostAndAutoFocusesNearestTarget() = runTest {
        val store = InMemoryDisplayNameStore("Alex")
        val nowMs = 1_700_000_000_000L
        val transport = ScriptedTransport()
        val holder = newHolder(store, transport, nowEpochMs = { nowMs })

        transport.enqueue { req ->
            when {
                req.method == HttpMethod.POST && req.path == "/v1/excursions" -> HttpResult(
                    201,
                    """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-secret","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> HttpResult(
                    200,
                    """{
                        "v":1,"revision":3,"unchanged":false,"expires_at":"2026-12-24T12:00:00Z",
                        "excursion_id":"exc-1","self_participant_id":"p-self","host_participant_id":"p-self",
                        "join_code":"K7M9PX",
                        "participants":[
                            {"participant_id":"p-self","display_name":"Alex","is_host":true,"is_paused":false,"connected":true},
                            {"participant_id":"p-far","display_name":"Far Friend","is_host":false,"is_paused":false,"connected":true},
                            {"participant_id":"p-near","display_name":"Near Friend","is_host":false,"is_paused":false,"connected":true}
                        ],
                        "positions":[
                            {"target_id":"p-far","target_kind":"participant","lat":37.7849,"lng":-122.4194,"alt_m":150.0,"recorded_at":"2023-11-14T22:13:20Z","server_received_at":"2023-11-14T22:13:20Z"},
                            {"target_id":"p-near","target_kind":"participant","lat":37.7758,"lng":-122.4194,"alt_m":112.0,"recorded_at":"2023-11-14T22:13:20Z","server_received_at":"2023-11-14T22:11:20Z"}
                        ]
                    }""",
                )
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        holder.onCreateExcursion()
        runCurrent()

        holder.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(latDeg = 37.7749, lngDeg = -122.4194, altMeters = 100.0),
                speedMps = 0.0,
                courseDeg = null,
                declinationDeg = 0.0,
                recordedAtIso = "2023-11-14T22:13:20Z",
                elapsedRealtimeMs = 1_000L,
            ),
        )
        holder.onSensorEvent(DeviceSensorEvent.MagneticHeading(magneticAzimuthDeg = 90.0, elapsedRealtimeMs = 1_100L))
        holder.onSensorEvent(DeviceSensorEvent.MagnetometerAccuracyChanged(MagnetometerAccuracy.LOW))
        runCurrent()

        val state = holder.uiState.value
        assertTrue(state.isSelfHost)
        val focused = state.focusedTarget
        assertNotNull(focused)
        assertEquals("p-near", focused.targetId)
        assertEquals("Near Friend", focused.displayName)
        assertEquals(-90.0, focused.relativeBearingDeg!!, 1.0)
        assertEquals(100.0, focused.distanceMeters!!, 5.0)
        assertEquals(12.0, focused.elevationDeltaMeters!!, 0.1)
        assertTrue(focused.isStale)
        assertEquals("2m ago", focused.stalenessLabel)
        assertTrue(state.showCalibrationPrompt)
        // Zero PII / secret leaks in toString()
        assertFalse(state.activeExcursion.toString().contains("tok-secret"))
        holder.dispose()
    }

    @Test
    fun hybridHeadingSuppressesCalibrationPromptWhenUsingGpsCourse() = runTest {
        val store = InMemoryDisplayNameStore("Alex")
        val transport = ScriptedTransport()
        val holder = newHolder(store, transport)

        holder.onSensorEvent(DeviceSensorEvent.MagnetometerAccuracyChanged(MagnetometerAccuracy.LOW))
        assertTrue(holder.uiState.value.showCalibrationPrompt)

        // Repeated high-speed GPS Positions shift HybridHeadingController to GPS_COURSE.
        var t = 1_000L
        repeat(10) {
            holder.onSensorEvent(
                DeviceSensorEvent.PositionFix(
                    position = GeoPoint(latDeg = 37.7749, lngDeg = -122.4194),
                    speedMps = 4.0,
                    courseDeg = 180.0,
                    declinationDeg = 0.0,
                    recordedAtIso = "2023-11-14T22:13:20Z",
                    elapsedRealtimeMs = t,
                ),
            )
            t += 1_000L
        }

        assertEquals(HeadingSource.GPS_COURSE, holder.uiState.value.headingSource)
        assertFalse(holder.uiState.value.showCalibrationPrompt)
        holder.dispose()
    }

    @Test
    fun selectingTargetOnParticipantListLocksCompassAndReturnsToCompassScreen() = runTest {
        val store = InMemoryDisplayNameStore("Alex")
        val transport = ScriptedTransport()
        val holder = newHolder(store, transport)

        transport.enqueue { req ->
            when {
                req.path == "/v1/excursions" -> HttpResult(
                    201,
                    """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> HttpResult(
                    200,
                    """{
                        "v":1,"revision":2,"unchanged":false,"expires_at":"2026-12-24T12:00:00Z",
                        "excursion_id":"exc-1","self_participant_id":"p-self","host_participant_id":"p-self",
                        "join_code":"K7M9PX",
                        "participants":[
                            {"participant_id":"p-self","display_name":"Alex","is_host":true,"is_paused":false,"connected":true},
                            {"participant_id":"p-near","display_name":"Near","is_host":false,"is_paused":false,"connected":true},
                            {"participant_id":"p-far","display_name":"Far","is_host":false,"is_paused":false,"connected":true}
                        ],
                        "positions":[
                            {"target_id":"p-near","target_kind":"participant","lat":37.7758,"lng":-122.4194,"recorded_at":"2023-11-14T22:13:20Z","server_received_at":"2023-11-14T22:13:20Z"},
                            {"target_id":"p-far","target_kind":"participant","lat":37.7849,"lng":-122.4194,"recorded_at":"2023-11-14T22:13:20Z","server_received_at":"2023-11-14T22:13:20Z"}
                        ]
                    }""",
                )
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        holder.onCreateExcursion()
        runCurrent()
        holder.onNavigateToScreen(WearScreen.PARTICIPANTS)
        assertEquals(WearScreen.PARTICIPANTS, holder.uiState.value.currentScreen)

        holder.onSelectTarget("p-far")
        assertEquals(WearScreen.COMPASS, holder.uiState.value.currentScreen)
        assertEquals("p-far", holder.uiState.value.focusedTargetId)

        // New GPS Position keeps the explicitly selected Target locked instead of snapping back to Near.
        holder.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(latDeg = 37.7749, lngDeg = -122.4194),
                recordedAtIso = "2023-11-14T22:13:20Z",
                elapsedRealtimeMs = 1_000L,
            ),
        )
        assertEquals("p-far", holder.uiState.value.focusedTarget?.targetId)
        holder.dispose()
    }

    @Test
    fun readOnlyJoinCodeVisibleOnlyWhenSelfIsHost() = runTest {
        val store = InMemoryDisplayNameStore("Maya")
        val transport = ScriptedTransport()
        val holder = newHolder(store, transport)
        var promoted = false

        transport.enqueue { req ->
            when {
                req.path == "/v1/excursions/join" -> HttpResult(
                    200,
                    """{"excursion_id":"exc-1","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> {
                    val hostId = if (promoted) "p-self" else "p-other"
                    val joinCodeField = if (promoted) "\"join_code\":\"K7M9PX\"," else ""
                    HttpResult(
                        200,
                        """{"v":1,"revision":${if (promoted) 2 else 1},"unchanged":false,"expires_at":"2026-12-24T12:00:00Z","excursion_id":"exc-1","self_participant_id":"p-self","host_participant_id":"$hostId",$joinCodeField"participants":[{"participant_id":"p-self","display_name":"Maya","is_host":$promoted,"is_paused":false,"connected":true}],"positions":[]}""",
                    )
                }
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        holder.onJoinCodeChange("K7M9PX")
        holder.onJoinExcursion()
        runCurrent()
        assertFalse(holder.uiState.value.isSelfHost)
        assertFalse(holder.uiState.value.showReadOnlyJoinCode)

        promoted = true
        holder.onNetworkAvailable()
        runCurrent()
        assertTrue(holder.uiState.value.isSelfHost)
        assertTrue(holder.uiState.value.showReadOnlyJoinCode)
        assertEquals("K7M-9PX", holder.uiState.value.activeExcursion?.formattedJoinCode)
        holder.dispose()
    }

    @Test
    fun pauseEnforcesReciprocityAndResumeRestoresTargets() = runTest {
        val store = InMemoryDisplayNameStore("Alex")
        val transport = ScriptedTransport()
        val holder = newHolder(store, transport)
        var lastPausedSent: Boolean? = null

        transport.enqueue { req ->
            when {
                req.path == "/v1/excursions" -> HttpResult(
                    201,
                    """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> {
                    val paused = req.jsonBody!!.contains("\"is_paused\":true")
                    lastPausedSent = paused
                    val positionsJson = if (paused) {
                        "[]"
                    } else {
                        """[{"target_id":"p-buddy","target_kind":"participant","lat":37.7758,"lng":-122.4194,"recorded_at":"2023-11-14T22:13:20Z","server_received_at":"2023-11-14T22:13:20Z"}]"""
                    }
                    HttpResult(
                        200,
                        """{"v":1,"revision":${if (paused) 2 else 3},"unchanged":false,"expires_at":"2026-12-24T12:00:00Z","excursion_id":"exc-1","self_participant_id":"p-self","host_participant_id":"p-self","join_code":"K7M9PX","participants":[{"participant_id":"p-self","display_name":"Alex","is_host":true,"is_paused":$paused,"connected":true},{"participant_id":"p-buddy","display_name":"Buddy","is_host":false,"is_paused":false,"connected":true}],"positions":$positionsJson}""",
                    )
                }
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        holder.onCreateExcursion()
        runCurrent()
        assertEquals(1, holder.uiState.value.targets.size)

        holder.onTogglePause()
        assertTrue(holder.uiState.value.isPaused)
        assertTrue(holder.uiState.value.targets.isEmpty())
        assertNull(holder.uiState.value.focusedTarget)
        runCurrent()
        assertEquals(true, lastPausedSent)
        assertTrue(holder.uiState.value.targets.isEmpty())

        holder.onTogglePause()
        runCurrent()
        assertEquals(false, lastPausedSent)
        assertEquals(1, holder.uiState.value.targets.size)
        assertEquals("p-buddy", holder.uiState.value.focusedTarget?.targetId)
        holder.dispose()
    }

    @Test
    fun leaveCallsBackendAndReturnsToOnboardingKeepingDisplayName() = runTest {
        val store = InMemoryDisplayNameStore("Alex")
        val transport = ScriptedTransport()
        val holder = newHolder(store, transport)
        var leaveCalled = false

        transport.enqueue { req ->
            when {
                req.path == "/v1/excursions" -> HttpResult(
                    201,
                    """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> HttpResult(
                    200,
                    """{"v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-24T12:00:00Z","excursion_id":"exc-1","self_participant_id":"p-self","host_participant_id":"p-self","join_code":"K7M9PX","participants":[],"positions":[]}""",
                )
                req.path == "/v1/excursions/exc-1/leave" -> {
                    leaveCalled = true
                    HttpResult(204, "")
                }
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        holder.onCreateExcursion()
        runCurrent()
        assertNotNull(holder.uiState.value.activeExcursion)

        holder.onLeaveExcursion()
        runCurrent()
        assertTrue(leaveCalled)
        assertNull(holder.uiState.value.activeExcursion)
        assertEquals("Alex", holder.uiState.value.displayName)
        holder.dispose()
    }

    @Test
    fun notFound404StopsPollingAndSurfacesExcursionEndedNotice() = runTest {
        val store = InMemoryDisplayNameStore("Alex")
        val transport = ScriptedTransport()
        val holder = newHolder(store, transport)
        var syncCalls = 0

        transport.enqueue { req ->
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

        holder.onCreateExcursion()
        runCurrent()
        assertNull(holder.uiState.value.activeExcursion)
        assertEquals(WearExcursionStateHolder.EXCURSION_ENDED_MESSAGE, holder.uiState.value.errorMessage)
        assertEquals(1, syncCalls)

        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(1, syncCalls)
        holder.dispose()
    }

    @Test
    fun ambientModeSuppressesCalibrationPromptAndPreservesActiveExcursion() = runTest {
        val store = InMemoryDisplayNameStore("Alex")
        val transport = ScriptedTransport()
        val holder = newHolder(store, transport)

        transport.enqueue { req ->
            when {
                req.path == "/v1/excursions" -> HttpResult(
                    201,
                    """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> HttpResult(
                    200,
                    """{"v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-24T12:00:00Z","excursion_id":"exc-1","self_participant_id":"p-self","host_participant_id":"p-self","join_code":"K7M9PX","participants":[],"positions":[]}""",
                )
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        holder.onCreateExcursion()
        runCurrent()
        holder.onSensorEvent(DeviceSensorEvent.MagnetometerAccuracyChanged(MagnetometerAccuracy.LOW))
        assertTrue(holder.uiState.value.showCalibrationPrompt)

        holder.onAmbientModeChanged(true)
        assertTrue(holder.uiState.value.isAmbient)
        assertFalse(holder.uiState.value.showCalibrationPrompt)
        assertNotNull(holder.uiState.value.activeExcursion)

        holder.onAmbientModeChanged(false)
        assertFalse(holder.uiState.value.isAmbient)
        assertTrue(holder.uiState.value.showCalibrationPrompt)
        holder.dispose()
    }

    @Test
    fun ambientModeDownshiftsCadenceAndRestoresOnExit() = runTest {
        val store = InMemoryDisplayNameStore("Alex")
        val transport = ScriptedTransport()
        val holder = newHolder(store, transport)

        transport.enqueue { req ->
            when {
                req.path == "/v1/excursions" -> HttpResult(
                    201,
                    """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> HttpResult(
                    200,
                    """{"v":1,"revision":1,"unchanged":false,"expires_at":"2026-12-24T12:00:00Z","excursion_id":"exc-1","self_participant_id":"p-self","host_participant_id":"p-self","join_code":"K7M9PX","participants":[],"positions":[]}""",
                )
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        // Onboarding ignores ambient flag so login stays normal.
        holder.onAmbientModeChanged(true)
        assertFalse(holder.uiState.value.isAmbient)

        holder.onAmbientModeChanged(false)
        holder.onCreateExcursion()
        runCurrent()
        assertEquals(4_000L, holder.uiState.value.gpsRequestProfile.minIntervalMs)

        holder.onAmbientModeChanged(true)
        assertTrue(holder.uiState.value.isAmbient)
        assertEquals(20_000L, holder.uiState.value.gpsRequestProfile.minIntervalMs)

        holder.onAmbientModeChanged(false)
        assertFalse(holder.uiState.value.isAmbient)
        assertEquals(4_000L, holder.uiState.value.gpsRequestProfile.minIntervalMs)
        holder.dispose()
    }

    @Test
    fun explicitTargetLeavingResetsSelectionAndAutoFocusesNearestRemainingTarget() = runTest {
        var rev = 1
        var includeFar = true
        val store = InMemoryDisplayNameStore("Alex")
        val transport = ScriptedTransport()
        val holder = newHolder(store, transport)

        transport.enqueue { req ->
            when {
                req.path == "/v1/excursions" -> HttpResult(
                    201,
                    """{"excursion_id":"exc-1","join_code":"K7M9PX","participant_id":"p-self","session_token":"tok-1","expires_at":"2026-12-24T12:00:00Z"}""",
                )
                req.path == "/v1/excursions/exc-1/sync" -> {
                    val farParticipant = if (includeFar) {
                        """,{"participant_id":"p-far","display_name":"Far","is_host":false,"is_paused":false,"connected":true}"""
                    } else {
                        ""
                    }
                    val farPos = if (includeFar) {
                        """,{"target_id":"p-far","target_kind":"participant","lat":37.7849,"lng":-122.4194,"recorded_at":"2023-11-14T22:13:20Z","server_received_at":"2023-11-14T22:13:20Z"}"""
                    } else {
                        ""
                    }
                    HttpResult(
                        200,
                        """{
                            "v":1,"revision":$rev,"unchanged":false,"expires_at":"2026-12-24T12:00:00Z",
                            "excursion_id":"exc-1","self_participant_id":"p-self","host_participant_id":"p-self",
                            "join_code":"K7M9PX",
                            "participants":[
                                {"participant_id":"p-self","display_name":"Alex","is_host":true,"is_paused":false,"connected":true},
                                {"participant_id":"p-mid","display_name":"Mid","is_host":false,"is_paused":false,"connected":true},
                                {"participant_id":"p-near","display_name":"Near","is_host":false,"is_paused":false,"connected":true}$farParticipant
                            ],
                            "positions":[
                                {"target_id":"p-mid","target_kind":"participant","lat":37.7790,"lng":-122.4194,"recorded_at":"2023-11-14T22:13:20Z","server_received_at":"2023-11-14T22:13:20Z"},
                                {"target_id":"p-near","target_kind":"participant","lat":37.7758,"lng":-122.4194,"recorded_at":"2023-11-14T22:13:20Z","server_received_at":"2023-11-14T22:13:20Z"}$farPos
                            ]
                        }""",
                    )
                }
                else -> HttpResult(404, """{"error":"not_found"}""")
            }
        }

        holder.onCreateExcursion()
        runCurrent()
        holder.onSelectTarget("p-far")
        assertEquals("p-far", holder.uiState.value.focusedTargetId)

        // p-far leaves before self has a GPS Position; fallback should NOT permanently lock p-mid.
        includeFar = false
        rev = 2
        holder.onNetworkAvailable()
        runCurrent()
        assertEquals("p-mid", holder.uiState.value.focusedTargetId)

        // Once self GPS Position arrives, auto-focus selects p-near because explicit lock was cleared.
        holder.onSensorEvent(
            DeviceSensorEvent.PositionFix(
                position = GeoPoint(latDeg = 37.7749, lngDeg = -122.4194),
                recordedAtIso = "2023-11-14T22:13:20Z",
                elapsedRealtimeMs = 1_000L,
            ),
        )
        assertEquals("p-near", holder.uiState.value.focusedTargetId)
        holder.dispose()
    }

    private fun TestScope.newHolder(
        store: DisplayNameStore,
        transport: HttpTransport,
        nowEpochMs: () -> Long = { 1_700_000_000_000L },
    ): WearExcursionStateHolder = WearExcursionStateHolder(
        client = LodestarClient(transport),
        scope = backgroundScope,
        displayNameStore = store,
        nowEpochMsProvider = nowEpochMs,
    )

    private class InMemoryDisplayNameStore(initial: String = "") : DisplayNameStore {
        private var value: String = initial
        override fun load(): String = value
        override fun save(displayName: String) {
            value = displayName
        }
    }

    private class ScriptedTransport : HttpTransport {
        private var handler: ((HttpRequest) -> HttpResult)? = null
        val requests = mutableListOf<HttpRequest>()

        fun enqueue(block: (HttpRequest) -> HttpResult) {
            handler = block
        }

        override suspend fun execute(request: HttpRequest): HttpResult {
            requests.add(request)
            return handler?.invoke(request) ?: HttpResult(500, """{"error":"unscripted"}""")
        }
    }
}
