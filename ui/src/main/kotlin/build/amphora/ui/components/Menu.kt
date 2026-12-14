package build.amphora.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import build.amphora.ui.theme.Amphora
import build.amphora.ui.theme.overlineCase

/**
 * Amphora's anchored popup menu: a raised graphite sheet with a hairline edge and the theme's
 * medium radius. Place it in a `Box` next to the control that opens it. Material's menu supplies
 * keyboard / gamepad traversal and dismissal; [AmphoraMenuItem] supplies the visuals. While
 * [expanded] it is a [ModalLayer].
 */
@Composable
public fun AmphoraMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 6.dp),
    minWidth: Dp = 220.dp,
    maxWidth: Dp = 320.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = Amphora.colors
    ModalLayer(active = expanded)
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = modifier.widthIn(min = minWidth, max = maxWidth),
        offset = offset,
        shape = MaterialTheme.shapes.medium,
        containerColor = colors.surfaceRaised,
        border = BorderStroke(1.dp, colors.hairlineStrong),
        shadowElevation = 12.dp,
    ) {
        val column = this
        ModalContent { column.content() }
    }
}

/**
 * One row of an [AmphoraMenu]: optional leading [icon], a label with an optional [detail], an
 * optional [trailing] marker, and a check when [selected]. Unavailable rows stay visible but
 * dimmed so the user learns what exists.
 */
@Composable
public fun AmphoraMenuItem(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    icon: ImageVector? = null,
    iconTint: Color = Amphora.colors.textMuted,
    selected: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = Amphora.colors
    val view = LocalView.current
    val resolvedIconTint = if (danger && iconTint == colors.textMuted) colors.danger else iconTint
    val resolvedTextColor =
        when {
            danger -> colors.danger
            selected -> colors.accent
            else -> colors.text
        }
    Row(
        modifier
            .padding(horizontal = 4.dp)
            .widthIn(min = 120.dp, max = 320.dp)
            .fillMaxWidth()
            .heightIn(min = if (detail != null) 48.dp else 40.dp)
            .clip(MaterialTheme.shapes.small)
            .focusableClick(MaterialTheme.shapes.small, enabled = enabled) {
                AmphoraHaptics.tick(view)
                onClick()
            }
            .padding(horizontal = 10.dp, vertical = if (detail != null) 6.dp else 4.dp)
            .alpha(if (enabled) 1f else 0.45f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = resolvedIconTint, modifier = Modifier.size(19.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = resolvedTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke()
        if (selected) CheckGlyph(colors.accent, Modifier.size(16.dp))
    }
}

/** A small overline above a group of [AmphoraMenuItem]s ("GAME SOURCES"). */
@Composable
public fun AmphoraMenuLabel(text: String) {
    Text(
        text.overlineCase(),
        style = Amphora.type.overline,
        color = Amphora.colors.textFaint,
        maxLines = 1,
        modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 4.dp),
    )
}

/** A hairline between groups of an [AmphoraMenu]. */
@Composable
public fun AmphoraMenuDivider() {
    Box(Modifier.padding(vertical = 4.dp)) { Hairline() }
}
