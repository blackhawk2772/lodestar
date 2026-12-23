package dev.lodestar.wear

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Lightweight focus-locked compass arrow rendered on Compose Canvas for Wear OS.
 * Supports low-power Ambient Mode (monochrome outline, minimal overdraw, zero animation).
 */
@Composable
fun WearCompassDial(
    relativeBearingDeg: Double?,
    isStale: Boolean,
    isAmbient: Boolean,
    arrowColor: Color,
    ringColor: Color,
    staleColor: Color,
    contentDescriptionText: String,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier.semantics {
            contentDescription = contentDescriptionText
        },
    ) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = (minOf(size.width, size.height) / 2f) - 4.dp.toPx()

        drawCircle(
            color = if (isAmbient) Color.DarkGray else ringColor,
            radius = radius,
            center = center,
            style = Stroke(width = if (isAmbient) 1.5.dp.toPx() else 2.dp.toPx()),
        )

        if (relativeBearingDeg == null) return@Canvas

        val strokeColor = when {
            isAmbient -> Color.White
            isStale -> staleColor
            else -> arrowColor
        }

        val arrowLength = radius * 0.72f
        val wingWidth = radius * 0.30f
        val arrowPath = Path().apply {
            moveTo(center.x, center.y - arrowLength)
            lineTo(center.x + wingWidth, center.y + arrowLength * 0.45f)
            lineTo(center.x, center.y + arrowLength * 0.16f)
            lineTo(center.x - wingWidth, center.y + arrowLength * 0.45f)
            close()
        }

        rotate(degrees = relativeBearingDeg.toFloat(), pivot = center) {
            if (isAmbient) {
                drawPath(
                    path = arrowPath,
                    color = strokeColor,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                )
            } else {
                drawPath(
                    path = arrowPath,
                    color = strokeColor,
                )
            }
        }
    }
}
