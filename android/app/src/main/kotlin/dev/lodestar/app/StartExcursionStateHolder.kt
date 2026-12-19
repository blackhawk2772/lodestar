package dev.lodestar.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.lodestar.shared.ActiveExcursion
import dev.lodestar.shared.ClientEvent
import dev.lodestar.shared.DeviceSensorEvent
import dev.lodestar.shared.DisplayNameValidator
import dev.lodestar.shared.ExcursionConnection
import dev.lodestar.shared.ExcursionSocketFactory
import dev.lodestar.shared.ExcursionSocketListener
import dev.lodestar.shared.GeoPoint
import dev.lodestar.shared.Geospatial
import dev.lodestar.shared.HeadingSource
import dev.lodestar.shared.HybridHeadingController
import dev.lodestar.shared.JoinCodeFormatter
import dev.lodestar.shared.LodestarClient
import dev.lodestar.shared.LodestarError
import dev.lodestar.shared.LodestarNetwork
import dev.lodestar.shared.LodestarOutcome
import dev.lodestar.shared.ParticipantView
import dev.lodestar.shared.PositionView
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
) {
    fun formattedSummary(waitingLabel: String): String {
        val dist = distanceMeters?.let(Geospatial::formatDistance) ?: return waitingLabel
        val elev = elevationDeltaMeters?.let { " · ${Geospatial.formatElevationDelta(it)}" }.orEmpty()
        return "$dist$elev"
    }
}

data class StartExcursionUiState(
    val mode: EntryMode = EntryMode.START,
    val displayName: String = "",
    val joinCodeInput: String = "",
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val activeExcursion: ActiveExcursion? = null,
    val participants: List<ParticipantView> = emptyList(),
    val selfPosition: GeoPoint? = null,
    val deviceHeadingDeg: Double = 0.0,
    val headingSource: HeadingSource = HeadingSource.MAGNETOMETER,
    val needsCalibration: Boolean = false,
    val positions: Map<String, PositionView> = emptyMap(),
    val focusedTargetId: String? = null,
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
                    )
                }
        }

    val focusedTarget: CompassTarget?
        get() = targets.firstOrNull { it.isFocused }

    val showCalibrationPrompt: Boolean
        get() = needsCalibration && headingSource != HeadingSource.GPS_COURSE
}

class StartExcursionStateHolder(
    private val client: LodestarClient,
    private val socketFactory: ExcursionSocketFactory,
    private val scope: CoroutineScope,
    private val headingController: HybridHeadingController = HybridHeadingController(),
) {
    private val _uiState = MutableStateFlow(StartExcursionUiState())
    val uiState: StateFlow<StartExcursionUiState> = _uiState.asStateFlow()

    private var activeConnection: ExcursionConnection? = null
    private var activeConnectionCancelled: AtomicBoolean? = null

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
        closeActiveConnection()
        headingController.reset()
        _uiState.update {
            it.copy(
                activeExcursion = null,
                participants = emptyList(),
                selfPosition = null,
                deviceHeadingDeg = 0.0,
                headingSource = HeadingSource.MAGNETOMETER,
                needsCalibration = false,
                positions = emptyMap(),
                focusedTargetId = null,
                errorMessage = null,
            )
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
                _uiState.update {
                    it.copy(
                        selfPosition = event.position,
                        deviceHeadingDeg = fused.headingDeg,
                        headingSource = fused.source,
                        needsCalibration = fused.needsCalibration,
                        errorMessage = null,
                    )
                }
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

    fun onSelectTarget(targetId: String?) {
        _uiState.update { state ->
            val next = if (state.focusedTargetId == targetId) null else targetId
            state.copy(focusedTargetId = next)
        }
    }

    fun dispose() {
        closeActiveConnection()
    }

    private fun handleExcursionOutcome(outcome: LodestarOutcome<ActiveExcursion>) {
        when (outcome) {
            is LodestarOutcome.Success -> {
                val excursion = outcome.value
                // Cleanly close any previous active Excursion connection and reset sensor fusion
                closeActiveConnection()
                headingController.reset()
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = null,
                        activeExcursion = excursion,
                        participants = emptyList(),
                        selfPosition = null,
                        deviceHeadingDeg = 0.0,
                        headingSource = HeadingSource.MAGNETOMETER,
                        needsCalibration = false,
                        positions = emptyMap(),
                        focusedTargetId = null,
                    )
                }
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
        activeConnection = socketFactory.connect(
            excursionId = excursion.excursionId,
            sessionToken = excursion.sessionToken,
            listener = object : ExcursionSocketListener {
                private fun isCurrent(state: StartExcursionUiState): Boolean =
                    !cancelled.get() &&
                        state.activeExcursion?.excursionId == excursion.excursionId &&
                        state.activeExcursion.participantId == excursion.participantId

                override fun onEvent(event: ServerEvent) {
                    if (cancelled.get()) return
                    when (event) {
                        is ServerEvent.Snapshot -> _uiState.update { state ->
                            if (!isCurrent(state)) return@update state
                            state.copy(
                                participants = event.participants,
                                positions = event.positions.associateBy { it.targetId },
                                errorMessage = null,
                            )
                        }
                        is ServerEvent.ParticipantJoined -> _uiState.update { state ->
                            if (!isCurrent(state)) return@update state
                            if (state.participants.any { it.participantId == event.participant.participantId }) {
                                state
                            } else {
                                state.copy(participants = state.participants + event.participant)
                            }
                        }
                        is ServerEvent.PositionBroadcast -> _uiState.update { state ->
                            if (!isCurrent(state)) return@update state
                            state.copy(
                                positions = state.positions + (event.position.targetId to event.position),
                                errorMessage = null,
                            )
                        }
                        is ServerEvent.Error -> _uiState.update { state ->
                            if (!isCurrent(state)) return@update state
                            state.copy(errorMessage = event.message)
                        }
                    }
                }

                override fun onClosed(reason: String?) {
                    // Graceful close; handled explicitly by reconnect logic in Ticket 05
                }

                override fun onFailure(error: LodestarError) {
                    if (cancelled.get()) return
                    _uiState.update { state ->
                        if (!isCurrent(state)) return@update state
                        state.copy(errorMessage = error.message)
                    }
                }
            },
        )
    }

    private fun closeActiveConnection() {
        activeConnectionCancelled?.set(true)
        activeConnectionCancelled = null
        activeConnection?.close()
        activeConnection = null
    }
}

class StartExcursionViewModel(
    private val network: LodestarNetwork,
) : ViewModel() {
    private val holder = StartExcursionStateHolder(
        client = network.client,
        socketFactory = network.socketFactory,
        scope = viewModelScope,
    )
    val uiState: StateFlow<StartExcursionUiState> = holder.uiState

    fun onSelectMode(mode: EntryMode) = holder.onSelectMode(mode)
    fun onDisplayNameChange(value: String) = holder.onDisplayNameChange(value)
    fun onJoinCodeChange(value: String) = holder.onJoinCodeChange(value)
    fun onSubmit() = holder.onSubmit()
    fun onLeaveExcursion() = holder.onLeaveExcursion()
    fun onSensorEvent(event: DeviceSensorEvent) = holder.onSensorEvent(event)
    fun onSelectTarget(targetId: String?) = holder.onSelectTarget(targetId)

    override fun onCleared() {
        holder.dispose()
        network.close()
        super.onCleared()
    }

    class Factory(
        private val networkFactory: () -> LodestarNetwork,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(StartExcursionViewModel::class.java)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return StartExcursionViewModel(networkFactory()) as T
        }
    }
}
