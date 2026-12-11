package app.absentmotion.ui.editor.selection

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Clean, minimal InShot-inspired rectangular Selection Frame rendered around the selected
 * Canvas Object's actual transformed boundaries.
 *
 * - Draws a crisp thin rectangular outline with contrast backing so it remains visible
 *   across bright, dark, and patterned video/canvas backgrounds.
 * - Aligns accurately across position, uniform zoom, and 360° rotation.
 * - Introduces NO edge handles, stretch bars, text-alignment handles, or extra transform knobs.
 * - Preserves independent touch areas for any provided [cornerControls].
 */
@Composable
fun SelectionFrame(
    quad: SelectionQuad?,
    modifier: Modifier = Modifier,
    outlineColor: Color = Color.White,
    contrastColor: Color = Color.Black.copy(alpha = 0.45f),
    cornerControls: List<SelectionCornerControl> = emptyList(),
    cornerControlContent: @Composable (SelectionCornerControl) -> Unit = {},
) {
    if (quad == null) return
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds().testTag("selection_frame")) {
        val path = remember(quad) {
            Path().apply {
                moveTo(quad.topLeft.x, quad.topLeft.y)
                lineTo(quad.topRight.x, quad.topRight.y)
                lineTo(quad.bottomRight.x, quad.bottomRight.y)
                lineTo(quad.bottomLeft.x, quad.bottomLeft.y)
                close()
            }
        }
        Canvas(Modifier.fillMaxSize().testTag("selection_frame_outline")) {
            val strokePx = 1.35.dp.toPx()
            val contrastPx = 2.6.dp.toPx()
            drawPath(
                path = path,
                color = contrastColor,
                style = Stroke(width = contrastPx, join = StrokeJoin.Round),
            )
            drawPath(
                path = path,
                color = outlineColor,
                style = Stroke(width = strokePx, join = StrokeJoin.Round),
            )
        }
        if (cornerControls.isNotEmpty()) {
            val corners = quad.corners
            val density = LocalDensity.current
            val minTargetPx = with(density) { 48.dp.toPx() }
            for (control in cornerControls) {
                val anchor = corners.getOrNull(control.cornerIndex) ?: continue
                val hitSizePx = maxOf(minTargetPx, control.touchRadiusPx * 2f)
                val hitSizeDp = with(density) { hitSizePx.toDp() }
                val halfPx = (hitSizePx / 2f).roundToInt()
                val interaction = remember(control.id) { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .offset { IntOffset(anchor.x.roundToInt() - halfPx, anchor.y.roundToInt() - halfPx) }
                        .size(hitSizeDp)
                        .testTag("selection_corner_${control.id}")
                        .semantics { contentDescription = control.contentDescription }
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Button,
                            onClick = control.onClick,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    cornerControlContent(control)
                }
            }
        }
    }
}
