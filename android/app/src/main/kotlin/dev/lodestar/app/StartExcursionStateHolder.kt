package dev.lodestar.app

import dev.lodestar.shared.ActiveExcursion
import dev.lodestar.shared.AdaptiveGpsCadence
import dev.lodestar.shared.CadenceDeviceState
import dev.lodestar.shared.ConnectionPhase
import dev.lodestar.shared.DeviceSensorEvent
import dev.lodestar.shared.DisplayNameValidator
import dev.lodestar.shared.ExcursionSyncLoop
import dev.lodestar.shared.GeoPoint
import dev.lodestar.shared.Geospatial
import dev.lodestar.shared.GpsRequestProfile
import dev.lodestar.shared.HeadingSource
import dev.lodestar.shared.HybridHeadingController
import dev.lodestar.shared.JoinCodeFormatter
import dev.lodestar.shared.LodestarClient
import dev.lodestar.shared.LodestarOutcome
import dev.lodestar.shared.ParticipantView
import dev.lodestar.shared.PositionStaleness
import dev.lodestar.shared.PositionView
import dev.lodestar.shared.SyncPositionInput
import dev.lodestar.shared.LodestarError
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class EntryMode {
    START,
    JOIN,
}

enum class FeedbackKind {
    JOIN_CODE_COPIED,
    JOIN_CODE_ROTATED,
    EXCURSION_EXTENDED,
}

