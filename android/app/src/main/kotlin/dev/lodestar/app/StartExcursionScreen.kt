package dev.lodestar.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.lodestar.shared.ActiveExcursion
import dev.lodestar.shared.ConnectionPhase
import dev.lodestar.shared.ParticipantView

@Composable
fun LodestarStartFlow(
    uiState: StartExcursionUiState,
    onSelectMode: (EntryMode) -> Unit,
    onDisplayNameChange: (String) -> Unit,
    onJoinCodeChange: (String) -> Unit,
    onSubmitClick: () -> Unit,
    onTogglePause: () -> Unit,
    onRotateCode: () -> Unit,
    onExtendExcursion: () -> Unit,
    onEndExcursion: () -> Unit,
    onLeaveClick: () -> Unit,
    onSelectTarget: (String?) -> Unit,
    onCopyCode: (String) -> Unit,
    onShareCode: (String) -> Unit,
) {
    val activeExcursion = uiState.activeExcursion
    if (activeExcursion == null) {
        ExcursionEntryScreen(
            mode = uiState.mode,
            onSelectMode = onSelectMode,
            displayName = uiState.displayName,
            onDisplayNameChange = onDisplayNameChange,
            joinCodeInput = uiState.joinCodeInput,
            onJoinCodeChange = onJoinCodeChange,
            isLoading = uiState.isLoading,
            canSubmit = uiState.canSubmit,
            errorMessage = uiState.errorMessage,
            onSubmitClick = onSubmitClick,
        )
    } else {
        ActiveExcursionCodeScreen(
            excursion = activeExcursion,
            connectionPhase = uiState.connectionPhase,
            isPaused = uiState.isPaused,
            isSelfHost = uiState.isSelfHost,
            deviceHeadingDeg = uiState.deviceHeadingDeg,
            showCalibrationPrompt = uiState.showCalibrationPrompt,
            targets = uiState.targets,
            focusedTarget = uiState.focusedTarget,
            participants = uiState.participants,
            errorMessage = uiState.errorMessage,
            onSelectTarget = onSelectTarget,
            onCopyCode = onCopyCode,
            onShareCode = onShareCode,
            onTogglePause = onTogglePause,
            onRotateCode = onRotateCode,
            onExtendExcursion = onExtendExcursion,
            onEndExcursion = onEndExcursion,
            onLeaveClick = onLeaveClick,
        )
    }
}

