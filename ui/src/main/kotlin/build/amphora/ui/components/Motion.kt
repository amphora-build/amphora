package build.amphora.ui.components

import android.provider.Settings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * The system animator duration scale (Developer options, or "Remove animations"
 * in accessibility). 0 means the user turned motion off: transitions should jump
 * to their end state, and hand-written delays should scale with it.
 */
@Composable
public fun rememberAnimatorScale(): Float {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }
}

/** [ms] scaled by the animator duration scale. */
public fun scaledMs(ms: Int, scale: Float): Long = (ms * scale).toLong().coerceAtLeast(0L)

/**
 * Tactile card click with subtle press-down scale and no Material ripple, respecting the system
 * animator scale. Used by game and catalog cards so press physics stay uniform across screens.
 * Keyboard / gamepad focus lifts the card slightly and traces an accent ring around [focusShape]
 * (outset from the artwork, so it never hides the cover); null uses `MaterialTheme.shapes.large`.
 */
public fun Modifier.pressScale(
    onClick: () -> Unit,
    enabled: Boolean = true,
    pressedScale: Float = 0.98f,
    onClickLabel: String? = null,
    role: Role? = null,
    focusShape: Shape? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
): Modifier = composed {
    val animatorScale = rememberAnimatorScale()
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val motion = enabled && animatorScale > 0f
    val target =
        when {
            pressed && motion -> pressedScale
            focused && motion -> FOCUS_LIFT
            else -> 1f
        }
    val scale by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(scaledMs(if (pressed) 90 else 160, animatorScale).toInt()),
        label = "pressScale",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .focusRing(interaction, focusShape ?: MaterialTheme.shapes.large, outset = 3.dp)
        .combinedClickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            onClickLabel = onClickLabel,
            role = role,
            onLongClickLabel = onLongClickLabel,
            onLongClick = onLongClick?.let { long -> { AmphoraHaptics.confirm(view).also { long() } } },
            onClick = onClick,
        )
}

private const val FOCUS_LIFT = 1.03f
