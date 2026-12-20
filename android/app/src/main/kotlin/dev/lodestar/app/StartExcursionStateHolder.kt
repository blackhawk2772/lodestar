package dev.lodestar.app

import dev.lodestar.shared.ActiveExcursion
import dev.lodestar.shared.AdaptiveGpsCadence
import dev.lodestar.shared.CadenceDeviceState
import dev.lodestar.shared.ClientEvent
import dev.lodestar.shared.ConnectionPhase
import dev.lodestar.shared.DeviceSensorEvent
import dev.lodestar.shared.DisplayNameValidator
import dev.lodestar.shared.ExcursionSocketFactory
import dev.lodestar.shared.GeoPoint
import dev.lodestar.shared.Geospatial
import dev.lodestar.shared.GpsRequestProfile
import dev.lodestar.shared.HeadingSource
import dev.lodestar.shared.HybridHeadingController
import dev.lodestar.shared.JoinCodeFormatter
import dev.lodestar.shared.LodestarClient
import dev.lodestar.shared.LodestarError
import dev.lodestar.shared.LodestarOutcome
import dev.lodestar.shared.ParticipantView
import dev.lodestar.shared.PositionStaleness
import dev.lodestar.shared.PositionView
import dev.lodestar.shared.ReconnectingExcursionSocket
import dev.lodestar.shared.ReconnectingSocketListener
import dev.lodestar.shared.ServerEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

enum class EntryMode {
    START,
    JOIN,
}

data class CompassTarget(
    val targetId: String,
    val displayName: String,
    val isHost: Boolean,
    val relativeBearingDeg: Double?,
    val distanceMeters: Double?,
    val elevationDeltaMeters: Double?,
    val isFocused: Boolean,
    val isStale: Boolean = false,
    val stalenessLabel: String? = null,
) {
    fun formattedSummary(waitingLabel: String): String {
        val dist = distanceMeters?.let(Geospatial::formatDistance) ?: return waitingLabel
        val elev = elevationDeltaMeters?.let { " · ${Geospatial.formatElevationDelta(it)}" }.orEmpty()
        val stale = stalenessLabel?.let { " · $it" }.orEmpty()
        return "$dist$elev$stale"
    }
}

data class StartExcursionUiState(
    val mode: EntryMode = EntryMode.START,
    val displayName: String = "",
    val joinCodeInput: String = "",
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val activeExcursion: ActiveExcursion? = null,
    val connectionPhase: ConnectionPhase = ConnectionPhase.CONNECTING,
    val isPaused: Boolean = false,
    val participants: List<ParticipantView> = emptyList(),
    val selfPosition: GeoPoint? = null,
    val deviceHeadingDeg: Double = 0.0,
    val headingSource: HeadingSource = HeadingSource.MAGNETOMETER,
    val needsCalibration: Boolean = false,
    val positions: Map<String, PositionView> = emptyMap(),
    val focusedTargetId: String? = null,
    val nowEpochMs: Long = System.currentTimeMillis(),
    val gpsRequestProfile: GpsRequestProfile = AdaptiveGpsCadence.DEFAULT_PROFILE,
) {
    val canSubmit: Boolean
        get() {
            if (isLoading) return false
            if (DisplayNameValidator.normalizeOrNull(displayName) == null) return false
            return when (mode) {
                EntryMode.START -> true
                EntryMode.JOIN -> JoinCodeFormatter.normalizeOrNull(joinCodeInput) != null
            }
        }

    val targets: List<CompassTarget>
        get() {
            if (isPaused) return emptyList()
            val selfId = activeExcursion?.participantId
            return participants
                .filter { it.participantId != selfId }
                .map { participant ->
                    val pos = positions[participant.participantId]
                    val vector = if (selfPosition != null && pos != null) {
                        Geospatial.vectorTo(selfPosition, pos.toGeoPoint())
                    } else {
                        null
                    }
                    val staleness = pos?.let {
                        PositionStaleness.evaluate(it.serverReceivedAt, nowEpochMs)
                    }
                    CompassTarget(
                        targetId = participant.participantId,
                        displayName = participant.displayName,
                        isHost = participant.isHost,
                        relativeBearingDeg = vector?.let {
                            Geospatial.relativeBearingDegrees(it.bearingDeg, deviceHeadingDeg)
                        },
                        distanceMeters = vector?.distanceMeters,
                        elevationDeltaMeters = vector?.elevationDeltaMeters,
                        isFocused = participant.participantId == focusedTargetId,
                        isStale = staleness?.isStale ?: false,
                        stalenessLabel = staleness?.label,
                    )
                }
        }

    val focusedTarget: CompassTarget?
        get() = targets.firstOrNull { it.isFocused }

    val showCalibrationPrompt: Boolean
        get() = needsCalibration && headingSource != HeadingSource.GPS_COURSE

    val isSelfHost: Boolean
        get() {
            val selfId = activeExcursion?.participantId ?: return false
            return participants.any { it.participantId == selfId && it.isHost }
        }
}

