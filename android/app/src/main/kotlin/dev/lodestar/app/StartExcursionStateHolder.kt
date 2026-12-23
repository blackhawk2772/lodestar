package dev.lodestar.app

import dev.lodestar.shared.ActiveExcursion
import dev.lodestar.shared.AdaptiveGpsCadence
import dev.lodestar.shared.ConnectionPhase
import dev.lodestar.shared.DeviceSensorEvent
import dev.lodestar.shared.DisplayNameValidator
import dev.lodestar.shared.ExcursionController
import dev.lodestar.shared.ExcursionState
import dev.lodestar.shared.ExcursionTarget
import dev.lodestar.shared.GeoPoint
import dev.lodestar.shared.GpsRequestProfile
import dev.lodestar.shared.HeadingSource
import dev.lodestar.shared.HybridHeadingController
import dev.lodestar.shared.JoinCodeFormatter
import dev.lodestar.shared.LodestarClient
import dev.lodestar.shared.LodestarOutcome
import dev.lodestar.shared.ParticipantView
import dev.lodestar.shared.PositionView
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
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

data class StartExcursionUiState(
    val mode: EntryMode = EntryMode.START,
    val displayName: String = "",
    val joinCodeInput: String = "",
    val excursionState: ExcursionState = ExcursionState(),
    val focusedTargetId: String? = null,
    val feedbackEvent: FeedbackEvent? = null,
    val isEndConfirmationVisible: Boolean = false,
) {
    val isLoading: Boolean get() = excursionState.isLoading
    val errorMessage: String? get() = excursionState.errorMessage
    val activeExcursion: ActiveExcursion? get() = excursionState.activeExcursion
    val connectionPhase: ConnectionPhase get() = excursionState.connectionPhase
    val isPaused: Boolean get() = excursionState.isPaused
    val participants: List<ParticipantView> get() = excursionState.participants
    val selfPosition: GeoPoint? get() = excursionState.selfPosition
    val deviceHeadingDeg: Double get() = excursionState.deviceHeadingDeg
    val headingSource: HeadingSource get() = excursionState.headingSource
    val needsCalibration: Boolean get() = excursionState.needsCalibration
    val positions: Map<String, PositionView> get() = excursionState.positions
    val nowEpochMs: Long get() = excursionState.nowEpochMs
    val gpsRequestProfile: GpsRequestProfile get() = excursionState.gpsRequestProfile
    val showCalibrationPrompt: Boolean get() = excursionState.showCalibrationPrompt
    val isSelfHost: Boolean get() = excursionState.isSelfHost

    val canSubmit: Boolean
        get() {
            if (isLoading) return false
            if (DisplayNameValidator.normalizeOrNull(displayName) == null) return false
            return when (mode) {
                EntryMode.START -> true
                EntryMode.JOIN -> JoinCodeFormatter.normalizeOrNull(joinCodeInput) != null
            }
        }

    val targets: List<ExcursionTarget>
        get() = excursionState.targets.map { t ->
            if (t.targetId == focusedTargetId) t.copy(isFocused = true) else t
        }

    val focusedTarget: ExcursionTarget?
        get() = targets.firstOrNull { it.isFocused }
}

