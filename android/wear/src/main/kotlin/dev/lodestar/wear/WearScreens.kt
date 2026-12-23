package dev.lodestar.wear

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import dev.lodestar.shared.ConnectionPhase

private object WearPalette {
    val Background = Color.Black
    val Surface = Color(0xFF1A1F24)
    val Primary = Color(0xFF38BDF8)
    val Stale = Color(0xFFFBBF24)
    val Error = Color(0xFFF87171)
    val Muted = Color(0xFF94A3B8)
    val Ring = Color(0xFF334155)
    val Destructive = Color(0xFF7F1D1D)
}

@Composable
fun WearLodestarApp(
    uiState: WearUiState,
    onDisplayNameChange: (String) -> Unit,
    onJoinCodeChange: (String) -> Unit,
    onJoinClick: () -> Unit,
    onCreateClick: () -> Unit,
    onNavigateToScreen: (WearScreen) -> Unit,
    onSelectTarget: (String) -> Unit,
    onTogglePause: () -> Unit,
    onLeaveClick: () -> Unit,
) {
    MaterialTheme(
        colors = MaterialTheme.colors.copy(
            background = WearPalette.Background,
            surface = WearPalette.Surface,
            primary = WearPalette.Primary,
            error = WearPalette.Error,
        ),
    ) {
        if (uiState.activeExcursion == null) {
            WearOnboardingScreen(
                uiState = uiState,
                onDisplayNameChange = onDisplayNameChange,
                onJoinCodeChange = onJoinCodeChange,
                onJoinClick = onJoinClick,
                onCreateClick = onCreateClick,
            )
        } else if (uiState.isAmbient) {
            WearCompassScreen(
                uiState = uiState,
                onOpenParticipants = { onNavigateToScreen(WearScreen.PARTICIPANTS) },
                onResumeClick = onTogglePause,
            )
        } else {
            when (uiState.currentScreen) {
                WearScreen.COMPASS -> WearCompassScreen(
                    uiState = uiState,
                    onOpenParticipants = { onNavigateToScreen(WearScreen.PARTICIPANTS) },
                    onResumeClick = onTogglePause,
                )
                WearScreen.PARTICIPANTS -> WearParticipantListScreen(
                    uiState = uiState,
                    onSelectTarget = onSelectTarget,
                    onTogglePause = onTogglePause,
                    onLeaveClick = onLeaveClick,
                    onBackToCompass = { onNavigateToScreen(WearScreen.COMPASS) },
                )
            }
        }
    }
}

