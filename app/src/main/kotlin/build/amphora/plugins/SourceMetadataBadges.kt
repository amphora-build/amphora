package build.amphora.plugins

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.amphora.R
import build.amphora.plugin.CompatTier
import build.amphora.plugin.ControllerSupport
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.theme.Amphora

/** Compact top-right cover badge for catalog cards when a source reports an ARM64 compatibility tier. */
@Composable
internal fun CompatCardBadge(compatTier: Int, modifier: Modifier = Modifier) {
    val (labelRes, tone) =
        when (compatTier) {
            CompatTier.VERIFIED -> R.string.compat_tier_verified_short to Tone.Ok
            CompatTier.PLAYABLE -> R.string.compat_tier_playable_short to Tone.Accent
            CompatTier.UNSUPPORTED -> R.string.compat_tier_unsupported_short to Tone.Warn
            else -> return
        }
    Tag(
        text = stringResource(labelRes),
        tone = tone,
        modifier = modifier.background(Amphora.colors.canvas.copy(alpha = 0.78f), RoundedCornerShape(5.dp)),
    )
}

/**
 * Shared compatibility + input metadata strip used in both the store detail sheet and the
 * installed game's `SourcePanel`. Renders nothing when no metadata is reported.
 */
@Composable
internal fun SourceMetadataBadges(
    compatTier: Int,
    compatNote: String?,
    controllerSupport: Int,
    preferDirectTouch: Boolean,
    modifier: Modifier = Modifier,
    showNote: Boolean = true,
) {
    val hasCompat = compatTier in CompatTier.UNSUPPORTED..CompatTier.VERIFIED
    val hasController = controllerSupport in ControllerSupport.NONE..ControllerSupport.FULL
    val cleanNote = if (showNote) compatNote?.trim()?.takeIf { it.isNotEmpty() } else null
    if (!hasCompat && !hasController && !preferDirectTouch && cleanNote == null) return

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (hasCompat || hasController || preferDirectTouch) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                when (compatTier) {
                    CompatTier.VERIFIED -> Tag(stringResource(R.string.compat_tier_verified), tone = Tone.Ok)
                    CompatTier.PLAYABLE -> Tag(stringResource(R.string.compat_tier_playable), tone = Tone.Accent)
                    CompatTier.UNSUPPORTED -> Tag(stringResource(R.string.compat_tier_unsupported), tone = Tone.Warn)
                }
                when (controllerSupport) {
                    ControllerSupport.FULL -> Tag(stringResource(R.string.controller_support_full), tone = Tone.Ok)
                    ControllerSupport.PARTIAL ->
                        Tag(stringResource(R.string.controller_support_partial), tone = Tone.Neutral)
                    ControllerSupport.NONE -> Tag(stringResource(R.string.controller_support_none), tone = Tone.Neutral)
                }
                if (preferDirectTouch) {
                    Tag(stringResource(R.string.input_hint_direct_touch), tone = Tone.Neutral)
                }
            }
        }
        if (cleanNote != null) {
            Text(
                text = cleanNote,
                style = MaterialTheme.typography.bodySmall,
                color = if (compatTier == CompatTier.UNSUPPORTED) Amphora.colors.warn else Amphora.colors.textMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
