package dev.lodestar.shared

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.random.Random

enum class ConnectionPhase {
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    TERMINATED,
}

data class ExcursionSyncState(
    val phase: ConnectionPhase = ConnectionPhase.CONNECTING,
    val isPaused: Boolean = false,
    val participants: List<ParticipantView> = emptyList(),
    val positions: Map<String, PositionView> = emptyMap(),
    val joinCode: String? = null,
    val expiresAt: String? = null,
    val terminalError: LodestarError? = null,
)

/**
 * Deep stateless HTTPS sync module that owns the polling loop AND authoritative snapshot
 * reduction behind a single [StateFlow]:
 * - Adaptive polling cadence (e.g. 4s moving, 20s stationary/backgrounded, 60s low-battery).
 * - Monotonic `since_revision` short-circuiting so unchanged polls preserve existing targets.
 * - Pause-generation guarding so in-flight responses never clobber a newer pause/resume toggle.
 * - Backoff isolation so incoming GPS Positions never bypass 1s -> 30s failure backoff.
 * - Immediate wake on [triggerImmediateSync] (network recovery), [setPaused], or shortened cadence.
 * - Clean permanent stop on terminal errors (404 ExcursionNotFound / 401 Unauthorized).
 */
class ExcursionSyncLoop(
    private val excursionId: String,
    private val sessionToken: String,
    private val client: LodestarClient,
    private val scope: CoroutineScope,
    initialIntervalMs: Long = AdaptiveGpsCadence.DEFAULT_PROFILE.minIntervalMs,
    private val initialBackoffMs: Long = 1_000L,
    private val maxBackoffMs: Long = 30_000L,
    private val jitterProvider: () -> Double = { Random.nextDouble(0.8, 1.2) },
) : AutoCloseable {
    private val lock = Any()
    private val urgentWakeChannel = Channel<Unit>(Channel.CONFLATED)
    private val normalWakeChannel = Channel<Unit>(Channel.CONFLATED)

    private val _state = MutableStateFlow(ExcursionSyncState())
    val state: StateFlow<ExcursionSyncState> = _state.asStateFlow()

    private var loopJob: Job? = null
    private var closed: Boolean = false
    private var inBackoff: Boolean = false
    private var intervalMs: Long = initialIntervalMs.coerceAtLeast(MIN_INTERVAL_MS)
    private var pendingPosition: SyncPositionInput? = null
    private var desiredPaused: Boolean = false
    private var pauseGeneration: Long = 0L
    private var lastAppliedRevision: Long? = null
    private var retryAttempt: Int = 0

    fun start() {
        synchronized(lock) {
            if (closed || loopJob != null) {
                return
            }
            _state.update { it.copy(phase = ConnectionPhase.CONNECTING) }
            loopJob = scope.launch { runLoop() }
        }
    }

    fun updatePosition(position: SyncPositionInput) {
        val shouldWakeNormal = synchronized(lock) {
            if (closed || desiredPaused) return
            pendingPosition = position
            !inBackoff
        }
        if (shouldWakeNormal) {
            normalWakeChannel.trySend(Unit)
        }
    }

    fun setPaused(paused: Boolean) {
        synchronized(lock) {
            if (closed) return
            desiredPaused = paused
            pauseGeneration += 1
            if (paused) {
                pendingPosition = null
            }
            // Force a full authoritative response across pause/resume transitions.
            lastAppliedRevision = null
            _state.update { current ->
                if (paused) {
                    current.copy(isPaused = true, positions = emptyMap())
                } else {
                    current.copy(isPaused = false)
                }
            }
        }
        urgentWakeChannel.trySend(Unit)
    }

    fun onCadenceChanged(newIntervalMs: Long) {
        val clamped = newIntervalMs.coerceAtLeast(MIN_INTERVAL_MS)
        val shouldWake = synchronized(lock) {
            val shortened = clamped < intervalMs
            intervalMs = clamped
            !closed && !inBackoff && shortened
        }
        if (shouldWake) {
            normalWakeChannel.trySend(Unit)
        }
    }

    fun triggerImmediateSync() {
        synchronized(lock) {
            if (closed) return
        }
        urgentWakeChannel.trySend(Unit)
    }

    override fun close() {
        val jobToCancel = synchronized(lock) {
            if (closed) return
            closed = true
            pendingPosition = null
            val job = loopJob
            loopJob = null
            job
        }
        urgentWakeChannel.close()
        normalWakeChannel.close()
        jobToCancel?.cancel()
    }

    private suspend fun runLoop() {
        while (scope.isActive && !isClosed()) {
            // Drain any stale wake buffered before this tick executes so we never double-sync at 0ms.
            urgentWakeChannel.tryReceive()
            normalWakeChannel.tryReceive()

            val (request, requestPauseGen) = synchronized(lock) {
                if (closed) return
                val pos = pendingPosition
                pendingPosition = null
                SyncRequest(
                    v = 1,
                    position = pos,
                    isPaused = desiredPaused,
                    sinceRevision = lastAppliedRevision,
                ) to pauseGeneration
            }

            when (val outcome = client.syncExcursion(excursionId, sessionToken, request)) {
                is LodestarOutcome.Success -> {
                    val response = outcome.value
                    val stalePause = synchronized(lock) {
                        if (closed) return
                        inBackoff = false
                        if (pauseGeneration != requestPauseGen) {
                            true
                        } else {
                            retryAttempt = 0
                            lastAppliedRevision = response.revision
                            false
                        }
                    }
                    if (stalePause) {
                        // A pause/resume toggle happened while this request was in flight; sync again immediately.
                        continue
                    }

                    _state.update { current ->
                        val nextJoinCode = response.joinCode ?: current.joinCode
                        if (response.unchanged) {
                            current.copy(
                                phase = ConnectionPhase.CONNECTED,
                                joinCode = nextJoinCode,
                                expiresAt = response.expiresAt,
                            )
                        } else {
                            val nextParticipants = response.participants ?: current.participants
                            val nextPositions = if (current.isPaused) {
                                emptyMap()
                            } else {
                                response.positions?.associateBy { it.targetId } ?: emptyMap()
                            }
                            current.copy(
                                phase = ConnectionPhase.CONNECTED,
                                participants = nextParticipants,
                                positions = nextPositions,
                                joinCode = nextJoinCode,
                                expiresAt = response.expiresAt,
                            )
                        }
                    }

                    val waitMs = synchronized(lock) { intervalMs }
                    awaitWakeOrTimeout(waitMs, allowNormalWake = true)
                }

                is LodestarOutcome.Failure -> {
                    val error = outcome.error
                    if (error is LodestarError.NotFound || error is LodestarError.Unauthorized) {
                        synchronized(lock) {
                            if (closed) return
                            closed = true
                            inBackoff = false
                            loopJob = null
                        }
                        _state.update {
                            it.copy(
                                phase = ConnectionPhase.TERMINATED,
                                terminalError = error,
                            )
                        }
                        return
                    }

                    val backoffMs = synchronized(lock) {
                        if (closed) return
                        inBackoff = true
                        // Keep unsent Position for retry unless a newer Position already arrived.
                        if (pendingPosition == null && request.position != null && !desiredPaused) {
                            pendingPosition = request.position
                        }
                        val expShift = retryAttempt.coerceAtMost(10)
                        val baseDelay = min(initialBackoffMs shl expShift, maxBackoffMs)
                        retryAttempt += 1
                        val jitter = jitterProvider().coerceIn(0.5, 1.5)
                        (baseDelay * jitter).roundToLong()
                            .coerceIn(initialBackoffMs / 2, maxBackoffMs)
                    }
                    _state.update { it.copy(phase = ConnectionPhase.RECONNECTING) }
                    awaitWakeOrTimeout(backoffMs, allowNormalWake = false)
                }
            }
        }
    }

    private suspend fun awaitWakeOrTimeout(delayMs: Long, allowNormalWake: Boolean) {
        withTimeoutOrNull(delayMs) {
            if (allowNormalWake) {
                kotlinx.coroutines.selects.select<Unit> {
                    urgentWakeChannel.onReceiveCatching { }
                    normalWakeChannel.onReceiveCatching { }
                }
            } else {
                urgentWakeChannel.receiveCatching()
            }
        }
    }

    private fun isClosed(): Boolean = synchronized(lock) { closed }

    companion object {
        private const val MIN_INTERVAL_MS: Long = 250L
    }
}
