package dev.lodestar.shared

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ReconnectingExcursionSocketTest {
    private class FakeSocketFactory : ExcursionSocketFactory {
        val connectTokens = mutableListOf<String>()
        val listeners = mutableListOf<ExcursionSocketListener>()
        var closedCount = 0

        override fun connect(
            excursionId: String,
            sessionToken: String,
            listener: ExcursionSocketListener,
        ): ExcursionConnection {
            connectTokens += sessionToken
            listeners += listener
            return object : ExcursionConnection {
                override fun send(event: ClientEvent): Boolean = true
                override fun close() {
                    closedCount += 1
                }
            }
        }
    }

    @Test
    fun defaultOkHttpClientConfigures25SecondPingKeepalive() {
        val client = LodestarNetwork.defaultOkHttpClient()
        assertEquals(25_000, client.pingIntervalMillis)
    }

    @Test
    fun transientFailuresBackoffExponentiallyWithJitterCappedAt30sAndReuseSessionToken() = runTest {
        val factory = FakeSocketFactory()
        val phases = mutableListOf<ConnectionPhase>()
        val terminalErrors = mutableListOf<LodestarError>()

        val socket = ReconnectingExcursionSocket(
            excursionId = "exc-1",
            sessionToken = "tok-secret-123",
            socketFactory = factory,
            listener = object : ReconnectingSocketListener {
                override fun onEvent(event: ServerEvent) {}
                override fun onPhaseChanged(phase: ConnectionPhase) {
                    phases += phase
                }
                override fun onTerminalError(error: LodestarError) {
                    terminalErrors += error
                }
            },
            scope = backgroundScope,
            jitterProvider = { 1.0 },
        )

        socket.start()
        assertEquals(1, factory.connectTokens.size)
        assertEquals("tok-secret-123", factory.connectTokens.last())

        // 1st failure -> 1s backoff
        factory.listeners.last().onFailure(LodestarError.NetworkError("offline"))
        runCurrent()
        assertEquals(ConnectionPhase.RECONNECTING, phases.last())
        advanceTimeBy(999L)
        runCurrent()
        assertEquals(1, factory.connectTokens.size)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, factory.connectTokens.size)
        assertEquals("tok-secret-123", factory.connectTokens.last())

        // 2nd failure -> 2s backoff
        factory.listeners.last().onFailure(LodestarError.NetworkError("still offline"))
        runCurrent()
        advanceTimeBy(1_999L)
        runCurrent()
        assertEquals(2, factory.connectTokens.size)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(3, factory.connectTokens.size)

        // Drive attempts up to verify 30s cap (4s, 8s, 16s, 30s, 30s)
        val expectedDelays = listOf(4_000L, 8_000L, 16_000L, 30_000L, 30_000L)
        var expectedCount = 3
        for (delayMs in expectedDelays) {
            factory.listeners.last().onFailure(LodestarError.NetworkError("dead zone"))
            runCurrent()
            advanceTimeBy(delayMs - 1L)
            runCurrent()
            assertEquals(expectedCount, factory.connectTokens.size)
            advanceTimeBy(1L)
            runCurrent()
            expectedCount += 1
            assertEquals(expectedCount, factory.connectTokens.size)
        }

        // Receiving a Snapshot resets backoff back to 1s
        factory.listeners.last().onEvent(
            ServerEvent.Snapshot(
                excursionId = "exc-1",
                selfParticipantId = "p-1",
                participants = emptyList(),
            ),
        )
        assertEquals(ConnectionPhase.CONNECTED, phases.last())
        factory.listeners.last().onFailure(LodestarError.NetworkError("brief drop"))
        runCurrent()
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(expectedCount + 1, factory.connectTokens.size)
        assertTrue(terminalErrors.isEmpty())

        socket.close()
    }

    @Test
    fun networkAvailableTriggersImmediateReconnectWhileWaitingOnBackoff() = runTest {
        val factory = FakeSocketFactory()
        val socket = ReconnectingExcursionSocket(
            excursionId = "exc-1",
            sessionToken = "tok-1",
            socketFactory = factory,
            listener = object : ReconnectingSocketListener {
                override fun onEvent(event: ServerEvent) {}
                override fun onPhaseChanged(phase: ConnectionPhase) {}
                override fun onTerminalError(error: LodestarError) {}
            },
            scope = backgroundScope,
            jitterProvider = { 1.0 },
        )

        socket.start()
        // Fail twice so next backoff would be 2s
        factory.listeners.last().onFailure(LodestarError.NetworkError("drop 1"))
        advanceTimeBy(1_000L)
        runCurrent()
        factory.listeners.last().onFailure(LodestarError.NetworkError("drop 2"))
        runCurrent()
        assertEquals(2, factory.connectTokens.size)

        // NetworkCallback fires immediately -> reconnects right away without waiting 2s
        socket.onNetworkAvailable()
        runCurrent()
        assertEquals(3, factory.connectTokens.size)

        socket.close()
    }

    @Test
    fun notFound404StopsRetryingPermanentlyAndNotifiesTerminalError() = runTest {
        val factory = FakeSocketFactory()
        val terminalErrors = mutableListOf<LodestarError>()
        val phases = mutableListOf<ConnectionPhase>()

        val socket = ReconnectingExcursionSocket(
            excursionId = "exc-1",
            sessionToken = "tok-1",
            socketFactory = factory,
            listener = object : ReconnectingSocketListener {
                override fun onEvent(event: ServerEvent) {}
                override fun onPhaseChanged(phase: ConnectionPhase) {
                    phases += phase
                }
                override fun onTerminalError(error: LodestarError) {
                    terminalErrors += error
                }
            },
            scope = backgroundScope,
            jitterProvider = { 1.0 },
        )

        socket.start()
        factory.listeners.last().onFailure(LodestarError.NotFound("Excursion ended"))
        runCurrent()

        assertEquals(1, terminalErrors.size)
        assertTrue(terminalErrors.first() is LodestarError.NotFound)
        assertEquals(ConnectionPhase.TERMINATED, phases.last())

        // Advancing time or firing network available must NOT retry
        advanceTimeBy(120_000L)
        socket.onNetworkAvailable()
        runCurrent()
        assertEquals(1, factory.connectTokens.size)
    }

    @Test
    fun unauthorized401StopsRetryingAndUnexpectedCloseTriggersJitteredReconnect() = runTest {
        val factory = FakeSocketFactory()
        val phases = mutableListOf<ConnectionPhase>()
        val terminalErrors = mutableListOf<LodestarError>()

        val socket = ReconnectingExcursionSocket(
            excursionId = "exc-1",
            sessionToken = "tok-1",
            socketFactory = factory,
            listener = object : ReconnectingSocketListener {
                override fun onEvent(event: ServerEvent) {}
                override fun onPhaseChanged(phase: ConnectionPhase) {
                    phases += phase
                }
                override fun onTerminalError(error: LodestarError) {
                    terminalErrors += error
                }
            },
            scope = backgroundScope,
            jitterProvider = { 1.2 },
        )

        socket.start()
        // Unexpected server close triggers reconnect with 1.2x jitter (1200ms)
        factory.listeners.last().onClosed("server restart")
        runCurrent()
        advanceTimeBy(1_199L)
        runCurrent()
        assertEquals(1, factory.connectTokens.size)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, factory.connectTokens.size)

        // Stale callback from superseded generation 1 is ignored
        factory.listeners.first().onFailure(LodestarError.NotFound("stale"))
        runCurrent()
        assertTrue(terminalErrors.isEmpty())

        // Multiple events while connected only emit CONNECTED once
        val connectedBefore = phases.count { it == ConnectionPhase.CONNECTED }
        val snap = ServerEvent.Snapshot(
            excursionId = "exc-1",
            selfParticipantId = "p-1",
            participants = emptyList(),
        )
        factory.listeners.last().onEvent(snap)
        factory.listeners.last().onEvent(snap)
        assertEquals(connectedBefore + 1, phases.count { it == ConnectionPhase.CONNECTED })

        // 401 Unauthorized terminates permanently
        factory.listeners.last().onFailure(LodestarError.Unauthorized("expired"))
        runCurrent()
        assertEquals(1, terminalErrors.size)
        assertTrue(terminalErrors.single() is LodestarError.Unauthorized)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(2, factory.connectTokens.size)
    }

    @Test
    fun excursionEndedTerminatesImmediatelyAndDoesNotReconnectOnImmediateClose() = runTest {
        val factory = FakeSocketFactory()
        val phases = mutableListOf<ConnectionPhase>()
        val events = mutableListOf<ServerEvent>()

        val socket = ReconnectingExcursionSocket(
            excursionId = "exc-1",
            sessionToken = "tok-1",
            socketFactory = factory,
            listener = object : ReconnectingSocketListener {
                override fun onEvent(event: ServerEvent) {
                    events += event
                }
                override fun onPhaseChanged(phase: ConnectionPhase) {
                    phases += phase
                }
                override fun onTerminalError(error: LodestarError) {}
            },
            scope = backgroundScope,
            jitterProvider = { 1.0 },
        )

        socket.start()
        factory.listeners.last().onEvent(ServerEvent.ExcursionEnded(excursionId = "exc-1"))
        // Server immediately closes TCP socket right after ExcursionEnded
        factory.listeners.last().onClosed("excursion ended")
        advanceTimeBy(60_000L)
        runCurrent()

        assertEquals(1, events.size)
        assertEquals(ConnectionPhase.TERMINATED, phases.last())
        assertTrue(ConnectionPhase.RECONNECTING !in phases)
        assertEquals(1, factory.connectTokens.size)
    }
}
