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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.amphora.LocalAppGraph
import build.amphora.R
import build.amphora.sdk.container.PrefixInfo
import build.amphora.sdk.engine.Component
import build.amphora.sdk.library.Game
import build.amphora.sdk.settings.ResolvedSettings
import build.amphora.sdk.settings.SettingsCatalog
import build.amphora.ui.components.GameCover
import build.amphora.ui.components.GameCoverBackdrop
import build.amphora.ui.components.StatusDot
import build.amphora.ui.components.Tone
import build.amphora.ui.components.focusableClick
import build.amphora.ui.format.Formats
import build.amphora.ui.theme.Amphora
import build.amphora.ui.theme.overlineCase

/** Height of the wide stage: the cover, four spec rows and one CTA row, with no dead band. */
private val StageHeight = 224.dp

/**
 * The game's stage, shared by the Library hero and Game detail so both read as one object:
 * cover, a status eyebrow, optional [title], [body] metadata, [actions], and (wide) the run spec
 * column. Wide stages are a fixed [StageHeight] with the text block centered against the cover;
 * compact stages flow, with [actions] beside the cover or, when [actionsBelow], full width below.
 */
@Composable
internal fun GameStage(
    game: Game,
    artwork: GameArtwork,
    resolved: ResolvedSettings?,
    prefix: PrefixInfo?,
    running: Boolean,
    wide: Boolean,
    modifier: Modifier = Modifier,
    title: String? = null,
    actionsBelow: Boolean = false,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    onSpecClick: (() -> Unit)? = null,
    eyebrowTrailing: @Composable RowScope.() -> Unit = {},
    body: @Composable ColumnScope.() -> Unit = {},
    actions: @Composable () -> Unit,
) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.large
    Box(
        modifier
            .fillMaxWidth()
            .then(if (wide) Modifier.height(StageHeight) else Modifier)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.hairlineStrong, shape)
            .then(
                if (onClick != null) {
                    Modifier.focusableClick(shape, onClickLabel = onClickLabel, onClick = onClick)
                } else {
                    Modifier
                },
            ),
    ) {
        GameCoverBackdrop(
            seed = game.id,
            palette = artwork.palette,
            art = artwork.cover,
            modifier = Modifier.matchParentSize(),
        )
        Column(Modifier.fillMaxWidth().padding(if (wide) 16.dp else 12.dp)) {
            Row(
                Modifier.fillMaxWidth().then(if (wide) Modifier.fillMaxHeight() else Modifier),
                horizontalArrangement = Arrangement.spacedBy(if (wide) 24.dp else 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GameCover(
                    seed = game.id,
                    title = game.title,
                    icon = artwork.icon,
                    cover = artwork.cover,
                    palette = artwork.palette,
                    modifier = if (wide) Modifier.fillMaxHeight() else Modifier.width(88.dp),
                )
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.Center,
                ) {
                    StageEyebrow(game, running, eyebrowTrailing)
                    if (title != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            title,
                            style =
                            if (wide) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge,
                            color = colors.text,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(if (title != null) 4.dp else 10.dp))
                    body()
                    if (wide || !actionsBelow) {
                        Spacer(Modifier.height(if (wide) 18.dp else 10.dp))
                        actions()
                    }
                }
                if (wide) {
                    HeroSpecColumn(
                        game = game,
                        resolved = resolved,
                        prefix = prefix,
                        onClick = onSpecClick,
                        modifier = Modifier.width(272.dp).fillMaxHeight(),
                    )
                }
            }
            if (!wide && actionsBelow) {
                Spacer(Modifier.height(14.dp))
                actions()
            }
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

/** Analogue-OS style archival spec readout filling the right column of the wide stage. */
@Composable
private fun HeroSpecColumn(
    game: Game,
    resolved: ResolvedSettings?,
    prefix: PrefixInfo?,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val colors = Amphora.colors
    val graph = LocalAppGraph.current
    val canTranslate = remember(graph) { Component.Fex in graph.sdk.recipe.components }

    val displayValue =
        if (resolved == null) {
            "—"
        } else {
            val res = when (val resRaw = resolved.value(SettingsCatalog.RESOLUTION)) {
                "screen" -> stringResource(R.string.game_profile_res_screen)
                "custom" -> resolved.value(SettingsCatalog.RESOLUTION_CUSTOM).ifEmpty { "1280x720" }.replace('x', '×')
                else -> resRaw.replace('x', '×')
            }
            val scale = when (resolved.value(SettingsCatalog.SCALE)) {
                "stretch" -> stringResource(R.string.game_profile_scale_stretch)
                "integer" -> stringResource(R.string.game_profile_scale_integer)
                else -> stringResource(R.string.game_profile_scale_fit)
            }
            "$res · $scale"
        }
    val graphicsValue =
        when {
            resolved == null -> "—"
            resolved.value("d3d.d3d11") == "wined3d" -> "WineD3D"
            else -> "DXVK · Turnip"
        }
    val syncValue =
        when {
            resolved == null -> "—"
            resolved.value("wine.sync") == "wineserver" -> "wineserver"
            else -> "fsync"
        }
    val prefixValue =
        when {
            prefix == null -> "—"
            prefix.stale -> stringResource(R.string.pill_rebuild)
            prefix.initialized -> Formats.bytes(prefix.bytes)
            else -> stringResource(R.string.pill_not_created)
        }
    val specShape = MaterialTheme.shapes.small

    Row(
        modifier =
        modifier.then(
            if (onClick != null) {
                Modifier.focusableClick(specShape, onClick = onClick)
            } else {
                Modifier
            },
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .padding(vertical = 4.dp)
                .width(1.dp)
                .background(colors.hairline),
        )
        Spacer(Modifier.width(20.dp))
        Column(
            modifier = Modifier.weight(1f).fillMaxHeight().padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        ) {
            Text(
                stringResource(R.string.library_hero_spec_title).overlineCase(),
                style = Amphora.type.overline,
                color = colors.textMuted,
            )
            HeroSpecRow(stringResource(R.string.library_spec_display), displayValue)
            HeroSpecRow(stringResource(R.string.library_spec_graphics), graphicsValue)
            HeroSpecRow(stringResource(R.string.library_spec_sync), syncValue)
            HeroSpecRow(stringResource(R.string.library_spec_prefix), prefixValue)
            HeroSpecRow(
                stringResource(R.string.library_spec_arch),
                when {
                    game.arch.native -> game.arch.label
                    canTranslate -> "${game.arch.label} · FEX"
                    else -> game.arch.label
                },
            )
        }
    }
}

@Composable
private fun HeroSpecRow(label: String, value: String) {
    val colors = Amphora.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, style = Amphora.type.monoSmall, color = colors.textMuted, maxLines = 1)
        Spacer(Modifier.weight(1f))
        Text(value, style = Amphora.type.monoSmall, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
