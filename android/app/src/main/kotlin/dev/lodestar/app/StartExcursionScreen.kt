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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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

data class ExcursionActions(
    val onSelectMode: (EntryMode) -> Unit,
    val onDisplayNameChange: (String) -> Unit,
    val onJoinCodeChange: (String) -> Unit,
    val onSubmitClick: () -> Unit,
    val onTogglePause: () -> Unit,
    val onRotateCode: () -> Unit,
    val onExtendExcursion: () -> Unit,
    val onEndExcursion: () -> Unit,
    val onLeaveClick: () -> Unit,
    val onSelectTarget: (String?) -> Unit,
    val onCopyCode: (String) -> Unit,
    val onShareCode: (String) -> Unit,
)

@Composable
fun LodestarStartFlow(
    uiState: StartExcursionUiState,
    actions: ExcursionActions,
) {
    val activeExcursion = uiState.activeExcursion
    if (activeExcursion == null) {
        ExcursionEntryScreen(
            uiState = uiState,
            actions = actions,
        )
    } else {
        ActiveExcursionCodeScreen(
            excursion = activeExcursion,
            uiState = uiState,
            actions = actions,
        )
    }
}

@Composable
private fun ExcursionEntryScreen(
    uiState: StartExcursionUiState,
    actions: ExcursionActions,
) {
    val mode = uiState.mode
    val isLoading = uiState.isLoading
    val errorMessage = uiState.errorMessage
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
                    onClick = { actions.onSelectMode(EntryMode.START) },
                    modifier = Modifier.weight(1f),
                ) { Text("Start") }
                OutlinedButton(
                    onClick = { actions.onSelectMode(EntryMode.JOIN) },
                    modifier = Modifier.weight(1f),
                ) { Text("Join") }
            } else {
                OutlinedButton(
                    onClick = { actions.onSelectMode(EntryMode.START) },
                    modifier = Modifier.weight(1f),
                ) { Text("Start") }
                Button(
                    onClick = { actions.onSelectMode(EntryMode.JOIN) },
                    modifier = Modifier.weight(1f),
                ) { Text("Join") }
            }
        }
        Spacer(modifier = Modifier.height(20.dp))
        OutlinedTextField(
            value = uiState.displayName,
            onValueChange = actions.onDisplayNameChange,
            label = { Text("Display name") },
            singleLine = true,
            enabled = !isLoading,
            modifier = Modifier.fillMaxWidth(),
        )
        if (mode == EntryMode.JOIN) {
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = uiState.joinCodeInput,
                onValueChange = actions.onJoinCodeChange,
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
            onClick = actions.onSubmitClick,
            enabled = uiState.canSubmit,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActiveExcursionCodeScreen(
    excursion: ActiveExcursion,
    uiState: StartExcursionUiState,
    actions: ExcursionActions,
) {
    val connectionPhase = uiState.connectionPhase
    val isPaused = uiState.isPaused
    val isSelfHost = uiState.isSelfHost
    val targets = uiState.targets
    val focusedTarget = uiState.focusedTarget
    val participants = uiState.participants
    val errorMessage = uiState.errorMessage

    var copied by rememberSaveable(excursion.joinCode) { mutableStateOf(false) }
    var showHostControls by rememberSaveable(excursion.excursionId) { mutableStateOf(false) }

    if (showHostControls && isSelfHost) {
        ModalBottomSheet(
            onDismissRequest = { showHostControls = false },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.host_controls_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                OutlinedButton(
                    onClick = {
                        actions.onRotateCode()
                        showHostControls = false
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.host_controls_rotate_code))
                }
                OutlinedButton(
                    onClick = {
                        actions.onExtendExcursion()
                        showHostControls = false
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.host_controls_extend))
                }
                Button(
                    onClick = {
                        actions.onEndExcursion()
                        showHostControls = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.host_controls_end))
                }
                TextButton(
                    onClick = { showHostControls = false },
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text(stringResource(R.string.host_controls_close))
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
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
                            actions.onCopyCode(excursion.formattedJoinCode)
                            copied = true
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(if (copied) "Copied" else "Copy")
                    }
                    Button(
                        onClick = { actions.onShareCode(excursion.formattedJoinCode) },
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
                        onClick = actions.onTogglePause,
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
            if (uiState.showCalibrationPrompt) {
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
                deviceHeadingDeg = uiState.deviceHeadingDeg,
                targets = targets,
                focusedTarget = focusedTarget,
                onSelectTarget = actions.onSelectTarget,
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
                            .clickable { actions.onSelectTarget(target.targetId) },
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
                    onClick = actions.onTogglePause,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 56.dp),
                ) {
                    Text(stringResource(R.string.sharing_pause_button))
                }
            }
            FilledTonalButton(
                onClick = actions.onLeaveClick,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 56.dp),
            ) {
                Text("Leave Excursion")
            }
        }
    }
}