@Composable
private fun WearOnboardingScreen(
    uiState: WearUiState,
    onDisplayNameChange: (String) -> Unit,
    onJoinCodeChange: (String) -> Unit,
    onJoinClick: () -> Unit,
    onCreateClick: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) },
        modifier = Modifier
            .fillMaxSize()
            .background(WearPalette.Background),
    ) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item {
                Text(
                    text = stringResource(R.string.onboarding_title),
                    style = MaterialTheme.typography.title3,
                    color = WearPalette.Primary,
                    textAlign = TextAlign.Center,
                )
            }

            uiState.errorMessage?.let { errorText ->
                item {
                    Text(
                        text = errorText,
                        color = WearPalette.Error,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
            }

            item {
                WearInputBox(
                    value = uiState.displayName,
                    placeholder = stringResource(R.string.onboarding_display_name_hint),
                    onValueChange = onDisplayNameChange,
                    uppercase = false,
                )
            }

            item {
                WearInputBox(
                    value = uiState.joinCodeInput,
                    placeholder = stringResource(R.string.onboarding_join_code_hint),
                    onValueChange = onJoinCodeChange,
                    uppercase = true,
                    monospace = true,
                )
            }

            item {
                Chip(
                    onClick = onJoinClick,
                    enabled = uiState.canJoin,
                    label = {
                        Text(
                            text = if (uiState.isLoading) {
                                stringResource(R.string.onboarding_status_working)
                            } else {
                                stringResource(R.string.onboarding_action_join)
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = ChipDefaults.primaryChipColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            item {
                Chip(
                    onClick = onCreateClick,
                    enabled = uiState.canCreate,
                    label = {
                        Text(
                            text = stringResource(R.string.onboarding_action_create),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun WearCompassScreen(
    uiState: WearUiState,
    onOpenParticipants: () -> Unit,
    onResumeClick: () -> Unit,
) {
    val focused = uiState.focusedTarget
    Scaffold(
        timeText = { if (!uiState.isAmbient) TimeText() },
        modifier = Modifier
            .fillMaxSize()
            .background(WearPalette.Background),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (uiState.isPaused) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = if (uiState.isAmbient) {
                            stringResource(R.string.compass_ambient_paused)
                        } else {
                            stringResource(R.string.compass_paused_title)
                        },
                        color = if (uiState.isAmbient) Color.White else WearPalette.Stale,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                    )
                    if (!uiState.isAmbient) {
                        Text(
                            text = stringResource(R.string.compass_paused_subtitle),
                            color = WearPalette.Muted,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Chip(
                            onClick = onResumeClick,
                            label = {
                                Text(
                                    text = stringResource(R.string.compass_action_resume),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            colors = ChipDefaults.primaryChipColors(),
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Chip(
                            onClick = onOpenParticipants,
                            label = {
                                Text(
                                    text = stringResource(R.string.compass_action_participants),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            colors = ChipDefaults.secondaryChipColors(),
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    if (focused == null) {
                        Text(
                            text = stringResource(
                                if (uiState.selfPosition == null) {
                                    R.string.compass_waiting_gps
                                } else {
                                    R.string.compass_waiting_targets
                                },
                            ),
                            color = if (uiState.isAmbient) Color.White else WearPalette.Muted,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                        )
                    } else {
                        WearCompassDial(
                            relativeBearingDeg = focused.relativeBearingDeg,
                            isStale = focused.isStale,
                            isAmbient = uiState.isAmbient,
                            arrowColor = WearPalette.Primary,
                            ringColor = WearPalette.Ring,
                            staleColor = WearPalette.Stale,
                            contentDescriptionText = stringResource(
                                R.string.cd_compass_arrow,
                                focused.displayName,
                            ),
                            modifier = Modifier.size(if (uiState.isAmbient) 84.dp else 76.dp),
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = focused.displayName,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val distance = focused.formattedDistance()
                        val elev = focused.formattedElevationDelta()
                        if (distance != null) {
                            Text(
                                text = if (!uiState.isAmbient && elev != null) {
                                    "$distance · $elev"
                                } else {
                                    distance
                                },
                                color = when {
                                    uiState.isAmbient -> Color.LightGray
                                    focused.isStale -> WearPalette.Stale
                                    else -> WearPalette.Primary
                                },
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        } else if (!uiState.isAmbient) {
                            Text(
                                text = stringResource(R.string.compass_waiting_position),
                                color = WearPalette.Muted,
                                fontSize = 12.sp,
                            )
                        }
                        focused.stalenessLabel?.let { label ->
                            Text(
                                text = label,
                                color = if (uiState.isAmbient) Color.LightGray else WearPalette.Stale,
                                fontSize = 12.sp,
                            )
                        }
                    }

                    if (!uiState.isAmbient && uiState.connectionPhase == ConnectionPhase.RECONNECTING) {
                        Text(
                            text = stringResource(R.string.compass_reconnecting),
                            color = WearPalette.Stale,
                            fontSize = 12.sp,
                        )
                    }
                    if (uiState.showCalibrationPrompt) {
                        Text(
                            text = stringResource(R.string.compass_calibration_hint),
                            color = WearPalette.Stale,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                        )
                    }
                    if (!uiState.isAmbient) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Chip(
                            onClick = onOpenParticipants,
                            label = {
                                Text(
                                    text = stringResource(R.string.compass_action_participants),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            colors = ChipDefaults.secondaryChipColors(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WearParticipantListScreen(
    uiState: WearUiState,
    onSelectTarget: (String) -> Unit,
    onTogglePause: () -> Unit,
    onLeaveClick: () -> Unit,
    onBackToCompass: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) },
        modifier = Modifier
            .fillMaxSize()
            .background(WearPalette.Background),
    ) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item {
                Text(
                    text = stringResource(R.string.participants_title),
                    style = MaterialTheme.typography.title3,
                    color = Color.White,
                )
            }

            if (uiState.showReadOnlyJoinCode) {
                item {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(WearPalette.Surface)
                            .padding(vertical = 6.dp, horizontal = 8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.participants_join_code_label),
                            color = WearPalette.Muted,
                            fontSize = 12.sp,
                        )
                        Text(
                            text = uiState.activeExcursion?.formattedJoinCode.orEmpty(),
                            color = WearPalette.Primary,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                        )
                    }
                }
            }

            if (uiState.isPaused) {
                item {
                    Text(
                        text = stringResource(R.string.participants_paused_note),
                        color = WearPalette.Stale,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                }
            } else if (uiState.targets.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.participants_empty),
                        color = WearPalette.Muted,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                }
            } else {
                items(
                    items = uiState.targets,
                    key = { it.targetId },
                ) { target ->
                    val metaParts = buildList {
                        target.formattedDistance()?.let(::add)
                        target.stalenessLabel?.let(::add)
                        if (target.isHost) add(stringResource(R.string.participants_host_badge))
                        if (target.isFocused) add(stringResource(R.string.participants_focused_badge))
                    }
                    Chip(
                        onClick = { onSelectTarget(target.targetId) },
                        label = {
                            Text(
                                text = target.displayName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        secondaryLabel = if (metaParts.isNotEmpty()) {
                            {
                                Text(
                                    text = metaParts.joinToString(" · "),
                                    color = if (target.isStale) WearPalette.Stale else WearPalette.Muted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            null
                        },
                        colors = if (target.isFocused) {
                            ChipDefaults.primaryChipColors()
                        } else {
                            ChipDefaults.secondaryChipColors()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            item {
                Chip(
                    onClick = onTogglePause,
                    label = {
                        Text(
                            text = stringResource(
                                if (uiState.isPaused) {
                                    R.string.participants_action_resume
                                } else {
                                    R.string.participants_action_pause
                                },
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            item {
                Chip(
                    onClick = onLeaveClick,
                    label = {
                        Text(
                            text = stringResource(R.string.participants_action_leave),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = ChipDefaults.chipColors(
                        backgroundColor = WearPalette.Destructive,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            item {
                Chip(
                    onClick = onBackToCompass,
                    label = {
                        Text(
                            text = stringResource(R.string.participants_action_back),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun WearInputBox(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    uppercase: Boolean,
    monospace: Boolean = false,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(WearPalette.Surface)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                color = WearPalette.Muted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(
                color = Color.White,
                fontSize = 13.sp,
                fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            ),
            cursorBrush = SolidColor(WearPalette.Primary),
            keyboardOptions = KeyboardOptions(
                capitalization = if (uppercase) {
                    KeyboardCapitalization.Characters
                } else {
                    KeyboardCapitalization.Words
                },
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
