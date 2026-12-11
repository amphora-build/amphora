package build.amphora.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import build.amphora.LocalAppGraph
import build.amphora.R
import build.amphora.game.GameViewModel
import build.amphora.game.formatLaunchTargetLabels
import build.amphora.sdk.library.Game
import build.amphora.shell.rememberNow
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraSideSheet
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.GameCover
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.IconAction
import build.amphora.ui.components.IconTile
import build.amphora.ui.components.ListRow
import build.amphora.ui.components.SectionLabel
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.format.formatAgo
import build.amphora.ui.theme.Amphora
import kotlinx.coroutines.android.awaitFrame

/** What the game menu side sheet is open on. */
internal data class QuickTarget(val game: Game, val sourceLabel: String?, val store: StoreCoverRef?)

/**
 * Unified console Game Menu (long press, X on a focused card, or Spotlight `⋯`):
 * Play/Resume, Details, one-line settings summary into Game Settings, Launch Options,
 * Hide/Unhide, and End session while running.
 */
@Composable
internal fun GameQuickActions(
    target: QuickTarget?,
    running: Boolean,
    canLaunch: Boolean,
    onDismiss: () -> Unit,
    onPlay: (Game) -> Unit,
    onResume: () -> Unit,
    onEnd: () -> Unit,
    onOpen: (String) -> Unit,
    onOpenSettings: (String) -> Unit,
    onOpenLaunchOptions: (Game) -> Unit,
    onToggleHidden: (Game) -> Unit,
) {
    // Keep the last target so the sheet can animate out with its content.
    var shown by remember { mutableStateOf(target) }
    if (target != null) shown = target
    val compact = Amphora.compact
    AmphoraSideSheet(visible = target != null, onDismiss = onDismiss, width = if (compact) null else 404.dp) {
        val current = shown ?: return@AmphoraSideSheet
        QuickSheetContent(
            target = current,
            running = running,
            canLaunch = canLaunch,
            onDismiss = onDismiss,
            onPlay = {
                onDismiss()
                onPlay(current.game)
            },
            onResume = {
                onDismiss()
                onResume()
            },
            onEnd = {
                onDismiss()
                onEnd()
            },
            onOpen = {
                onDismiss()
                onOpen(current.game.id)
            },
            onOpenSettings = {
                onDismiss()
                onOpenSettings(current.game.id)
            },
            onOpenLaunchOptions = {
                onDismiss()
                onOpenLaunchOptions(current.game)
            },
            onToggleHidden = {
                onDismiss()
                onToggleHidden(current.game)
            },
        )
    }
}

@Composable
private fun QuickSheetContent(
    target: QuickTarget,
    running: Boolean,
    canLaunch: Boolean,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onResume: () -> Unit,
    onEnd: () -> Unit,
    onOpen: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLaunchOptions: () -> Unit,
    onToggleHidden: () -> Unit,
) {
    val graph = LocalAppGraph.current
    val colors = Amphora.colors
    val game = target.game
    val model = viewModel(key = "quick:${game.id}") { GameViewModel(graph, game.id) }
    val resolved by model.resolvedSettings.collectAsStateWithLifecycle()
    val managed by model.managed.collectAsStateWithLifecycle()
    val artwork = rememberGameArtwork(game, target.store)
    val now by rememberNow(periodMillis = 60_000)
    val primaryFocus = remember { FocusRequester() }
    LaunchedEffect(game.id) {
        awaitFrame()
        runCatching { primaryFocus.requestFocus() }
    }

    val launchSummary =
        remember(managed, game.exeName, game.arch) {
            val targets = managed?.launchTargets.orEmpty()
            if (targets.size > 1) {
                val idx =
                    managed?.selectedLaunchIndex?.takeIf { it in targets.indices }
                        ?: targets.indexOfFirst { it.primary }.takeIf { it >= 0 }
                        ?: 0
                formatLaunchTargetLabels(targets)[idx]
            } else {
                "${game.exeName} · ${game.arch.label}"
            }
        }
    val settingsSummary = RunProfile.menuSummary(resolved)

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GameCover(
                seed = game.id,
                title = game.title,
                icon = artwork.icon,
                cover = artwork.cover,
                palette = artwork.palette,
                blurredFill = artwork.fill,
                shape = MaterialTheme.shapes.medium,
                aspectRatio = HEADER_RATIO,
                modifier = Modifier.width(104.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SectionLabel(stringResource(R.string.quick_title))
                    if (target.sourceLabel != null) Tag(target.sourceLabel, tone = Tone.Accent)
                    if (game.hidden) Tag(stringResource(R.string.library_tag_hidden), tone = Tone.Neutral)
                }
                Text(
                    game.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(
                        game.lastPlayedAt?.let { formatAgo(it, now) },
                        game.playSeconds.takeIf { it >= 60L }?.let { formatSpotlightPlaytime(it) },
                    ).joinToString(" · ").ifEmpty { stringResource(R.string.library_never_played) },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    maxLines = 1,
                )
            }
            IconAction(Icons.Outlined.Close, stringResource(R.string.btn_close), onDismiss)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AmphoraButton(
                stringResource(if (running) R.string.game_btn_resume else R.string.game_btn_play),
                onClick = if (running) onResume else onPlay,
                kind = ButtonKind.Primary,
                icon = Icons.Outlined.PlayArrow,
                enabled = running || canLaunch,
                modifier = Modifier.weight(1f).focusRequester(primaryFocus),
            )
            AmphoraButton(
                stringResource(R.string.library_hero_details),
                onClick = onOpen,
                kind = ButtonKind.Secondary,
                icon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                modifier = Modifier.weight(1f),
            )
        }
        Hairline()
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ListRow(
                title = stringResource(R.string.quick_row_settings),
                detail = settingsSummary.ifEmpty { null },
                leading = { IconTile(Icons.Outlined.Tune) },
                trailing = { Chevron() },
                onClick = onOpenSettings,
            )
            ListRow(
                title = stringResource(R.string.quick_row_launch),
                detail = launchSummary,
                detailMono = true,
                leading = { IconTile(Icons.Outlined.SwapHoriz) },
                trailing = { Chevron() },
                onClick = onOpenLaunchOptions,
            )
        }
        Hairline()
        ListRow(
            title = stringResource(if (game.hidden) R.string.game_action_unhide else R.string.game_action_hide),
            detail = stringResource(
                if (game.hidden) R.string.game_action_unhide_detail else R.string.game_action_hide_detail,
            ),
            leading = {
                IconTile(if (game.hidden) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff)
            },
            onClick = onToggleHidden,
        )
        if (running) {
            Hairline()
            AmphoraButton(
                stringResource(R.string.game_btn_end),
                onClick = onEnd,
                kind = ButtonKind.Danger,
                icon = Icons.Outlined.PowerSettingsNew,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun Chevron() {
    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = Amphora.colors.textFaint)
}
