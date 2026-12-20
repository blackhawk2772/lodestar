package dev.lodestar.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
    val ringColor = MaterialTheme.colorScheme.outlineVariant
    val northColor = MaterialTheme.colorScheme.error
    val targetPipColor = MaterialTheme.colorScheme.secondary
    val focusedColor = MaterialTheme.colorScheme.primary
    val arrowColor = MaterialTheme.colorScheme.primary

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.72f)
                .aspectRatio(1f),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(targets) {
                        detectTapGestures { tapOffset ->
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val radius = minOf(size.width, size.height) / 2f - 16.dp.toPx()
                            val hitThresholdPx = 28.dp.toPx()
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
                val radius = size.minDimension / 2f - 16.dp.toPx()
                val center = Offset(size.width / 2f, size.height / 2f)

                // Outer bezel ring
                drawCircle(
                    color = ringColor,
                    radius = radius,
                    center = center,
                    style = Stroke(width = 3.dp.toPx()),
                )

                // North marker rotated relative to device heading
                drawCircle(
                    color = northColor,
                    radius = 6.dp.toPx(),
                    center = bezelPoint(center, radius, -deviceHeadingDeg),
                )

                // Target pips around bezel (dimmed when stale)
                for (target in targets) {
                    val relBearing = target.relativeBearingDeg ?: continue
                    val baseColor = if (target.isFocused) focusedColor else targetPipColor
                    val pipColor = if (target.isStale) baseColor.copy(alpha = 0.38f) else baseColor
                    drawCircle(
                        color = pipColor,
                        radius = if (target.isFocused) 9.dp.toPx() else 6.dp.toPx(),
                        center = bezelPoint(center, radius, relBearing),
                    )
                }

                // Large directional arrow when a Target is focus-locked with a known bearing
                val focusedBearing = focusedTarget?.relativeBearingDeg
                if (focusedBearing != null) {
                    val effectiveArrowColor = if (focusedTarget.isStale) {
                        arrowColor.copy(alpha = 0.45f)
                    } else {
                        arrowColor
                    }
                    rotate(degrees = focusedBearing.toFloat(), pivot = center) {
                        val arrowTop = center.y - radius * 0.58f
                        val arrowBottom = center.y + radius * 0.32f
                        val wingSpan = radius * 0.22f
                        val path = Path().apply {
                            moveTo(center.x, arrowTop)
                            lineTo(center.x + wingSpan, arrowBottom)
                            lineTo(center.x, center.y + radius * 0.14f)
                            lineTo(center.x - wingSpan, arrowBottom)
                            close()
                        }
                        drawPath(path = path, color = effectiveArrowColor)
                        drawLine(
                            color = effectiveArrowColor,
                            start = Offset(center.x, arrowTop),
                            end = Offset(center.x, center.y + radius * 0.14f),
                            strokeWidth = 3.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                }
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
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = focusedTarget.displayName,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = focusedTarget.formattedSummary(waitingLabel = "Locating…"),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = if (focusedTarget.isStale) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.primary
                },
            )
        }
    }
}
