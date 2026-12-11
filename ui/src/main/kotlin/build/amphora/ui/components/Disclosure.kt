package build.amphora.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.amphora.ui.theme.Amphora
import build.amphora.ui.theme.overlineCase

/**
 * A panel whose header expands to reveal secondary detail: tools, file facts, effective config.
 * The whole header is one focusable target with a ring, so it works with a gamepad as well as
 * touch; [toggleLabel] describes what tapping does ("Show 8 tools") for accessibility.
 */
@Composable
public fun DisclosurePanel(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    overline: String? = null,
    summary: String? = null,
    summaryMono: Boolean = false,
    icon: ImageVector? = null,
    iconTint: Color = Amphora.colors.textMuted,
    toggleLabel: String? = null,
    headerTrailing: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = Amphora.colors
    val compact = Amphora.compact
    val view = LocalView.current
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, label = "disclosureChevron")
    val shape = MaterialTheme.shapes.large
    val hPad = if (compact) 14.dp else 18.dp
    Panel(modifier = modifier.fillMaxWidth(), shape = shape, contentPadding = PaddingValues(0.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .focusableClick(shape, onClickLabel = toggleLabel) {
                    AmphoraHaptics.tick(view)
                    onToggle()
                }
                .padding(horizontal = hPad, vertical = if (compact) 11.dp else 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (icon != null) IconTile(icon, tint = iconTint)
            Column(Modifier.weight(1f)) {
                if (overline != null && !overline.equals(title, ignoreCase = true)) {
                    Text(overline.overlineCase(), style = Amphora.type.overline, color = colors.textFaint, maxLines = 1)
                    Spacer(Modifier.height(2.dp))
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!summary.isNullOrEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        summary,
                        style = if (summaryMono) Amphora.type.monoSmall else MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                headerTrailing()
                ChevronGlyph(
                    color = colors.textMuted,
                    rotation = rotation,
                    modifier = Modifier
                        .size(20.dp)
                        .then(
                            if (toggleLabel != null) {
                                Modifier.semantics { contentDescription = toggleLabel }
                            } else {
                                Modifier
                            },
                        ),
                )
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(Modifier.fillMaxWidth().padding(start = hPad, end = hPad, bottom = hPad)) {
                Hairline()
                Spacer(Modifier.height(if (compact) 12.dp else 14.dp))
                content()
            }
        }
    }
}

/**
 * A quiet "Details ⌄" toggle that reveals secondary facts in place: hashes, versions, paths.
 * For content already inside a surface, where a nested [DisclosurePanel] would stack borders.
 * The label is one focusable target with a ring, so it works with a gamepad as well as touch.
 */
@Composable
public fun InlineDisclosure(
    label: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = Amphora.colors
    val view = LocalView.current
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, label = "inlineDisclosureChevron")
    val shape = MaterialTheme.shapes.small
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .focusableClick(shape) {
                    AmphoraHaptics.tick(view)
                    onToggle()
                }
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Quiet by design: a trigger under section titles and values, never louder than them.
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = if (expanded) colors.text else colors.textMuted,
                maxLines = 1,
            )
            ChevronGlyph(color = colors.textMuted, rotation = rotation, modifier = Modifier.size(15.dp))
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(Modifier.fillMaxWidth().padding(top = 4.dp)) { content() }
        }
    }
}
