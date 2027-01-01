package dev.lodestar.shared

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ExcursionTarget(
    val targetId: String,
    val displayName: String,
    val isHost: Boolean,
    val relativeBearingDeg: Double?,
    val distanceMeters: Double?,
    val elevationDeltaMeters: Double?,
    val isFocused: Boolean = false,
    val isStale: Boolean = false,
    val stalenessLabel: String? = null,
) {
    fun formattedDistance(): String? = distanceMeters?.let(Geospatial::formatDistance)

    fun formattedElevationDelta(): String? = elevationDeltaMeters?.let(Geospatial::formatElevationDelta)

    fun formattedSummary(waitingLabel: String): String {
        val dist = formattedDistance() ?: return waitingLabel
        val elev = elevationDeltaMeters?.let { " · ${Geospatial.formatElevationDelta(it)}" }.orEmpty()
        val stale = stalenessLabel?.let { " · $it" }.orEmpty()
        return "$dist$elev$stale"
    }
}

data class ExcursionState(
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
    val nowEpochMs: Long = System.currentTimeMillis(),
    val gpsRequestProfile: GpsRequestProfile = AdaptiveGpsCadence.DEFAULT_PROFILE,
) {
    val targets: List<ExcursionTarget>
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
                    ExcursionTarget(
                        targetId = participant.participantId,
                        displayName = participant.displayName,
                        isHost = participant.isHost,
                        relativeBearingDeg = vector?.let {
                            Geospatial.relativeBearingDegrees(it.bearingDeg, deviceHeadingDeg)
                        },
                        distanceMeters = vector?.distanceMeters,
                        elevationDeltaMeters = vector?.elevationDeltaMeters,
                        isStale = staleness?.isStale ?: false,
                        stalenessLabel = staleness?.label,
                    )
                }
        }

    val showCalibrationPrompt: Boolean
        get() = needsCalibration && headingSource != HeadingSource.GPS_COURSE

    val isSelfHost: Boolean
        get() {
            val selfId = activeExcursion?.participantId ?: return false
            return participants.any { it.participantId == selfId && it.isHost }
        }
}

/**
 * Deep pure-Kotlin coordinator owning active **Excursion** lifecycle, HTTP Sync loop,
 * hybrid heading fusion, adaptive GPS cadence, reciprocity pause clearing, 404/401
 * termination, and **Target** projection behind a single [StateFlow] + command interface.
 */