data class FeedbackEvent(
    val id: Long,
    val kind: FeedbackKind,
)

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
    val feedbackEvent: FeedbackEvent? = null,
    val isEndConfirmationVisible: Boolean = false,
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
    private var activeSyncLoop: ExcursionSyncLoop? = null
    private var syncCollectorJob: Job? = null
    private var hostActionJob: Job? = null
    private val nextFeedbackId = AtomicLong(1L)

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

    fun onJoinCodeCopied() {
        if (_uiState.value.activeExcursion == null) return
        emitFeedback(FeedbackKind.JOIN_CODE_COPIED)
    }

    fun onConsumeFeedback(id: Long) {
        _uiState.update { state ->
            if (state.feedbackEvent?.id == id) state.copy(feedbackEvent = null) else state
        }
    }

    private fun emitFeedback(kind: FeedbackKind) {
        val event = FeedbackEvent(id = nextFeedbackId.getAndIncrement(), kind = kind)
        _uiState.update { it.copy(feedbackEvent = event) }
    }

    private fun updateActiveExcursion(
        excursionId: String,
        feedbackKind: FeedbackKind,
        transform: (ActiveExcursion) -> ActiveExcursion,
    ) {
        _uiState.update { state ->
            val current = state.activeExcursion
            if (current == null || current.excursionId != excursionId) {
                return@update state
            }
            state.copy(
                activeExcursion = transform(current),
                errorMessage = null,
                feedbackEvent = FeedbackEvent(
                    id = nextFeedbackId.getAndIncrement(),
                    kind = feedbackKind,
                ),
            )
        }
    }

    fun onRotateJoinCode() = launchHostAction(
        request = { excursion -> client.rotateJoinCode(excursion.excursionId, excursion.sessionToken) },
        onSuccess = { excursion, newCode ->
            updateActiveExcursion(excursion.excursionId, FeedbackKind.JOIN_CODE_ROTATED) { current ->
                current.copy(
                    joinCode = newCode,
                    formattedJoinCode = JoinCodeFormatter.formatForDisplay(newCode),
                )
            }
        },
    )

    fun onExtendExcursion() = launchHostAction(
        request = { excursion -> client.extendExcursion(excursion.excursionId, excursion.sessionToken) },
        onSuccess = { excursion, newExpiry ->
            updateActiveExcursion(excursion.excursionId, FeedbackKind.EXCURSION_EXTENDED) { current ->
                current.copy(expiresAt = newExpiry)
            }
        },
    )

    fun onRequestEndExcursion() {
        val state = _uiState.value
        if (state.activeExcursion == null || !state.isSelfHost) return
        _uiState.update { it.copy(isEndConfirmationVisible = true) }
    }

    fun onDismissEndExcursionConfirmation() {
        _uiState.update { it.copy(isEndConfirmationVisible = false) }
    }

    fun onConfirmEndExcursion() {
        if (!_uiState.value.isEndConfirmationVisible) return
        _uiState.update { it.copy(isEndConfirmationVisible = false) }
        launchHostAction(
            cancelInFlight = true,
            request = { excursion -> client.endExcursion(excursion.excursionId, excursion.sessionToken) },
            onSuccess = { excursion, _ ->
                if (_uiState.value.activeExcursion?.excursionId == excursion.excursionId) {
                    resetActiveExcursion(nextExcursion = null, errorMessage = null)
                }
            },
        )
    }

    private fun <T> launchHostAction(
        cancelInFlight: Boolean = false,
        request: suspend (ActiveExcursion) -> LodestarOutcome<T>,
        onSuccess: (ActiveExcursion, T) -> Unit,
    ) {
        val state = _uiState.value
        val excursion = state.activeExcursion ?: return
        if (!state.isSelfHost) return
        if (cancelInFlight) {
            hostActionJob?.cancel()
        } else if (hostActionJob?.isActive == true) {
            return
        }
        hostActionJob = scope.launch {
            when (val outcome = request(excursion)) {
                is LodestarOutcome.Success -> onSuccess(excursion, outcome.value)
                is LodestarOutcome.Failure -> _uiState.update { state ->
                    if (state.activeExcursion?.excursionId != excursion.excursionId) {
                        state
                    } else {
                        state.copy(errorMessage = outcome.error.message)
                    }
                }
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
        activeSyncLoop?.setPaused(nextPaused)
    }

    fun onNetworkAvailable() {
        activeSyncLoop?.triggerImmediateSync()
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
        val profile = cadence.currentProfile(cadenceState)
        _uiState.update {
            it.copy(gpsRequestProfile = profile)
        }
        activeSyncLoop?.onCadenceChanged(profile.minIntervalMs)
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
                activeSyncLoop?.onCadenceChanged(profile.minIntervalMs)
                if (!_uiState.value.isPaused &&
                    cadence.shouldPublish(event.position, event.elapsedRealtimeMs, cadenceState)
                ) {
                    activeSyncLoop?.updatePosition(
                        SyncPositionInput(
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
        closeActiveSync()
    }

    private fun resetActiveExcursion(
        nextExcursion: ActiveExcursion?,
        errorMessage: String?,
    ) {
        closeActiveSync()
        hostActionJob?.cancel()
        hostActionJob = null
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
                feedbackEvent = null,
                isEndConfirmationVisible = false,
            )
        }
    }

    private fun handleExcursionOutcome(outcome: LodestarOutcome<ActiveExcursion>) {
        when (outcome) {
            is LodestarOutcome.Success -> {
                val excursion = outcome.value
                resetActiveExcursion(nextExcursion = excursion, errorMessage = null)
                startSyncLoop(excursion)
            }
            is LodestarOutcome.Failure -> _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = outcome.error.message,
                )
            }
        }
    }

    private fun startSyncLoop(excursion: ActiveExcursion) {
        val loop = ExcursionSyncLoop(
            excursionId = excursion.excursionId,
            sessionToken = excursion.sessionToken,
            client = client,
            scope = scope,
            initialIntervalMs = _uiState.value.gpsRequestProfile.minIntervalMs,
        )
        activeSyncLoop = loop
        syncCollectorJob = scope.launch {
            loop.state.collect { sync ->
                if (sync.terminalError != null) {
                    val message = when (sync.terminalError) {
                        is LodestarError.NotFound -> EXCURSION_ENDED_MESSAGE
                        else -> sync.terminalError!!.message
                    }
                    resetActiveExcursion(nextExcursion = null, errorMessage = message)
                    return@collect
                }
                val nowMs = nowEpochMsProvider()
                _uiState.update { state ->
                    val active = state.activeExcursion ?: return@update state
                    if (active.excursionId != excursion.excursionId ||
                        active.participantId != excursion.participantId
                    ) {
                        return@update state
                    }
                    val updatedCode = sync.joinCode ?: active.joinCode
                    val updatedActive = active.copy(
                        joinCode = updatedCode,
                        formattedJoinCode = JoinCodeFormatter.formatForDisplay(updatedCode),
                        expiresAt = sync.expiresAt ?: active.expiresAt,
                    )
                    val nextPositions = if (sync.isPaused) emptyMap() else sync.positions
                    val nextFocused = state.focusedTargetId?.takeIf { id ->
                        !sync.isPaused && sync.participants.any { it.participantId == id }
                    }
                    val stillHost = sync.participants.any {
                        it.participantId == active.participantId && it.isHost
                    }
                    state.copy(
                        activeExcursion = updatedActive,
                        connectionPhase = sync.phase,
                        isPaused = sync.isPaused,
                        participants = sync.participants,
                        positions = nextPositions,
                        focusedTargetId = nextFocused,
                        nowEpochMs = nowMs,
                        errorMessage = if (sync.phase == ConnectionPhase.CONNECTED) null else state.errorMessage,
                        isEndConfirmationVisible = state.isEndConfirmationVisible && stillHost,
                    )
                }
            }
        }
        loop.start()
    }

    private fun closeActiveSync() {
        syncCollectorJob?.cancel()
        syncCollectorJob = null
        activeSyncLoop?.close()
        activeSyncLoop = null
    }

    companion object {
        const val EXCURSION_ENDED_MESSAGE: String = "Excursion ended — start or rejoin"
    }
}
