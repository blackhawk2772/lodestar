package dev.lodestar.app

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lodestar.app.ui.theme.LodestarTheme
import dev.lodestar.shared.Geospatial
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private fun bezelPoint(center: Offset, radius: Float, bearingDeg: Double): Offset {
    val angleRad = (bearingDeg - 90.0) * PI / 180.0
    return Offset(
        x = center.x + (radius * cos(angleRad)).toFloat(),
        y = center.y + (radius * sin(angleRad)).toFloat(),
    )
}

@Composable
fun CompassDial(
    deviceHeadingDeg: Double,
    targets: List<CompassTarget>,
    focusedTarget: CompassTarget?,
    onSelectTarget: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val dialFaceColor = MaterialTheme.colorScheme.surfaceContainerLow
    val outerRingColor = MaterialTheme.colorScheme.outlineVariant
    val innerRingColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val tickMajorColor = MaterialTheme.colorScheme.onSurfaceVariant
    val tickMinorColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f)
    val northColor = MaterialTheme.colorScheme.error
    val cardinalColor = MaterialTheme.colorScheme.onSurfaceVariant
    val targetPipColor = MaterialTheme.colorScheme.secondary
    val focusedColor = MaterialTheme.colorScheme.primary
    val arrowPrimary = MaterialTheme.colorScheme.primary
    val arrowShade = MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
    val lubberColor = MaterialTheme.colorScheme.onSurface
    val pivotOuterColor = MaterialTheme.colorScheme.surfaceContainerLow
    val pivotInnerColor = MaterialTheme.colorScheme.onSurfaceVariant
    val textMeasurer = rememberTextMeasurer()

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.76f)
                .aspectRatio(1f),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(targets) {
                        detectTapGestures { tapOffset ->
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val radius = minOf(size.width, size.height) / 2f - 22.dp.toPx()
                            val hitThresholdPx = 30.dp.toPx()
                            val tapped = targets
                                .mapNotNull { target ->
                                    val rel = target.relativeBearingDeg ?: return@mapNotNull null
                                    val pip = bezelPoint(center, radius, rel)
                                    val dist = hypot(
                                        (tapOffset.x - pip.x).toDouble(),
                                        (tapOffset.y - pip.y).toDouble(),
                                    )
                                    if (dist <= hitThresholdPx) target to dist else null
                                }
                                .minByOrNull { it.second }
                                ?.first
                            if (tapped != null) {
                                onSelectTarget(tapped.targetId)
                            }
                        }
                    },
            ) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val outerRadius = size.minDimension / 2f - 22.dp.toPx()
                val innerRadius = outerRadius * 0.62f
                val labelRadius = outerRadius - 22.dp.toPx()

                // Dial face background
                drawCircle(
                    color = dialFaceColor,
                    radius = outerRadius + 8.dp.toPx(),
                    center = center,
                )

                // Outer bezel ring
                drawCircle(
                    color = outerRingColor,
                    radius = outerRadius + 8.dp.toPx(),
                    center = center,
                    style = Stroke(width = 1.5.dp.toPx()),
                )

                // Pip track ring
                drawCircle(
                    color = innerRingColor,
                    radius = outerRadius,
                    center = center,
                    style = Stroke(width = 1.dp.toPx()),
                )

                // Subtle inner range ring
                drawCircle(
                    color = innerRingColor,
                    radius = innerRadius,
                    center = center,
                    style = Stroke(width = 1.dp.toPx()),
                )

                // Rotating degree ticks
                for (deg in 0 until 360 step 10) {
                    val isCardinal = deg % 90 == 0
                    val isMajor = deg % 30 == 0
                    val tickLength = when {
                        isCardinal -> 10.dp.toPx()
                        isMajor -> 7.dp.toPx()
                        else -> 4.dp.toPx()
                    }
                    val tickWidth = when {
                        isCardinal -> 2.2.dp.toPx()
                        isMajor -> 1.5.dp.toPx()
                        else -> 1.dp.toPx()
                    }
                    val color = when {
                        deg == 0 -> northColor
                        isMajor -> tickMajorColor
                        else -> tickMinorColor
                    }
                    val worldDeg = deg.toDouble() - deviceHeadingDeg
                    val start = bezelPoint(center, outerRadius - 1.dp.toPx(), worldDeg)
                    val end = bezelPoint(center, outerRadius - tickLength, worldDeg)
                    drawLine(
                        color = color,
                        start = start,
                        end = end,
                        strokeWidth = tickWidth,
                        cap = StrokeCap.Round,
                    )
                }

                // Cardinal labels (N / E / S / W)
                val cardinals = listOf(
                    0.0 to "N",
                    90.0 to "E",
                    180.0 to "S",
                    270.0 to "W",
                )
                for ((deg, label) in cardinals) {
                    val isNorth = deg == 0.0
                    val style = TextStyle(
                        fontSize = if (isNorth) 13.sp else 11.sp,
                        fontWeight = if (isNorth) FontWeight.Bold else FontWeight.SemiBold,
                        color = if (isNorth) northColor else cardinalColor,
                    )
                    val layout = textMeasurer.measure(label, style)
                    val pos = bezelPoint(center, labelRadius, deg - deviceHeadingDeg)
                    drawText(
                        textLayoutResult = layout,
                        topLeft = Offset(
                            x = pos.x - layout.size.width / 2f,
                            y = pos.y - layout.size.height / 2f,
                        ),
                    )
                }

                // Fixed top lubber line showing phone forward heading
                val lubberPath = Path().apply {
                    val tipY = center.y - outerRadius - 8.dp.toPx()
                    moveTo(center.x, tipY - 1.dp.toPx())
                    lineTo(center.x - 5.dp.toPx(), tipY - 9.dp.toPx())
                    lineTo(center.x + 5.dp.toPx(), tipY - 9.dp.toPx())
                    close()
                }
                drawPath(path = lubberPath, color = lubberColor)

                // Target pips around bezel (halo on focused, dimmed when stale)
                for (target in targets) {
                    val relBearing = target.relativeBearingDeg ?: continue
                    val pipCenter = bezelPoint(center, outerRadius, relBearing)
                    val baseColor = if (target.isFocused) focusedColor else targetPipColor
                    val alpha = if (target.isStale) 0.38f else 1f
                    if (target.isFocused) {
                        drawCircle(
                            color = baseColor.copy(alpha = 0.22f * alpha),
                            radius = 13.dp.toPx(),
                            center = pipCenter,
                        )
                    }
                    drawCircle(
                        color = baseColor.copy(alpha = alpha),
                        radius = if (target.isFocused) 7.dp.toPx() else 5.5.dp.toPx(),
                        center = pipCenter,
                    )
                    drawCircle(
                        color = pivotOuterColor,
                        radius = if (target.isFocused) 2.5.dp.toPx() else 1.8.dp.toPx(),
                        center = pipCenter,
                    )
                }

                // Precision two-tone directional needle for focused Target
                val focusedBearing = focusedTarget?.relativeBearingDeg
                if (focusedBearing != null) {
                    val staleAlpha = if (focusedTarget.isStale) 0.42f else 1f
                    rotate(degrees = focusedBearing.toFloat(), pivot = center) {
                        val arrowTop = center.y - innerRadius * 0.88f
                        val arrowBottom = center.y + innerRadius * 0.48f
                        val notchY = center.y + innerRadius * 0.20f
                        val wingSpan = innerRadius * 0.36f

                        val leftWing = Path().apply {
                            moveTo(center.x, arrowTop)
                            lineTo(center.x, notchY)
                            lineTo(center.x - wingSpan, arrowBottom)
                            close()
                        }
                        val rightWing = Path().apply {
                            moveTo(center.x, arrowTop)
                            lineTo(center.x + wingSpan, arrowBottom)
                            lineTo(center.x, notchY)
                            close()
                        }
                        drawPath(path = leftWing, color = arrowPrimary.copy(alpha = staleAlpha))
                        drawPath(path = rightWing, color = arrowShade.copy(alpha = staleAlpha))
                    }
                }

                // Center pivot
                drawCircle(
                    color = pivotOuterColor,
                    radius = 5.dp.toPx(),
                    center = center,
                )
                drawCircle(
                    color = if (focusedBearing != null && focusedTarget.isStale.not()) {
                        arrowPrimary
                    } else {
                        pivotInnerColor
                    },
                    radius = 2.5.dp.toPx(),
                    center = center,
                )
            }

            if (focusedTarget == null) {
                Text(
                    text = if (targets.isEmpty()) "No Targets yet" else "Tap a Target",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

        if (focusedTarget != null) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = focusedTarget.displayName,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val distanceText = focusedTarget.distanceMeters?.let(Geospatial::formatDistance) ?: "Locating…"
                Text(
                    text = distanceText,
                    style = MaterialTheme.typography.headlineMedium,
                    color = if (focusedTarget.isStale) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
                focusedTarget.elevationDeltaMeters?.let { elev ->
                    MetricPill(
                        text = Geospatial.formatElevationDelta(elev),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                focusedTarget.stalenessLabel?.let { label ->
                    MetricPill(
                        text = label,
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
fun TargetBearingMiniArrow(
    relativeBearingDeg: Double?,
    isFocused: Boolean,
    isStale: Boolean,
    modifier: Modifier = Modifier,
) {
    val containerColor = when {
        isFocused -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val arrowColor = when {
        isFocused -> MaterialTheme.colorScheme.onPrimary
        isStale -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        else -> MaterialTheme.colorScheme.secondary
    }
    Box(
        modifier = modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        if (relativeBearingDeg != null) {
            Canvas(modifier = Modifier.size(18.dp)) {
                val center = Offset(size.width / 2f, size.height / 2f)
                rotate(degrees = relativeBearingDeg.toFloat(), pivot = center) {
                    val path = Path().apply {
                        moveTo(center.x, 0f)
                        lineTo(size.width * 0.85f, size.height)
                        lineTo(center.x, size.height * 0.72f)
                        lineTo(size.width * 0.15f, size.height)
                        close()
                    }
                    drawPath(path = path, color = arrowColor)
                }
            }
        } else {
            Canvas(modifier = Modifier.size(8.dp)) {
                drawCircle(color = arrowColor.copy(alpha = 0.5f))
            }
        }
    }
}

@Preview(name = "Compass Dial Light", showBackground = true)
@Preview(
    name = "Compass Dial Dark",
    showBackground = true,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun CompassDialPreview() {
    LodestarTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            val targets = listOf(
                CompassTarget(
                    targetId = "1",
                    displayName = "Alex",
                    isHost = true,
                    relativeBearingDeg = 35.0,
                    distanceMeters = 420.0,
                    elevationDeltaMeters = 28.0,
                    isFocused = true,
                    isStale = false,
                    stalenessLabel = null,
                ),
                CompassTarget(
                    targetId = "2",
                    displayName = "Sam",
                    isHost = false,
                    relativeBearingDeg = 195.0,
                    distanceMeters = 1280.0,
                    elevationDeltaMeters = -14.0,
                    isFocused = false,
                    isStale = true,
                    stalenessLabel = "4m ago",
                ),
            )
            CompassDial(
                deviceHeadingDeg = 20.0,
                targets = targets,
                focusedTarget = targets.first(),
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}
