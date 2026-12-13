package build.amphora.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.amphora.ui.theme.Amphora

/**
 * Whether a focus indicator should be drawn for [interaction]: it reports focus and the player
 * is driving with keys or a controller. Focus may exist in touch mode (a sheet's first row, a
 * restored field, a programmatic `requestFocus`), but it is never shown there. Every focus ring,
 * border and lift in `:ui` reads this, so the rule lives in one place.
 */
@Composable
public fun rememberFocusVisible(interaction: InteractionSource): State<Boolean> {
    val focused = interaction.collectIsFocusedAsState()
    val inputMode = LocalInputModeManager.current
    return remember(focused, inputMode) {
        derivedStateOf { focusVisible(focused.value, touchMode = inputMode.inputMode == InputMode.Touch) }
    }
}

/** The rule behind [rememberFocusVisible]: focus shows only outside touch mode. */
internal fun focusVisible(focused: Boolean, touchMode: Boolean): Boolean = focused && !touchMode

/**
 * Amphora's keyboard and gamepad focus indicator: an accent ring that traces [shape] while
 * [interactionSource] shows focus ([rememberFocusVisible]: never in touch mode). [outset] pushes
 * the ring outside the bounds (with a gap) for artwork cards, so it never covers the cover; 0
 * draws it as an inner border for controls. A 1dp canvas-dark halo on both sides keeps the ring
 * legible over warm, accent-coloured art.
 */
public fun Modifier.focusRing(
    interactionSource: InteractionSource,
    shape: Shape,
    color: Color = Color.Unspecified,
    width: Dp = 2.dp,
    outset: Dp = 0.dp,
): Modifier = composed {
    val visible by rememberFocusVisible(interactionSource)
    val ringColor = if (color == Color.Unspecified) Amphora.colors.accent else color
    val haloColor = Amphora.colors.canvas
    val animatorScale = rememberAnimatorScale()
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(scaledMs(120, animatorScale).toInt()),
        label = "focusRing",
    )
    drawWithContent {
        drawContent()
        if (alpha <= 0f) return@drawWithContent
        val stroke = width.toPx()
        val grow = outset.toPx()
        val inset = if (grow > 0f) -(grow + stroke / 2f) else stroke / 2f
        val ringSize = Size(size.width - inset * 2f, size.height - inset * 2f)
        if (ringSize.width <= 0f || ringSize.height <= 0f) return@drawWithContent
        translate(inset, inset) {
            val outline = shape.createOutline(ringSize, layoutDirection, this)
            drawOutline(outline, haloColor.copy(alpha = 0.85f * alpha), style = Stroke(stroke + 2.dp.toPx()))
            drawOutline(outline, ringColor.copy(alpha = ringColor.alpha * alpha), style = Stroke(stroke))
        }
    }
}