class StartExcursionStateHolder(
    private val client: LodestarClient,
    private val scope: CoroutineScope,
    headingController: HybridHeadingController = HybridHeadingController(),
    cadence: AdaptiveGpsCadence = AdaptiveGpsCadence(),
    nowEpochMsProvider: () -> Long = System::currentTimeMillis,
    private val controller: ExcursionController = ExcursionController(
        client = client,
        scope = scope,
        headingController = headingController,
        cadence = cadence,
        nowEpochMsProvider = nowEpochMsProvider,
    ),
) {
    private val _uiState = MutableStateFlow(StartExcursionUiState(excursionState = controller.state.value))
    val uiState: StateFlow<StartExcursionUiState> = _uiState.asStateFlow()

    private var hostActionJob: Job? = null
    private val nextFeedbackId = AtomicLong(1L)

    private val stateCollectorJob: Job = scope.launch(
        context = Dispatchers.Unconfined,
        start = CoroutineStart.UNDISPATCHED,
    ) {
        controller.state.collect { excursionState ->
            var activeChanged = false
            _uiState.update { state ->
                val changed = state.excursionState.activeExcursion?.excursionId != excursionState.activeExcursion?.excursionId ||
                    state.excursionState.activeExcursion?.participantId != excursionState.activeExcursion?.participantId
                activeChanged = changed
                val nextFocused = when {
                    changed -> null
                    excursionState.isPaused -> null
                    else -> state.focusedTargetId?.takeIf { id ->
                        excursionState.participants.any { it.participantId == id }
                    }
                }
                state.copy(
                    excursionState = excursionState,
                    focusedTargetId = nextFocused,
                    feedbackEvent = if (changed) null else state.feedbackEvent,
                    isEndConfirmationVisible = !changed &&
                        state.isEndConfirmationVisible &&
                        excursionState.isSelfHost,
                )
            }
            if (activeChanged) {
                hostActionJob?.cancel()
                hostActionJob = null
            }
        }
    }

    fun onSelectMode(mode: EntryMode) {
        _uiState.update { it.copy(mode = mode) }
        controller.clearError()
    }

    fun onDisplayNameChange(value: String) {
        _uiState.update { it.copy(displayName = value) }
        controller.clearError()
    }

    fun onJoinCodeChange(value: String) {
        _uiState.update { it.copy(joinCodeInput = value) }
        controller.clearError()
    }

    fun onSubmit() {
        when (_uiState.value.mode) {
            EntryMode.START -> onStartExcursion()
            EntryMode.JOIN -> onJoinExcursion()
        }
    }

    fun onStartExcursion() {
        controller.createExcursion(_uiState.value.displayName)
    }

    fun onJoinExcursion() {
        val current = _uiState.value
        controller.joinExcursion(current.joinCodeInput, current.displayName)
    }

    fun onLeaveExcursion() {
        hostActionJob?.cancel()
        hostActionJob = null
        controller.leaveExcursion()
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

    fun onRotateJoinCode() = launchHostAction(
        request = { excursion -> client.rotateJoinCode(excursion.excursionId, excursion.sessionToken) },
        onSuccess = { excursion, newCode ->
            val updated = controller.updateActiveExcursion(excursion.excursionId) { current ->
                current.copy(
                    joinCode = newCode,
                    formattedJoinCode = JoinCodeFormatter.formatForDisplay(newCode),
                )
            }
            if (updated) emitFeedback(FeedbackKind.JOIN_CODE_ROTATED)
        },
    )

    fun onExtendExcursion() = launchHostAction(
        request = { excursion -> client.extendExcursion(excursion.excursionId, excursion.sessionToken) },
        onSuccess = { excursion, newExpiry ->
            val updated = controller.updateActiveExcursion(excursion.excursionId) { current ->
                current.copy(expiresAt = newExpiry)
            }
            if (updated) emitFeedback(FeedbackKind.EXCURSION_EXTENDED)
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
                controller.endExcursionLocally(excursion.excursionId)
            },
        )
    }

    fun onTogglePause() = controller.togglePause()

    fun onNetworkAvailable() = controller.onNetworkAvailable()

    fun onClockTick() = controller.onClockTick()

    fun onDevicePowerOrAppState(
        isBackgrounded: Boolean? = null,
        isLowBattery: Boolean? = null,
    ) = controller.onDevicePowerOrAppState(isBackgrounded, isLowBattery)

    fun onSensorEvent(event: DeviceSensorEvent) = controller.onSensorEvent(event)

    fun onSelectTarget(targetId: String?) {
        _uiState.update { state ->
            val next = if (state.focusedTargetId == targetId) null else targetId
            state.copy(focusedTargetId = next)
        }
    }

    fun dispose() {
        stateCollectorJob.cancel()
        hostActionJob?.cancel()
        hostActionJob = null
        controller.dispose()
    }

    private fun emitFeedback(kind: FeedbackKind) {
        val event = FeedbackEvent(id = nextFeedbackId.getAndIncrement(), kind = kind)
        _uiState.update { it.copy(feedbackEvent = event) }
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
                is LodestarOutcome.Failure ->
                    controller.setErrorForExcursion(excursion.excursionId, outcome.error.message)
            }
        }
    }

    companion object {
        const val EXCURSION_ENDED_MESSAGE: String = ExcursionController.EXCURSION_ENDED_MESSAGE
    }
}
