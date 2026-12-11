package build.amphora.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.amphora.ui.theme.Amphora
import build.amphora.ui.theme.overlineCase

/**
 * A status banner: something the user should know or act on now (a running session, a missing
 * permission, an unsupported device, a failed launch). One shape for all of them so the eye
 * learns where to look: a [tone]-tinted edge, a leading [icon] tile (or a status light when
 * null, pulsing for in-progress states), overline / title / detail, an optional [trailing]
 * readout (a clock, a close button) and [actions].
 *
 * On tablets the actions sit at the end of the title row so the banner stays one band tall;
 * on compact phones they wrap below, aligned with the text. [content] adds rows under the
 * text (progress, hints, one-click fixes) at the same indent.
 */
@Composable
public fun Callout(
    title: String,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.Neutral,
    overline: String? = null,
    detail: String? = null,
    detailMono: Boolean = false,
    detailTone: Tone? = null,
    icon: ImageVector? = null,
    pulse: Boolean = false,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    actions: (@Composable FlowRowScope.() -> Unit)? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val colors = Amphora.colors
    val compact = Amphora.compact
    val toneColor = colors.of(tone)
    val leadWidth = if (icon != null) 36.dp else 18.dp
    val gap = if (compact) 10.dp else 14.dp
    val inlineActions = actions != null && !compact
    Panel(
        modifier = modifier.fillMaxWidth(),
        border = if (tone == Tone.Neutral) colors.hairline else toneColor.copy(alpha = 0.30f),
        contentPadding =
        if (compact) {
            PaddingValues(
                horizontal = 14.dp,
                vertical = 12.dp,
            )
        } else {
            PaddingValues(horizontal = 18.dp, vertical = 14.dp)
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(leadWidth), contentAlignment = Alignment.Center) {
                if (icon != null) {
                    IconTile(icon, tint = toneColor, background = toneColor.copy(alpha = 0.10f))
                } else {
                    StatusDot(tone, pulse = pulse, size = 8.dp)
                }
            }
            Spacer(Modifier.width(gap))
            Column(Modifier.weight(1f)) {
                if (overline != null) {
                    Text(
                        overline.overlineCase(),
                        style = Amphora.type.overline,
                        color = if (tone == Tone.Neutral) colors.textFaint else toneColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (detail != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        detail,
                        style = if (detailMono) Amphora.type.monoSmall else MaterialTheme.typography.bodySmall,
                        color = detailTone?.let { colors.of(it) } ?: colors.textMuted,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = trailing,
                )
            }
            if (inlineActions) {
                Spacer(Modifier.width(16.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = actions!!,
                )
            }
        }
        val indent = Modifier.padding(start = leadWidth + gap)
        if (content != null) {
            Column(indent.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                content()
            }
        }
        if (actions != null && !inlineActions) {
            FlowRow(
                indent.fillMaxWidth().padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = actions,
            )
        }
    }
}
