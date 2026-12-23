package dev.lodestar.app

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lodestar.app.ui.theme.LodestarTheme
import dev.lodestar.app.ui.theme.ThemeMode
import dev.lodestar.shared.ActiveExcursion
import dev.lodestar.shared.ConnectionPhase
import dev.lodestar.shared.ExcursionState
import dev.lodestar.shared.ExcursionTarget
import dev.lodestar.shared.GeoPoint
import dev.lodestar.shared.ParticipantView
import dev.lodestar.shared.PositionView
import dev.lodestar.shared.TargetKind

data class ExcursionActions(
    val onSelectMode: (EntryMode) -> Unit,
    val onDisplayNameChange: (String) -> Unit,
    val onJoinCodeChange: (String) -> Unit,
    val onSubmitClick: () -> Unit,
    val onTogglePause: () -> Unit,
    val onRotateCode: () -> Unit,
    val onExtendExcursion: () -> Unit,
    val onRequestEndExcursion: () -> Unit,
    val onDismissEndExcursionConfirmation: () -> Unit,
    val onConfirmEndExcursion: () -> Unit,
    val onLeaveClick: () -> Unit,
    val onSelectTarget: (String?) -> Unit,
    val onCopyCode: (String) -> Unit,
    val onShareCode: (String) -> Unit,
    val onCycleThemeMode: () -> Unit = {},
    val onConsumeFeedback: (Long) -> Unit = {},
)

@Composable
fun LodestarStartFlow(
    uiState: StartExcursionUiState,
    actions: ExcursionActions,
    themeMode: ThemeMode = ThemeMode.SYSTEM,
) {
    val activeExcursion = uiState.activeExcursion
    if (activeExcursion == null) {
        ExcursionEntryScreen(
            uiState = uiState,
            actions = actions,
            themeMode = themeMode,
        )
    } else {
        ActiveExcursionCodeScreen(
            excursion = activeExcursion,
            uiState = uiState,
            actions = actions,
            themeMode = themeMode,
        )
    }
}

