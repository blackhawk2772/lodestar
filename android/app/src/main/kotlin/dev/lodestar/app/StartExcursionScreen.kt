package dev.lodestar.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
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

@Composable
fun LodestarStartFlow(
    uiState: StartExcursionUiState,
    onDisplayNameChange: (String) -> Unit,
    onStartClick: () -> Unit,
    onCopyCode: (String) -> Unit,
    onShareCode: (String) -> Unit,
) {
    val activeExcursion = uiState.activeExcursion
    if (activeExcursion == null) {
        StartExcursionScreen(
            displayName = uiState.displayName,
            onDisplayNameChange = onDisplayNameChange,
            isLoading = uiState.isLoading,
            canSubmit = uiState.canSubmit,
            errorMessage = uiState.errorMessage,
            onStartClick = onStartClick,
        )
    } else {
        ActiveExcursionCodeScreen(
            excursion = activeExcursion,
            onCopyCode = onCopyCode,
            onShareCode = onShareCode,
        )
    }
}

@Composable
private fun StartExcursionScreen(
    displayName: String,
    onDisplayNameChange: (String) -> Unit,
    isLoading: Boolean,
    canSubmit: Boolean,
    errorMessage: String?,
    onStartClick: () -> Unit,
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
            text = "Start an Excursion and share your code with friends.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(modifier = Modifier.height(24.dp))
        OutlinedTextField(
            value = displayName,
            onValueChange = onDisplayNameChange,
            label = { Text("Display name") },
            singleLine = true,
            enabled = !isLoading,
            modifier = Modifier.fillMaxWidth(),
        )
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
            onClick = onStartClick,
            enabled = canSubmit,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (isLoading) {
                CircularProgressIndicator(strokeWidth = 2.dp)
            } else {
                Text("Start Excursion")
            }
        }
    }
}

@Composable
private fun ActiveExcursionCodeScreen(
    excursion: ActiveExcursion,
    onCopyCode: (String) -> Unit,
    onShareCode: (String) -> Unit,
) {
    var copied by rememberSaveable(excursion.joinCode) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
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
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "Join Code",
                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = excursion.formattedJoinCode,
                    style = MaterialTheme.typography.displayMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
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
    }
}
