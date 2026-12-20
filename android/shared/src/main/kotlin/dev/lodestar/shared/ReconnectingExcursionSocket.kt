package dev.lodestar.shared

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.random.Random

enum class ConnectionPhase {
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    TERMINATED,
}

interface ReconnectingSocketListener {
    fun onEvent(event: ServerEvent)
    fun onPhaseChanged(phase: ConnectionPhase)
    fun onTerminalError(error: LodestarError)
}

/**
 * Deep WebSocket resilience module that wraps [ExcursionSocketFactory] with:
 * - Jittered exponential backoff (1s -> 30s cap) on transient failures or unexpected closes.
 * - Immediate reconnect trigger via [onNetworkAvailable] (for Android ConnectivityManager.NetworkCallback).
 * - Session token reuse across reconnects and backoff reset once a frame arrives.
 * - Clean permanent stop on terminal errors (404 ExcursionNotFound / 401 Unauthorized).
 */
class ReconnectingExcursionSocket(
    private val excursionId: String,
    private val sessionToken: String,
    private val socketFactory: ExcursionSocketFactory,
    private val listener: ReconnectingSocketListener,
    private val scope: CoroutineScope,
    private val initialBackoffMs: Long = 1_000L,
    private val maxBackoffMs: Long = 30_000L,
    private val jitterProvider: () -> Double = { Random.nextDouble(0.8, 1.2) },
) : ExcursionConnection {
    private val lock = Any()
    private var currentConnection: ExcursionConnection? = null
    private var reconnectJob: Job? = null
    private var generation: Long = 0L
    private var retryAttempt: Int = 0
    private var closed: Boolean = false
    private var waitingForRetry: Boolean = false
    private var currentPhase: ConnectionPhase? = null

    fun start() {
        val phaseToEmit = synchronized(lock) {
            if (closed || currentConnection != null) {
                null
            } else {
                transitionPhaseLocked(ConnectionPhase.CONNECTING)
            }
        } ?: return
        listener.onPhaseChanged(phaseToEmit)
        openAttempt()
    }

    override fun send(event: ClientEvent): Boolean {
        val conn = synchronized(lock) {
            if (closed) null else currentConnection
        }
        return conn?.send(event) ?: false
    }

    fun onNetworkAvailable() {
        val phaseToEmit = synchronized(lock) {
            if (closed || !waitingForRetry) {
                return
            }
            reconnectJob?.cancel()
            reconnectJob = null
            waitingForRetry = false
            transitionPhaseLocked(ConnectionPhase.RECONNECTING)
        }
        if (phaseToEmit != null) {
            listener.onPhaseChanged(phaseToEmit)
        }
        openAttempt()
    }

    override fun close() {
        val connToClose = synchronized(lock) {
            if (closed) return
            closed = true
            waitingForRetry = false
            generation += 1
            reconnectJob?.cancel()
            reconnectJob = null
            val conn = currentConnection
            currentConnection = null
            conn
        }
        connToClose?.close()
    }

    private fun transitionPhaseLocked(next: ConnectionPhase): ConnectionPhase? {
        if (currentPhase == next) return null
        currentPhase = next
        return next
    }

    private fun openAttempt() {
        val attemptGen = synchronized(lock) {
            if (closed) return
            generation += 1
            generation
        }

        val conn = socketFactory.connect(
            excursionId = excursionId,
            sessionToken = sessionToken,
            listener = object : ExcursionSocketListener {
                override fun onEvent(event: ServerEvent) {
                    if (event is ServerEvent.ExcursionEnded) {
                        val (shouldDeliver, phaseToEmit, connToClose) = synchronized(lock) {
                            if (closed || generation != attemptGen) {
                                Triple(false, null, null)
                            } else {
                                closed = true
                                waitingForRetry = false
                                reconnectJob?.cancel()
                                reconnectJob = null
                                val c = currentConnection
                                currentConnection = null
                                Triple(true, transitionPhaseLocked(ConnectionPhase.TERMINATED), c)
                            }
                        }
                        if (shouldDeliver) {
                            if (phaseToEmit != null) {
                                listener.onPhaseChanged(phaseToEmit)
                            }
                            listener.onEvent(event)
                            connToClose?.close()
                        }
                        return
                    }
                    val (active, phaseToEmit) = synchronized(lock) {
                        if (closed || generation != attemptGen) {
                            false to null
                        } else {
                            retryAttempt = 0
                            true to transitionPhaseLocked(ConnectionPhase.CONNECTED)
                        }
                    }
                    if (!active) return
                    if (phaseToEmit != null) {
                        listener.onPhaseChanged(phaseToEmit)
                    }
                    listener.onEvent(event)
                }

                override fun onClosed(reason: String?) {
                    handleTransientDrop(attemptGen)
                }

                override fun onFailure(error: LodestarError) {
                    if (error is LodestarError.NotFound || error is LodestarError.Unauthorized) {
                        val (shouldNotify, phaseToEmit) = synchronized(lock) {
                            if (closed || generation != attemptGen) {
                                false to null
                            } else {
                                closed = true
                                waitingForRetry = false
                                reconnectJob?.cancel()
                                reconnectJob = null
                                currentConnection = null
                                true to transitionPhaseLocked(ConnectionPhase.TERMINATED)
                            }
                        }
                        if (shouldNotify) {
                            if (phaseToEmit != null) {
                                listener.onPhaseChanged(phaseToEmit)
                            }
                            listener.onTerminalError(error)
                        }
                        return
                    }
                    handleTransientDrop(attemptGen)
                }
            },
        )

        val closeImmediately = synchronized(lock) {
            if (closed || generation != attemptGen) {
                true
            } else {
                currentConnection = conn
                false
            }
        }
        if (closeImmediately) {
            conn.close()
        }
    }

    private fun handleTransientDrop(attemptGen: Long) {
        val phaseToEmit = synchronized(lock) {
            if (closed || generation != attemptGen) return
            currentConnection = null
            val expShift = retryAttempt.coerceAtMost(10)
            val baseDelay = min(initialBackoffMs shl expShift, maxBackoffMs)
            retryAttempt += 1
            val jitter = jitterProvider().coerceIn(0.5, 1.5)
            val computed = (baseDelay * jitter).roundToLong().coerceIn(initialBackoffMs / 2, maxBackoffMs)
            waitingForRetry = true
            reconnectJob?.cancel()
            reconnectJob = scope.launch {
                delay(computed)
                val proceed = synchronized(lock) {
                    if (closed || generation != attemptGen || !waitingForRetry) {
                        false
                    } else {
                        waitingForRetry = false
                        true
                    }
                }
                if (proceed) {
                    openAttempt()
                }
            }
            transitionPhaseLocked(ConnectionPhase.RECONNECTING)
        }
        if (phaseToEmit != null) {
            listener.onPhaseChanged(phaseToEmit)
        }
    }
}