class StartExcursionStateHolder(
    private val client: LodestarClient,
    private val socketFactory: ExcursionSocketFactory,
    private val scope: CoroutineScope,
    private val headingController: HybridHeadingController = HybridHeadingController(),
    private val cadence: AdaptiveGpsCadence = AdaptiveGpsCadence(),
    private val nowEpochMsProvider: () -> Long = System::currentTimeMillis,
) {
    private var cadenceState = CadenceDeviceState(
        isMoving = true,
        isBackgrounded = false,
        isLowBattery = false,
    )

    private val _uiState = MutableStateFlow(
        StartExcursionUiState(
            nowEpochMs = nowEpochMsProvider(),
            gpsRequestProfile = cadence.currentProfile(cadenceState),
        ),
    )
    val uiState: StateFlow<StartExcursionUiState> = _uiState.asStateFlow()

    @Volatile
    private var activeConnection: ReconnectingExcursionSocket? = null
    private var activeConnectionCancelled: AtomicBoolean? = null
    private val pauseSyncPending = AtomicBoolean(false)
    private var hostActionInFlight: Boolean = false

    fun onSelectMode(mode: EntryMode) {
        _uiState.update { it.copy(mode = mode, errorMessage = null) }
    }

    fun onDisplayNameChange(value: String) {
        _uiState.update { it.copy(displayName = value, errorMessage = null) }
    }

    fun onJoinCodeChange(value: String) {
        _uiState.update { it.copy(joinCodeInput = value, errorMessage = null) }
    }

    fun onSubmit() {
        when (_uiState.value.mode) {
            EntryMode.START -> onStartExcursion()
            EntryMode.JOIN -> onJoinExcursion()
        }
    }

    fun onStartExcursion() {
        val current = _uiState.value
        if (current.isLoading) return

        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        scope.launch {
            handleExcursionOutcome(client.createExcursion(current.displayName))
        }
    }

    fun onJoinExcursion() {
        val current = _uiState.value
        if (current.isLoading) return

        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        scope.launch {
            handleExcursionOutcome(
                client.joinExcursion(current.joinCodeInput, current.displayName),
            )
        }
    }

    fun onLeaveExcursion() {
        val leaving = _uiState.value.activeExcursion
        resetActiveExcursion(nextExcursion = null, errorMessage = null)
        if (leaving != null) {
            scope.launch {
                client.leaveExcursion(leaving.excursionId, leaving.sessionToken)
            }
        }
    }

    fun onRotateJoinCode() {
        val excursion = _uiState.value.activeExcursion ?: return
        if (hostActionInFlight) return
        hostActionInFlight = true
        scope.launch {
            try {
                when (val outcome = client.rotateJoinCode(excursion.excursionId, excursion.sessionToken)) {
                    is LodestarOutcome.Success -> {
                        val newCode = outcome.value
                        _uiState.update { state ->
                            val current = state.activeExcursion
                            if (current == null || current.excursionId != excursion.excursionId) {
                                return@update state
                            }
                            state.copy(
                                activeExcursion = current.copy(
                                    joinCode = newCode,
                                    formattedJoinCode = JoinCodeFormatter.formatForDisplay(newCode),
                                ),
                                errorMessage = null,
                            )
                        }
                    }
                    is LodestarOutcome.Failure -> _uiState.update { state ->
                        if (state.activeExcursion?.excursionId != excursion.excursionId) {
                            state
                        } else {
                            state.copy(errorMessage = outcome.error.message)
                        }
                    }
                }
            } finally {
                hostActionInFlight = false
            }
        }
    }

    fun onExtendExcursion() {
        val excursion = _uiState.value.activeExcursion ?: return
        if (hostActionInFlight) return
        hostActionInFlight = true
        scope.launch {
            try {
                when (val outcome = client.extendExcursion(excursion.excursionId, excursion.sessionToken)) {
                    is LodestarOutcome.Success -> {
                        val newExpiry = outcome.value
                        _uiState.update { state ->
                            val current = state.activeExcursion
                            if (current == null || current.excursionId != excursion.excursionId) {
                                return@update state
                            }
                            state.copy(
                                activeExcursion = current.copy(expiresAt = newExpiry),
                                errorMessage = null,
                            )
                        }
                    }
                    is LodestarOutcome.Failure -> _uiState.update { state ->
                        if (state.activeExcursion?.excursionId != excursion.excursionId) {
                            state
                        } else {
                            state.copy(errorMessage = outcome.error.message)
                        }
                    }
                }
            } finally {
                hostActionInFlight = false
            }
        }
    }

    fun onEndExcursion() {
        val excursion = _uiState.value.activeExcursion ?: return
        if (hostActionInFlight) return
        hostActionInFlight = true
        scope.launch {
            try {
                when (val outcome = client.endExcursion(excursion.excursionId, excursion.sessionToken)) {
                    is LodestarOutcome.Success -> {
                        if (_uiState.value.activeExcursion?.excursionId == excursion.excursionId) {
                            resetActiveExcursion(nextExcursion = null, errorMessage = null)
                        }
                    }
                    is LodestarOutcome.Failure -> _uiState.update { state ->
                        if (state.activeExcursion?.excursionId != excursion.excursionId) {
                            state
                        } else {
                            state.copy(errorMessage = outcome.error.message)
                        }
                    }
                }
            } finally {
                hostActionInFlight = false
            }
        }
    }

    fun onTogglePause() {
        val current = _uiState.value
        if (current.activeExcursion == null) return
        val nextPaused = !current.isPaused
        _uiState.update { state ->
            if (state.activeExcursion == null) {
                state
            } else if (nextPaused) {
                state.copy(
                    isPaused = true,
                    positions = emptyMap(),
                    focusedTargetId = null,
                )
            } else {
                state.copy(isPaused = false)
            }
        }
        val sent = activeConnection?.send(ClientEvent.SetPaused(paused = nextPaused)) == true
        pauseSyncPending.set(!sent)
    }

    fun onNetworkAvailable() {
        activeConnection?.onNetworkAvailable()
    }

    fun onClockTick() {
        _uiState.update { it.copy(nowEpochMs = nowEpochMsProvider()) }
    }

    fun onDevicePowerOrAppState(
        isBackgrounded: Boolean? = null,
        isLowBattery: Boolean? = null,
    ) {
        cadenceState = cadenceState.copy(
            isBackgrounded = isBackgrounded ?: cadenceState.isBackgrounded,
            isLowBattery = isLowBattery ?: cadenceState.isLowBattery,
        )
        _uiState.update {
            it.copy(gpsRequestProfile = cadence.currentProfile(cadenceState))
        }
    }

    fun onSensorEvent(event: DeviceSensorEvent) {
        val fused = headingController.onSensorEvent(event)
        when (event) {
            is DeviceSensorEvent.MagneticHeading -> _uiState.update {
                it.copy(
                    deviceHeadingDeg = fused.headingDeg,
                    headingSource = fused.source,
                    needsCalibration = fused.needsCalibration,
                )
            }
            is DeviceSensorEvent.MagnetometerAccuracyChanged -> _uiState.update {
                it.copy(needsCalibration = fused.needsCalibration)
            }
            is DeviceSensorEvent.PositionFix -> {
                if (event.speedMps != null) {
                    cadenceState = cadenceState.copy(
                        isMoving = AdaptiveGpsCadence.isMovingSpeed(event.speedMps),
                    )
                }
                val profile = cadence.currentProfile(cadenceState)
                _uiState.update {
                    it.copy(
                        selfPosition = event.position,
                        deviceHeadingDeg = fused.headingDeg,
                        headingSource = fused.source,
                        needsCalibration = fused.needsCalibration,
                        gpsRequestProfile = profile,
                        nowEpochMs = nowEpochMsProvider(),
                        errorMessage = null,
                    )
                }
                if (!_uiState.value.isPaused &&
                    cadence.shouldPublish(event.position, event.elapsedRealtimeMs, cadenceState)
                ) {
                    activeConnection?.send(
                        ClientEvent.PositionUpdate(
                            lat = event.position.latDeg,
                            lng = event.position.lngDeg,
                            altMeters = event.position.altMeters,
                            headingDeg = event.courseDeg,
                            accuracyMeters = event.accuracyMeters,
                            recordedAt = event.recordedAtIso,
                        ),
                    )
                }
            }
        }
    }

    fun onSelectTarget(targetId: String?) {
        _uiState.update { state ->
            val next = if (state.focusedTargetId == targetId) null else targetId
            state.copy(focusedTargetId = next)
        }
    }

    fun dispose() {
        closeActiveConnection()
    }

    private fun resetActiveExcursion(
        nextExcursion: ActiveExcursion?,
        errorMessage: String?,
    ) {
        closeActiveConnection()
        pauseSyncPending.set(false)
        hostActionInFlight = false
        headingController.reset()
        cadence.reset()
        _uiState.update {
            it.copy(
                isLoading = false,
                activeExcursion = nextExcursion,
                connectionPhase = ConnectionPhase.CONNECTING,
                isPaused = false,
                participants = emptyList(),
                selfPosition = null,
                deviceHeadingDeg = 0.0,
                headingSource = HeadingSource.MAGNETOMETER,
                needsCalibration = false,
                positions = emptyMap(),
                focusedTargetId = null,
                nowEpochMs = nowEpochMsProvider(),
                errorMessage = errorMessage,
            )
        }
    }

    private fun handleExcursionOutcome(outcome: LodestarOutcome<ActiveExcursion>) {
        when (outcome) {
            is LodestarOutcome.Success -> {
                val excursion = outcome.value
                resetActiveExcursion(nextExcursion = excursion, errorMessage = null)
                connectWebSocket(excursion)
            }
            is LodestarOutcome.Failure -> _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = outcome.error.message,
                )
            }
        }
    }

    private fun connectWebSocket(excursion: ActiveExcursion) {
        val cancelled = AtomicBoolean(false)
        activeConnectionCancelled = cancelled
        val reconnecting = ReconnectingExcursionSocket(
            excursionId = excursion.excursionId,
            sessionToken = excursion.sessionToken,
            socketFactory = socketFactory,
            scope = scope,
            listener = object : ReconnectingSocketListener {
                private fun isCurrent(state: StartExcursionUiState): Boolean =
                    !cancelled.get() &&
                        state.activeExcursion?.excursionId == excursion.excursionId &&
                        state.activeExcursion.participantId == excursion.participantId

                override fun onEvent(event: ServerEvent) {
                    if (cancelled.get()) return
                    val nowMs = nowEpochMsProvider()
                    when (event) {
                        is ServerEvent.Snapshot -> {
                            var desiredPausedForResync: Boolean? = null
                            _uiState.update { state ->
                                if (!isCurrent(state)) {
                                    desiredPausedForResync = null
                                    return@update state
                                }
                                desiredPausedForResync = if (pauseSyncPending.get() || state.isPaused) {
                                    state.isPaused
                                } else {
                                    null
                                }
                                state.copy(
                                    participants = event.participants,
                                    positions = if (state.isPaused) {
                                        emptyMap()
                                    } else {
                                        event.positions.associateBy { it.targetId }
                                    },
                                    nowEpochMs = nowMs,
                                    errorMessage = null,
                                )
                            }
                            desiredPausedForResync?.let { paused ->
                                val sent = activeConnection?.send(ClientEvent.SetPaused(paused = paused)) == true
                                if (sent) {
                                    pauseSyncPending.set(false)
                                }
                            }
                        }
                        is ServerEvent.ParticipantJoined -> _uiState.update { state ->
                            if (!isCurrent(state)) return@update state
                            if (state.participants.any { it.participantId == event.participant.participantId }) {
                                state
                            } else {
                                state.copy(participants = state.participants + event.participant)
                            }
                        }
                        is ServerEvent.ParticipantLeft -> _uiState.update { state ->
                            if (!isCurrent(state)) return@update state
                            state.copy(
                                participants = state.participants.filterNot {
                                    it.participantId == event.participantId
                                },
                                positions = state.positions - event.participantId,
                                focusedTargetId = if (state.focusedTargetId == event.participantId) {
                                    null
                                } else {
                                    state.focusedTargetId
                                },
                            )
                        }
                        is ServerEvent.HostChanged -> _uiState.update { state ->
                            if (!isCurrent(state)) return@update state
                            state.copy(
                                participants = state.participants.map { p ->
                                    p.copy(isHost = p.participantId == event.hostParticipantId)
                                },
                            )
                        }
                        is ServerEvent.ExcursionEnded -> {
                            scope.launch {
                                if (!cancelled.get()) {
                                    resetActiveExcursion(
                                        nextExcursion = null,
                                        errorMessage = EXCURSION_ENDED_MESSAGE,
                                    )
                                }
                            }
                        }
                        is ServerEvent.PositionBroadcast -> _uiState.update { state ->
                            if (!isCurrent(state) || state.isPaused) return@update state
                            state.copy(
                                positions = state.positions + (event.position.targetId to event.position),
                                nowEpochMs = nowMs,
                                errorMessage = null,
                            )
                        }
                        is ServerEvent.Error -> _uiState.update { state ->
                            if (!isCurrent(state)) return@update state
                            state.copy(errorMessage = event.message)
                        }
                    }
                }

                override fun onPhaseChanged(phase: ConnectionPhase) {
                    if (cancelled.get()) return
                    _uiState.update { state ->
                        if (!isCurrent(state)) return@update state
                        state.copy(connectionPhase = phase)
                    }
                }

                override fun onTerminalError(error: LodestarError) {
                    if (cancelled.get()) return
                    val message = when (error) {
                        is LodestarError.NotFound -> EXCURSION_ENDED_MESSAGE
                        else -> error.message
                    }
                    scope.launch {
                        if (!cancelled.get()) {
                            resetActiveExcursion(nextExcursion = null, errorMessage = message)
                        }
                    }
                }
            },
        )
        activeConnection = reconnecting
        reconnecting.start()
    }

    private fun closeActiveConnection() {
        activeConnectionCancelled?.set(true)
        activeConnectionCancelled = null
        activeConnection?.close()
        activeConnection = null
    }

    companion object {
        const val EXCURSION_ENDED_MESSAGE: String = "Excursion ended — start or rejoin"
    }
}
