package build.amphora.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

public enum class ButtonKind {
    /** The one thing the screen is for. Accent fill. */
    Primary,

    /** Alternatives next to a primary. Raised surface with a hairline. */
    Secondary,

    /** Low-emphasis actions inside panels. Text only. */
    Ghost,

    /** Destructive. Tinted, never filled: the user should read it, not hit it by habit. */
    Danger,
}

public enum class ButtonSize { Large, Regular, Compact }

/**
 * Amphora's button. One component with a [kind] instead of four lookalikes,
 * so emphasis is a parameter that reviews can see.
 *
 * A positive [badge] draws a count pill after the label; [badgeDescription] is what
 * accessibility services announce for it (defaults to the bare number). [trailingIcon] draws
 * after the label, for disclosure affordances such as a dropdown chevron.
 */
@Composable
public fun AmphoraButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Secondary,
    size: ButtonSize = ButtonSize.Regular,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    badge: Int = 0,
    badgeDescription: String? = null,
    trailingIcon: ImageVector? = null,
) {
    val colors = build.amphora.ui.theme.Amphora.colors
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) 0.97f else 1f, label = "press")

    val (container, content, outline) =
        when (kind) {
            ButtonKind.Primary -> Triple(colors.accent, colors.onAccent, Color.Transparent)
            ButtonKind.Secondary -> Triple(colors.surfaceRaised, colors.text, colors.hairlineStrong)
            ButtonKind.Ghost -> Triple(Color.Transparent, colors.textMuted, Color.Transparent)
            ButtonKind.Danger -> Triple(
                colors.danger.copy(alpha = 0.10f),
                colors.danger,
                colors.danger.copy(alpha = 0.28f),
            )
        }
    val bg by animateColorAsState(if (enabled) container else colors.surfaceRaised.copy(alpha = 0.5f), label = "bg")
    val fg by animateColorAsState(if (enabled) content else colors.textFaint, label = "fg")
    val shape = MaterialTheme.shapes.medium
    val padding =
        when (size) {
            ButtonSize.Large -> PaddingValues(horizontal = 24.dp, vertical = 14.dp)
            ButtonSize.Regular -> PaddingValues(horizontal = 18.dp, vertical = 11.dp)
            ButtonSize.Compact -> PaddingValues(horizontal = 12.dp, vertical = 7.dp)
        }
    val minHeight =
        when (size) {
            ButtonSize.Large -> 54.dp
            ButtonSize.Regular -> 44.dp
            ButtonSize.Compact -> 36.dp
        }
    val iconSize =
        when (size) {
            ButtonSize.Large -> 22.dp
            ButtonSize.Regular -> 18.dp
            ButtonSize.Compact -> 16.dp
        }
    val textStyle =
        when (size) {
            ButtonSize.Large -> MaterialTheme.typography.titleMedium
            ButtonSize.Regular -> MaterialTheme.typography.labelLarge
            ButtonSize.Compact -> MaterialTheme.typography.labelMedium
        }

    val focusBorderColor =
        when {
            !enabled -> Color.Transparent
            focused && kind == ButtonKind.Primary -> colors.text
            focused -> colors.accent
            else -> outline
        }
    val borderWidth = if (focused && enabled) 2.dp else 1.dp

    Row(
        modifier =
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }.defaultMinSize(minHeight = minHeight)
            .clip(shape)
            .background(bg)
            .border(borderWidth, focusBorderColor, shape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = content),
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    if (kind == ButtonKind.Primary) AmphoraHaptics.confirm(view) else AmphoraHaptics.tick(view)
                    onClick()
                },
            ).then(
                if (badge > 0) {
                    Modifier.semantics { stateDescription = badgeDescription ?: badge.toString() }
                } else {
                    Modifier
                },
            ).padding(padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(iconSize),
            )
        }
        Text(
            text,
            color = fg,
            style = textStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (trailingIcon != null) {
            Icon(trailingIcon, contentDescription = null, tint = fg, modifier = Modifier.size(iconSize))
        }
        if (badge > 0) {
            val badgeBg = if (kind == ButtonKind.Primary) colors.onAccent.copy(alpha = 0.22f) else colors.accent
            val badgeFg = colors.onAccent
            Box(
                Modifier
                    .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (enabled) badgeBg else colors.textFaint.copy(alpha = 0.35f))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (badge > 99) "99+" else badge.toString(),
                    modifier = Modifier.clearAndSetSemantics {},
                    style = build.amphora.ui.theme.Amphora.type.monoSmall,
                    color = if (enabled) badgeFg else colors.textFaint,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * A square icon-only button with a hairline, 36dp visual size inside a 48dp accessible touch target.
 * [container] fills the visual square only (e.g. a scrim when the button sits over artwork).
 */
@Composable
public fun IconAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = build.amphora.ui.theme.Amphora.colors.textMuted,
    enabled: Boolean = true,
    container: Color = Color.Transparent,
) {
    val colors = build.amphora.ui.theme.Amphora.colors
    val shape = MaterialTheme.shapes.medium
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Box(
        modifier =
        modifier
            .size(48.dp)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = false, radius = 22.dp),
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    AmphoraHaptics.tick(view)
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
            Modifier
                .size(36.dp)
                .alpha(if (enabled) 1f else 0.45f)
                .clip(shape)
                .background(container)
                .border(
                    width = if (focused && enabled) 2.dp else 1.dp,
                    color = if (focused && enabled) colors.accent else colors.hairline,
                    shape = shape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = contentDescription,
                tint = if (enabled) tint else colors.textFaint,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}