@Composable
private fun ExcursionEntryScreen(
    mode: EntryMode,
    onSelectMode: (EntryMode) -> Unit,
    displayName: String,
    onDisplayNameChange: (String) -> Unit,
    joinCodeInput: String,
    onJoinCodeChange: (String) -> Unit,
    isLoading: Boolean,
    canSubmit: Boolean,
    errorMessage: String?,
    onSubmitClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Lodestar",
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = if (mode == EntryMode.START) {
                "Start an Excursion and share your code with friends."
            } else {
                "Enter a 6-character code to join your friends' Excursion."
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(modifier = Modifier.height(20.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (mode == EntryMode.START) {
                Button(
                    onClick = { onSelectMode(EntryMode.START) },
                    modifier = Modifier.weight(1f),
                ) { Text("Start") }
                OutlinedButton(
                    onClick = { onSelectMode(EntryMode.JOIN) },
                    modifier = Modifier.weight(1f),
                ) { Text("Join") }
            } else {
                OutlinedButton(
                    onClick = { onSelectMode(EntryMode.START) },
                    modifier = Modifier.weight(1f),
                ) { Text("Start") }
                Button(
                    onClick = { onSelectMode(EntryMode.JOIN) },
                    modifier = Modifier.weight(1f),
                ) { Text("Join") }
            }
        }
        Spacer(modifier = Modifier.height(20.dp))
        OutlinedTextField(
            value = displayName,
            onValueChange = onDisplayNameChange,
            label = { Text("Display name") },
            singleLine = true,
            enabled = !isLoading,
            modifier = Modifier.fillMaxWidth(),
        )
        if (mode == EntryMode.JOIN) {
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = joinCodeInput,
                onValueChange = onJoinCodeChange,
                label = { Text("Join code (e.g. K7M-9PX)") },
                singleLine = true,
                enabled = !isLoading,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (errorMessage != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = errorMessage,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = onSubmitClick,
            enabled = canSubmit,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (isLoading) {
                CircularProgressIndicator(strokeWidth = 2.dp)
            } else {
                Text(if (mode == EntryMode.START) "Start Excursion" else "Join Excursion")
            }
        }
    }
}

@Composable
private fun ActiveExcursionCodeScreen(
    excursion: ActiveExcursion,
    connectionPhase: ConnectionPhase,
    isPaused: Boolean,
    isSelfHost: Boolean,
    deviceHeadingDeg: Double,
    showCalibrationPrompt: Boolean,
    targets: List<CompassTarget>,
    focusedTarget: CompassTarget?,
    participants: List<ParticipantView>,
    errorMessage: String?,
    onSelectTarget: (String?) -> Unit,
    onCopyCode: (String) -> Unit,
    onShareCode: (String) -> Unit,
    onTogglePause: () -> Unit,
    onRotateCode: () -> Unit,
    onExtendExcursion: () -> Unit,
    onEndExcursion: () -> Unit,
    onLeaveClick: () -> Unit,
) {
    var copied by rememberSaveable(excursion.joinCode) { mutableStateOf(false) }
    var showHostControls by rememberSaveable(excursion.excursionId) { mutableStateOf(false) }

    if (showHostControls && isSelfHost) {
        AlertDialog(
            onDismissRequest = { showHostControls = false },
            title = { Text(stringResource(R.string.host_controls_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            onRotateCode()
                            showHostControls = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.host_controls_rotate_code))
                    }
                    OutlinedButton(
                        onClick = {
                            onExtendExcursion()
                            showHostControls = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.host_controls_extend))
                    }
                    Button(
                        onClick = {
                            onEndExcursion()
                            showHostControls = false
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.host_controls_end))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showHostControls = false }) {
                    Text(stringResource(R.string.host_controls_close))
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "Join Code",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Text(
                        text = excursion.formattedJoinCode,
                        style = MaterialTheme.typography.headlineSmall,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            onCopyCode(excursion.formattedJoinCode)
                            copied = true
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(if (copied) "Copied" else "Copy")
                    }
                    Button(
                        onClick = { onShareCode(excursion.formattedJoinCode) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text("Share")
                    }
                }
            }
        }
        if (connectionPhase == ConnectionPhase.RECONNECTING) {
            Spacer(modifier = Modifier.height(8.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                ),
            ) {
                Text(
                    text = stringResource(R.string.connection_reconnecting_banner),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        if (errorMessage != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = errorMessage,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (isPaused) {
            Spacer(modifier = Modifier.height(24.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.sharing_paused_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.sharing_paused_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onTogglePause,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(stringResource(R.string.sharing_paused_resume))
                    }
                }
            }
            Spacer(modifier = Modifier.weight(1f))
        } else {
            if (showCalibrationPrompt) {
                Spacer(modifier = Modifier.height(8.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    ),
                ) {
                    Text(
                        text = stringResource(R.string.compass_calibration_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            CompassDial(
                deviceHeadingDeg = deviceHeadingDeg,
                targets = targets,
                focusedTarget = focusedTarget,
                onSelectTarget = onSelectTarget,
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Targets (${targets.size}) · Participants (${participants.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(8.dp))
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(targets, key = { it.targetId }) { target ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
                            .alpha(if (target.isStale) 0.6f else 1f)
                            .clickable { onSelectTarget(target.targetId) },
                        colors = if (target.isFocused) {
                            CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                            )
                        } else {
                            CardDefaults.cardColors()
                        },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Text(
                                    text = target.displayName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = target.formattedSummary(waitingLabel = "Waiting for Position"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (target.isFocused) {
                                Text(
                                    text = "Focused",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else if (target.isHost) {
                                Text(
                                    text = "Host",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.secondary,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (isSelfHost) {
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = { showHostControls = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
            ) {
                Text(stringResource(R.string.host_controls_button))
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!isPaused) {
                OutlinedButton(
                    onClick = onTogglePause,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 56.dp),
                ) {
                    Text(stringResource(R.string.sharing_pause_button))
                }
            }
            FilledTonalButton(
                onClick = onLeaveClick,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 56.dp),
            ) {
                Text("Leave Excursion")
            }
        }
    }
}