class ExcursionController(
    private val client: LodestarClient,
    private val scope: CoroutineScope,
    private val headingController: HybridHeadingController = HybridHeadingController(),
    private val cadence: AdaptiveGpsCadence = AdaptiveGpsCadence(),
    private val positionFilter: PositionFilter = PositionFilter(),
    private val nowEpochMsProvider: () -> Long = System::currentTimeMillis,
) {
    private var cadenceState = CadenceDeviceState(
        isMoving = true,
        isBackgrounded = false,
        isLowBattery = false,
    )

    private val _state = MutableStateFlow(
        ExcursionState(
            nowEpochMs = nowEpochMsProvider(),
            gpsRequestProfile = cadence.currentProfile(cadenceState),
        ),
    )
    val state: StateFlow<ExcursionState> = _state.asStateFlow()

    @Volatile
    private var activeSyncLoop: ExcursionSyncLoop? = null
    private var syncCollectorJob: Job? = null

    fun clearError() {
        mutate { it.copy(errorMessage = null) }
    }

    fun createExcursion(displayName: String) {
        if (_state.value.isLoading) return
        mutate { it.copy(isLoading = true, errorMessage = null) }
        scope.launch {
            handleExcursionOutcome(client.createExcursion(displayName))
        }
    }

    fun joinExcursion(joinCode: String, displayName: String) {
        if (_state.value.isLoading) return
        mutate { it.copy(isLoading = true, errorMessage = null) }
        scope.launch {
            handleExcursionOutcome(client.joinExcursion(joinCode, displayName))
        }
    }

    fun leaveExcursion() {
        val leaving = _state.value.activeExcursion
        resetActiveExcursion(nextExcursion = null, errorMessage = null)
        if (leaving != null) {
            scope.launch {
                client.leaveExcursion(leaving.excursionId, leaving.sessionToken)
            }
        }
    }

    fun togglePause() {
        val current = _state.value
        if (current.activeExcursion == null) return
        val nextPaused = !current.isPaused
        mutate { state ->
            if (state.activeExcursion == null) {
                state
            } else if (nextPaused) {
                state.copy(isPaused = true, positions = emptyMap())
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
        mutate { it.copy(nowEpochMs = nowEpochMsProvider()) }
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
        mutate { it.copy(gpsRequestProfile = profile) }
        activeSyncLoop?.onCadenceChanged(profile.minIntervalMs)
    }

    fun onSensorEvent(event: DeviceSensorEvent) {
        when (event) {
            is DeviceSensorEvent.MagneticHeading -> {
                val fused = headingController.onSensorEvent(event)
                mutate {
                    it.copy(
                        deviceHeadingDeg = fused.headingDeg,
                        headingSource = fused.source,
                        needsCalibration = fused.needsCalibration,
                    )
                }
            }
            is DeviceSensorEvent.MagnetometerAccuracyChanged -> {
                val fused = headingController.onSensorEvent(event)
                mutate {
                    it.copy(needsCalibration = fused.needsCalibration)
                }
            }
            is DeviceSensorEvent.PositionFix -> {
                val filteredPosition = positionFilter.filter(
                    position = event.position,
                    accuracyMeters = event.accuracyMeters,
                    speedMps = event.speedMps,
                    elapsedRealtimeMs = event.elapsedRealtimeMs,
                ) ?: return
                val fused = headingController.onSensorEvent(event)
                if (event.speedMps != null) {
                    cadenceState = cadenceState.copy(
                        isMoving = AdaptiveGpsCadence.isMovingSpeed(event.speedMps),
                    )
                }
                val profile = cadence.currentProfile(cadenceState)
                mutate {
                    it.copy(
                        selfPosition = filteredPosition,
                        deviceHeadingDeg = fused.headingDeg,
                        headingSource = fused.source,
                        needsCalibration = fused.needsCalibration,
                        gpsRequestProfile = profile,
                        nowEpochMs = nowEpochMsProvider(),
                        errorMessage = null,
                    )
                }
                activeSyncLoop?.onCadenceChanged(profile.minIntervalMs)
                if (!_state.value.isPaused &&
                    cadence.shouldPublish(filteredPosition, event.elapsedRealtimeMs, cadenceState)
                ) {
                    activeSyncLoop?.updatePosition(
                        SyncPositionInput(
                            lat = filteredPosition.latDeg,
                            lng = filteredPosition.lngDeg,
                            altMeters = filteredPosition.altMeters,
                            headingDeg = event.courseDeg,
                            accuracyMeters = event.accuracyMeters,
                            recordedAt = event.recordedAtIso,
                        ),
                    )
                }
            }
        }
    }

    fun updateActiveExcursion(
        excursionId: String,
        transform: (ActiveExcursion) -> ActiveExcursion,
    ): Boolean {
        var updated = false
        mutate { state ->
            val current = state.activeExcursion
            if (current == null || current.excursionId != excursionId) {
                state
            } else {
                updated = true
                state.copy(
                    activeExcursion = transform(current),
                    errorMessage = null,
                )
            }
        }
        return updated
    }

    fun endExcursionLocally(excursionId: String) {
        if (_state.value.activeExcursion?.excursionId == excursionId) {
            resetActiveExcursion(nextExcursion = null, errorMessage = null)
        }
    }

    fun setErrorForExcursion(excursionId: String, message: String) {
        mutate { state ->
            if (state.activeExcursion?.excursionId != excursionId) {
                state
            } else {
                state.copy(errorMessage = message)
            }
        }
    }

    fun dispose() {
        closeActiveSync()
    }

    private fun mutate(transform: (ExcursionState) -> ExcursionState) {
        _state.update(transform)
    }

    private fun handleExcursionOutcome(outcome: LodestarOutcome<ActiveExcursion>) {
        when (outcome) {
            is LodestarOutcome.Success -> {
                val excursion = outcome.value
                resetActiveExcursion(nextExcursion = excursion, errorMessage = null)
                startSyncLoop(excursion)
            }
            is LodestarOutcome.Failure -> mutate {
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
            initialIntervalMs = _state.value.gpsRequestProfile.minIntervalMs,
        )
        activeSyncLoop = loop
        syncCollectorJob = scope.launch {
            loop.state.collect { sync ->
                if (sync.terminalError != null) {
                    val message = when (sync.terminalError) {
                        is LodestarError.NotFound -> EXCURSION_ENDED_MESSAGE
                        else -> sync.terminalError.message
                    }
                    resetActiveExcursion(nextExcursion = null, errorMessage = message)
                    return@collect
                }
                val nowMs = nowEpochMsProvider()
                mutate { state ->
                    val active = state.activeExcursion ?: return@mutate state
                    if (active.excursionId != excursion.excursionId ||
                        active.participantId != excursion.participantId
                    ) {
                        return@mutate state
                    }
                    val updatedCode = sync.joinCode ?: active.joinCode
                    val updatedActive = active.copy(
                        joinCode = updatedCode,
                        formattedJoinCode = JoinCodeFormatter.formatForDisplay(updatedCode),
                        expiresAt = sync.expiresAt ?: active.expiresAt,
                    )
                    val nextPositions = if (sync.isPaused) emptyMap() else sync.positions
                    state.copy(
                        activeExcursion = updatedActive,
                        connectionPhase = sync.phase,
                        isPaused = sync.isPaused,
                        participants = sync.participants,
                        positions = nextPositions,
                        nowEpochMs = nowMs,
                        errorMessage = if (sync.phase == ConnectionPhase.CONNECTED) null else state.errorMessage,
                    )
                }
            }
        }
        loop.start()
    }

    private fun resetActiveExcursion(
        nextExcursion: ActiveExcursion?,
        errorMessage: String?,
    ) {
        closeActiveSync()
        headingController.reset()
        cadence.reset()
        positionFilter.reset()
        mutate {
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
                nowEpochMs = nowEpochMsProvider(),
                errorMessage = errorMessage,
            )
        }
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
