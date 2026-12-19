package dev.lodestar.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.lodestar.shared.ActiveExcursion
import dev.lodestar.shared.ParticipantView

@Composable
fun LodestarStartFlow(
    uiState: StartExcursionUiState,
    onSelectMode: (EntryMode) -> Unit,
    onDisplayNameChange: (String) -> Unit,
    onJoinCodeChange: (String) -> Unit,
    onSubmitClick: () -> Unit,
    onLeaveClick: () -> Unit,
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
            participants = uiState.participants,
            errorMessage = uiState.errorMessage,
            onCopyCode = onCopyCode,
            onShareCode = onShareCode,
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
    participants: List<ParticipantView>,
    errorMessage: String?,
    onCopyCode: (String) -> Unit,
    onShareCode: (String) -> Unit,
    onLeaveClick: () -> Unit,
) {
    var copied by rememberSaveable(excursion.joinCode) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Excursion Active",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(16.dp))
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "Join Code",
                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = excursion.formattedJoinCode,
                    style = MaterialTheme.typography.displaySmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = {
                    onCopyCode(excursion.formattedJoinCode)
                    copied = true
                },
                modifier = Modifier.weight(1f),
            ) {
                Text(if (copied) "Copied" else "Copy Code")
            }
            Button(
                onClick = { onShareCode(excursion.formattedJoinCode) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Share")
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
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = "Participants (${participants.size})",
            style = MaterialTheme.typography.titleMedium,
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
            items(participants, key = { it.participantId }) { participant ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = participant.displayName,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                        )
                        if (participant.isHost) {
                            Text(
                                text = "Host",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        FilledTonalButton(
            onClick = onLeaveClick,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Leave Excursion")
        }
    }
}
