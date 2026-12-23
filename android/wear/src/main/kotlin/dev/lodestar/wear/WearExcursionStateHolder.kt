package dev.lodestar.wear

import dev.lodestar.shared.ActiveExcursion
import dev.lodestar.shared.AdaptiveGpsCadence
import dev.lodestar.shared.ConnectionPhase
import dev.lodestar.shared.DeviceSensorEvent
import dev.lodestar.shared.DisplayNameValidator
import dev.lodestar.shared.ExcursionController
import dev.lodestar.shared.ExcursionState
import dev.lodestar.shared.ExcursionTarget
import dev.lodestar.shared.GeoPoint
import dev.lodestar.shared.Geospatial
import dev.lodestar.shared.GpsRequestProfile
import dev.lodestar.shared.HeadingSource
import dev.lodestar.shared.HybridHeadingController
import dev.lodestar.shared.JoinCodeFormatter
import dev.lodestar.shared.LodestarClient
import dev.lodestar.shared.ParticipantView
import dev.lodestar.shared.PositionView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class WearScreen {
    COMPASS,
    PARTICIPANTS,
}

interface DisplayNameStore {
    fun load(): String
    fun save(displayName: String)
}

data class WearUiState(
    val displayName: String = "",
    val joinCodeInput: String = "",
    val currentScreen: WearScreen = WearScreen.COMPASS,
    val isAmbient: Boolean = false,
    val excursionState: ExcursionState = ExcursionState(),
    val focusedTargetId: String? = null,
    internal val hasExplicitTargetSelection: Boolean = false,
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
    val isSelfHost: Boolean get() = excursionState.isSelfHost

    val canCreate: Boolean
        get() = !isLoading && DisplayNameValidator.normalizeOrNull(displayName) != null

    val canJoin: Boolean
        get() = canCreate && JoinCodeFormatter.normalizeOrNull(joinCodeInput) != null

    val targets: List<ExcursionTarget>
        get() = excursionState.targets.map { t ->
            if (t.targetId == focusedTargetId) t.copy(isFocused = true) else t
        }

    val focusedTarget: ExcursionTarget?
        get() = if (isPaused) null else targets.firstOrNull { it.isFocused }

    val showCalibrationPrompt: Boolean
        get() = !isAmbient && excursionState.showCalibrationPrompt

    val showReadOnlyJoinCode: Boolean
        get() = activeExcursion != null && isSelfHost
}

/**
 * Thin Wear OS adapter over `:shared`'s deep [ExcursionController].
 * Owns only watch-specific state: persisted display name, 2-screen navigation,
 * ambient mode, and nearest-**Target** focus-lock policy.
 */
class WearExcursionStateHolder(
    client: LodestarClient,
    scope: CoroutineScope,
    private val displayNameStore: DisplayNameStore,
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
    private val _uiState = MutableStateFlow(
        WearUiState(
            displayName = displayNameStore.load(),
            excursionState = controller.state.value,
        ),
    )
    val uiState: StateFlow<WearUiState> = _uiState.asStateFlow()

    private val stateCollectorJob: Job = scope.launch(
        context = Dispatchers.Unconfined,
        start = CoroutineStart.UNDISPATCHED,
    ) {
        controller.state.collect { excursionState ->
            _uiState.update { state ->
                val activeChanged = state.excursionState.activeExcursion?.excursionId != excursionState.activeExcursion?.excursionId ||
                    state.excursionState.activeExcursion?.participantId != excursionState.activeExcursion?.participantId
                val (nextFocused, nextExplicit) = resolveFocusSelection(
                    currentFocusedId = if (activeChanged) null else state.focusedTargetId,
                    hasExplicitSelection = !activeChanged && !excursionState.isPaused && state.hasExplicitTargetSelection,
                    excursionState = excursionState,
                )
                state.copy(
                    excursionState = excursionState,
                    currentScreen = if (activeChanged) WearScreen.COMPASS else state.currentScreen,
                    isAmbient = if (excursionState.activeExcursion == null) false else state.isAmbient,
                    focusedTargetId = nextFocused,
                    hasExplicitTargetSelection = nextExplicit,
                )
            }
        }
    }

    fun onDisplayNameChange(value: String) {
        displayNameStore.save(value)
        _uiState.update { it.copy(displayName = value) }
        controller.clearError()
    }

    fun onJoinCodeChange(value: String) {
        _uiState.update { it.copy(joinCodeInput = value) }
        controller.clearError()
    }

    fun onCreateExcursion() {
        controller.createExcursion(_uiState.value.displayName)
    }

    fun onJoinExcursion() {
        val current = _uiState.value
        controller.joinExcursion(current.joinCodeInput, current.displayName)
    }

    fun onNavigateToScreen(screen: WearScreen) {
        _uiState.update { it.copy(currentScreen = screen) }
    }

    fun onSelectTarget(targetId: String) {
        _uiState.update { state ->
            if (state.isPaused) return@update state
            val selfId = state.activeExcursion?.participantId
            if (state.participants.none { it.participantId == targetId && it.participantId != selfId }) {
                return@update state
            }
            state.copy(
                focusedTargetId = targetId,
                hasExplicitTargetSelection = true,
                currentScreen = WearScreen.COMPASS,
            )
        }
    }

    fun onTogglePause() = controller.togglePause()

    fun onLeaveExcursion() = controller.leaveExcursion()

    fun onAmbientModeChanged(isAmbient: Boolean) {
        _uiState.update { state ->
            state.copy(isAmbient = if (state.activeExcursion == null) false else isAmbient)
        }
        controller.onDevicePowerOrAppState(isBackgrounded = isAmbient)
    }

    fun onNetworkAvailable() = controller.onNetworkAvailable()

    fun onClockTick() = controller.onClockTick()

    fun onDevicePowerOrAppState(
        isBackgrounded: Boolean? = null,
        isLowBattery: Boolean? = null,
    ) = controller.onDevicePowerOrAppState(isBackgrounded, isLowBattery)

    fun onSensorEvent(event: DeviceSensorEvent) = controller.onSensorEvent(event)

    fun dispose() {
        stateCollectorJob.cancel()
        controller.dispose()
    }

    private fun resolveFocusSelection(
        currentFocusedId: String?,
        hasExplicitSelection: Boolean,
        excursionState: ExcursionState,
    ): Pair<String?, Boolean> {
        if (excursionState.isPaused) return null to false
        val selfId = excursionState.activeExcursion?.participantId
        val others = excursionState.participants.filter { it.participantId != selfId }
        if (others.isEmpty()) {
            return null to false
        }
        if (hasExplicitSelection &&
            currentFocusedId != null &&
            others.any { it.participantId == currentFocusedId }
        ) {
            return currentFocusedId to true
        }
        val selfPos = excursionState.selfPosition
        if (selfPos != null) {
            val nearest = others
                .mapNotNull { participant ->
                    val pos = excursionState.positions[participant.participantId] ?: return@mapNotNull null
                    participant.participantId to Geospatial.distanceMeters(selfPos, pos.toGeoPoint())
                }
                .minByOrNull { it.second }
            if (nearest != null) return nearest.first to false
        }
        if (currentFocusedId != null && others.any { it.participantId == currentFocusedId }) {
            return currentFocusedId to false
        }
        val fallback = others.firstOrNull { excursionState.positions.containsKey(it.participantId) }?.participantId
            ?: others.first().participantId
        return fallback to false
    }

    companion object {
        const val EXCURSION_ENDED_MESSAGE: String = ExcursionController.EXCURSION_ENDED_MESSAGE
    }
}