@Composable
private fun ThemeModeIconButton(
    themeMode: ThemeMode,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val iconRes = when (themeMode) {
        ThemeMode.SYSTEM -> R.drawable.ic_theme_auto
        ThemeMode.LIGHT -> R.drawable.ic_light_mode
        ThemeMode.DARK -> R.drawable.ic_dark_mode
    }
    IconButton(
        onClick = onClick,
        modifier = modifier.size(44.dp),
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = stringResource(R.string.theme_mode_toggle),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun LodestarEmblem(modifier: Modifier = Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    val container = MaterialTheme.colorScheme.primaryContainer
    val north = MaterialTheme.colorScheme.error
    Surface(
        modifier = modifier.size(72.dp),
        shape = RoundedCornerShape(22.dp),
        color = container,
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(14.dp)) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val r = size.minDimension / 2f
            drawCircle(
                color = primary.copy(alpha = 0.25f),
                radius = r,
                center = c,
                style = Stroke(width = 2.dp.toPx()),
            )
            // North pointer
            val northPath = Path().apply {
                moveTo(c.x, c.y - r * 0.88f)
                lineTo(c.x + r * 0.28f, c.y)
                lineTo(c.x - r * 0.28f, c.y)
                close()
            }
            // South pointer
            val southPath = Path().apply {
                moveTo(c.x, c.y + r * 0.88f)
                lineTo(c.x + r * 0.28f, c.y)
                lineTo(c.x - r * 0.28f, c.y)
                close()
            }
            drawPath(northPath, color = north)
            drawPath(southPath, color = primary)
            drawCircle(color = container, radius = 3.dp.toPx(), center = c)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExcursionEntryScreen(
    uiState: StartExcursionUiState,
    actions: ExcursionActions,
    themeMode: ThemeMode,
) {
    val mode = uiState.mode
    val isLoading = uiState.isLoading
    val errorMessage = uiState.errorMessage

    Box(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LodestarEmblem()
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Lodestar",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (mode == EntryMode.START) {
                    "Start an Excursion and share your code with friends."
                } else {
                    "Enter a 6-character code to join your friends' Excursion."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(28.dp))

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                ) {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = mode == EntryMode.START,
                            onClick = { actions.onSelectMode(EntryMode.START) },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                            enabled = !isLoading,
                        ) {
                            Text("Start")
                        }
                        SegmentedButton(
                            selected = mode == EntryMode.JOIN,
                            onClick = { actions.onSelectMode(EntryMode.JOIN) },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                            enabled = !isLoading,
                        ) {
                            Text("Join")
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    OutlinedTextField(
                        value = uiState.displayName,
                        onValueChange = actions.onDisplayNameChange,
                        label = { Text("Display name") },
                        singleLine = true,
                        enabled = !isLoading,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words,
                            imeAction = if (mode == EntryMode.START) ImeAction.Done else ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { if (uiState.canSubmit) actions.onSubmitClick() },
                        ),
                        shape = MaterialTheme.shapes.small,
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
                            textStyle = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                letterSpacing = 1.5.sp,
                            ),
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Characters,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = { if (uiState.canSubmit) actions.onSubmitClick() },
                            ),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    if (errorMessage != null) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = errorMessage,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    Button(
                        onClick = actions.onSubmitClick,
                        enabled = uiState.canSubmit,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp),
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Text(
                                text = if (mode == EntryMode.START) "Start Excursion" else "Join Excursion",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "No account · Ephemeral in-memory Positions",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        ThemeModeIconButton(
            themeMode = themeMode,
            onClick = actions.onCycleThemeMode,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 8.dp, end = 8.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActiveExcursionCodeScreen(
    excursion: ActiveExcursion,
    uiState: StartExcursionUiState,
    actions: ExcursionActions,
    themeMode: ThemeMode,
) {
    val connectionPhase = uiState.connectionPhase
    val isPaused = uiState.isPaused
    val isSelfHost = uiState.isSelfHost
    val targets = uiState.targets
    val focusedTarget = uiState.focusedTarget
    val participants = uiState.participants
    val errorMessage = uiState.errorMessage

    var showHostControls by rememberSaveable(excursion.excursionId) { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val haptics = LocalHapticFeedback.current
    val copiedMessage = stringResource(R.string.feedback_join_code_copied)
    val rotatedMessage = stringResource(R.string.feedback_join_code_rotated)
    val extendedMessage = stringResource(R.string.feedback_excursion_extended)

    val feedbackEvent = uiState.feedbackEvent
    LaunchedEffect(feedbackEvent?.id) {
        val event = feedbackEvent ?: return@LaunchedEffect
        val message = when (event.kind) {
            FeedbackKind.JOIN_CODE_COPIED -> copiedMessage
            FeedbackKind.JOIN_CODE_ROTATED -> rotatedMessage
            FeedbackKind.EXCURSION_EXTENDED -> extendedMessage
        }
        try {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            snackbarHostState.showSnackbar(
                message = message,
                duration = SnackbarDuration.Short,
            )
        } finally {
            actions.onConsumeFeedback(event.id)
        }
    }

    if (showHostControls && isSelfHost) {
        ModalBottomSheet(
            onDismissRequest = { showHostControls = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.host_controls_title),
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(modifier = Modifier.height(2.dp))
                OutlinedButton(
                    onClick = {
                        actions.onRotateCode()
                        showHostControls = false
                    },
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 50.dp),
                ) {
                    Text(stringResource(R.string.host_controls_rotate_code))
                }
                OutlinedButton(
                    onClick = {
                        actions.onExtendExcursion()
                        showHostControls = false
                    },
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 50.dp),
                ) {
                    Text(stringResource(R.string.host_controls_extend))
                }
                Button(
                    onClick = {
                        showHostControls = false
                        actions.onRequestEndExcursion()
                    },
                    shape = MaterialTheme.shapes.small,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 50.dp),
                ) {
                    Text(stringResource(R.string.host_controls_end))
                }
                TextButton(
                    onClick = { showHostControls = false },
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text(stringResource(R.string.host_controls_close))
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }

    if (uiState.isEndConfirmationVisible && isSelfHost) {
        AlertDialog(
            onDismissRequest = actions.onDismissEndExcursionConfirmation,
            title = { Text(stringResource(R.string.host_end_confirm_title)) },
            text = { Text(stringResource(R.string.host_end_confirm_body)) },
            confirmButton = {
                Button(
                    onClick = actions.onConfirmEndExcursion,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text(stringResource(R.string.host_end_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = actions.onDismissEndExcursionConfirmation) {
                    Text(stringResource(R.string.host_end_confirm_cancel))
                }
            },
        )
    }

    Scaffold(
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.navigationBarsPadding(),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Top Excursion header card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Join Code",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = excursion.formattedJoinCode,
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.5.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilledTonalIconButton(
                            onClick = { actions.onCopyCode(excursion.formattedJoinCode) },
                            modifier = Modifier.size(44.dp),
                        ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_copy),
                            contentDescription = stringResource(R.string.copy_join_code),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    FilledTonalIconButton(
                        onClick = { actions.onShareCode(excursion.formattedJoinCode) },
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_share),
                            contentDescription = stringResource(R.string.share_join_code),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    ThemeModeIconButton(
                        themeMode = themeMode,
                        onClick = actions.onCycleThemeMode,
                    )
                }
            }
        }

        if (connectionPhase == ConnectionPhase.RECONNECTING) {
            Spacer(modifier = Modifier.height(8.dp))
            StatusBanner(
                text = stringResource(R.string.connection_reconnecting_banner),
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
        if (errorMessage != null) {
            Spacer(modifier = Modifier.height(8.dp))
            StatusBanner(
                text = errorMessage,
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            )
        }

        if (isPaused) {
            Spacer(modifier = Modifier.height(24.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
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
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.sharing_paused_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Button(
                        onClick = actions.onTogglePause,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 50.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_play),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.sharing_paused_resume))
                    }
                }
            }
            Spacer(modifier = Modifier.weight(1f))
        } else {
            if (uiState.showCalibrationPrompt) {
                Spacer(modifier = Modifier.height(8.dp))
                StatusBanner(
                    text = stringResource(R.string.compass_calibration_hint),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
            CompassDial(
                deviceHeadingDeg = uiState.deviceHeadingDeg,
                targets = targets,
                focusedTarget = focusedTarget,
                onSelectTarget = actions.onSelectTarget,
            )
            Spacer(modifier = Modifier.height(14.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Targets",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "${targets.size} visible · ${participants.size} in Excursion",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(targets, key = { it.targetId }) { target ->
                    TargetRow(
                        target = target,
                        onClick = { actions.onSelectTarget(target.targetId) },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!isPaused) {
                OutlinedButton(
                    onClick = actions.onTogglePause,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 50.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_pause),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.sharing_pause_button),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (isSelfHost) {
                FilledTonalIconButton(
                    onClick = { showHostControls = true },
                    modifier = Modifier.size(50.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_tune),
                        contentDescription = stringResource(R.string.host_controls_button),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            FilledTonalButton(
                onClick = actions.onLeaveClick,
                shape = MaterialTheme.shapes.small,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 50.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_leave),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Leave",
                    maxLines = 1,
                )
            }
        }
    }
    }
}

@Composable
private fun StatusBanner(
    text: String,
    containerColor: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun TargetRow(
    target: ExcursionTarget,
    onClick: () -> Unit,
) {
    val containerColor = if (target.isFocused) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val borderColor = if (target.isFocused) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 62.dp)
            .alpha(if (target.isStale) 0.65f else 1f)
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TargetBearingMiniArrow(
                relativeBearingDeg = target.relativeBearingDeg,
                isFocused = target.isFocused,
                isStale = target.isStale,
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = target.displayName,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (target.isHost) {
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = "Host",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                val subtitle = buildString {
                    target.formattedElevationDelta()?.let(::append)
                    target.stalenessLabel?.let {
                        if (isNotEmpty()) append(" · ")
                        append(it)
                    }
                    if (isEmpty()) {
                        append(if (target.distanceMeters != null) "Live Position" else "Waiting for Position")
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = target.formattedDistance() ?: "—",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = if (target.isFocused) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
        }
    }
}

private val PreviewNoOpActions = ExcursionActions(
    onSelectMode = {},
    onDisplayNameChange = {},
    onJoinCodeChange = {},
    onSubmitClick = {},
    onTogglePause = {},
    onRotateCode = {},
    onExtendExcursion = {},
    onRequestEndExcursion = {},
    onDismissEndExcursionConfirmation = {},
    onConfirmEndExcursion = {},
    onLeaveClick = {},
    onSelectTarget = {},
    onCopyCode = {},
    onShareCode = {},
)

@Preview(name = "Entry Light", showBackground = true)
@Preview(name = "Entry Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun EntryScreenPreview() {
    LodestarTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            LodestarStartFlow(
                uiState = StartExcursionUiState(
                    mode = EntryMode.JOIN,
                    displayName = "Maya",
                    joinCodeInput = "K7M-9PX",
                ),
                actions = PreviewNoOpActions,
            )
        }
    }
}

@Preview(name = "Active Excursion Light", showBackground = true)
@Preview(name = "Active Excursion Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ActiveExcursionPreview() {
    val excursion = ActiveExcursion(
        excursionId = "exc-1",
        joinCode = "K7M9PX",
        formattedJoinCode = "K7M-9PX",
        participantId = "me",
        sessionToken = "tok",
        expiresAt = "2026-12-21T12:00:00Z",
    )
    LodestarTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            LodestarStartFlow(
                uiState = StartExcursionUiState(
                    excursionState = ExcursionState(
                        activeExcursion = excursion,
                        connectionPhase = ConnectionPhase.CONNECTED,
                        participants = listOf(
                            ParticipantView(participantId = "me", displayName = "Maya", isHost = true),
                            ParticipantView(participantId = "p2", displayName = "Alex", isHost = false),
                            ParticipantView(participantId = "p3", displayName = "Sam", isHost = false),
                        ),
                        selfPosition = GeoPoint(latDeg = 47.0, lngDeg = 8.0, altMeters = 500.0),
                        deviceHeadingDeg = 20.0,
                        positions = mapOf(
                            "p2" to PositionView(
                                targetId = "p2",
                                targetKind = TargetKind.PARTICIPANT,
                                lat = 47.003,
                                lng = 8.004,
                                altMeters = 528.0,
                                recordedAt = "2026-12-20T12:00:00Z",
                                serverReceivedAt = "2026-12-20T12:00:00Z",
                            ),
                            "p3" to PositionView(
                                targetId = "p3",
                                targetKind = TargetKind.PARTICIPANT,
                                lat = 46.992,
                                lng = 7.994,
                                altMeters = 486.0,
                                recordedAt = "2026-12-20T11:56:00Z",
                                serverReceivedAt = "2026-12-20T11:56:00Z",
                            ),
                        ),
                        nowEpochMs = 1_797_768_005_000L,
                    ),
                    focusedTargetId = "p2",
                ),
                actions = PreviewNoOpActions,
            )
        }
    }
}
