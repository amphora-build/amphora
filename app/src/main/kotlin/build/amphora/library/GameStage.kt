package build.amphora.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.amphora.R
import build.amphora.sdk.container.PrefixInfo
import build.amphora.sdk.library.Game
import build.amphora.sdk.settings.ResolvedSettings
import build.amphora.ui.components.StatusDot
import build.amphora.ui.components.Tone
import build.amphora.ui.format.Formats
import build.amphora.ui.theme.Amphora
import build.amphora.ui.theme.overlineCase

/**
 * The game page's stage, drawn over a full-bleed [SpotlightBackdrop] like the home spotlight so
 * the two read as one place: a status eyebrow, the logo or title ([StageTitle]), [body] readouts
 * and [actions], bottom-left on the art; wide stages pin the run spec as a glass card at the
 * right. [height] is the wide stage height; compact stages first clear [artBand] (the backdrop's
 * art strip) and then flow.
 */
@Composable
internal fun GameStage(
    game: Game,
    artwork: GameArtwork,
    resolved: ResolvedSettings?,
    prefix: PrefixInfo?,
    running: Boolean,
    wide: Boolean,
    height: Dp,
    artBand: Dp,
    modifier: Modifier = Modifier,
    eyebrowTrailing: @Composable RowScope.() -> Unit = {},
    body: @Composable ColumnScope.() -> Unit = {},
    actions: @Composable () -> Unit,
) {
    val text = @Composable {
        StageEyebrow(game, running, eyebrowTrailing)
        Spacer(Modifier.height(6.dp))
        StageTitle(game.title, artwork, wide)
        Spacer(Modifier.height(if (wide) 10.dp else 8.dp))
        Column { body() }
        Spacer(Modifier.height(if (wide) 20.dp else 14.dp))
        actions()
    }
    if (wide) {
        Row(
            modifier.fillMaxWidth().height(height),
            horizontalArrangement = Arrangement.spacedBy(32.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Column(Modifier.weight(1f).padding(bottom = 4.dp)) { text() }
            HeroSpecColumn(
                game = game,
                resolved = resolved,
                prefix = prefix,
                modifier = Modifier.width(272.dp),
            )
        }
    } else {
        Column(modifier.fillMaxWidth()) {
            Spacer(Modifier.height(artBand))
            text()
        }
    }
}

/** Running / recently played / ready, plus whatever the caller pins beside it. */
@Composable
private fun StageEyebrow(game: Game, running: Boolean, trailing: @Composable RowScope.() -> Unit) {
    val colors = Amphora.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (running) StatusDot(Tone.Ok, pulse = true, size = 6.dp)
        Text(
            stringResource(
                when {
                    running -> R.string.pill_running
                    game.lastPlayedAt != null -> R.string.library_hero_recent
                    else -> R.string.library_hero_ready
                },
            ).overlineCase(),
            style = Amphora.type.overline,
            color = if (running) colors.ok else colors.textMuted,
        )
        trailing()
    }
}

/** Read-only run profile card pinned at the right of the wide detail stage. */
@Composable
private fun HeroSpecColumn(
    game: Game,
    resolved: ResolvedSettings?,
    prefix: PrefixInfo?,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    val displayValue = RunProfile.displayWithScale(resolved)
    val graphicsValue = RunProfile.graphics(resolved, withDriver = true)
    val syncValue = RunProfile.sync(resolved)
    val prefixValue =
        when {
            prefix == null -> "—"
            prefix.stale -> stringResource(R.string.pill_rebuild)
            prefix.initialized -> Formats.bytes(prefix.bytes)
            else -> stringResource(R.string.pill_not_created)
        }
    val shape = MaterialTheme.shapes.medium
    Column(
        modifier =
        modifier
            .clip(shape)
            .background(colors.surface.copy(alpha = 0.96f))
            .border(1.dp, colors.hairlineStrong, shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Text(
            stringResource(R.string.library_hero_spec_title).overlineCase(),
            style = Amphora.type.overline,
            color = colors.textMuted,
        )
        HeroSpecRow(stringResource(R.string.library_spec_display), displayValue)
        HeroSpecRow(stringResource(R.string.library_spec_graphics), graphicsValue)
        HeroSpecRow(stringResource(R.string.library_spec_sync), syncValue)
        HeroSpecRow(
            stringResource(R.string.library_spec_prefix),
            prefixValue,
            valueColor = if (prefix?.stale == true) colors.warn else colors.text,
        )
        HeroSpecRow(stringResource(R.string.library_spec_arch), RunProfile.arch(game))
    }
}

@Composable
private fun HeroSpecRow(label: String, value: String, valueColor: Color = Amphora.colors.text) {
    val colors = Amphora.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, style = Amphora.type.monoSmall, color = colors.textMuted, maxLines = 1)
        Spacer(Modifier.weight(1f))
        Text(value, style = Amphora.type.monoSmall, color = valueColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
