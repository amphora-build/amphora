package build.amphora.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import build.amphora.LocalAppGraph
import build.amphora.R
import build.amphora.game.GameViewModel
import build.amphora.sdk.library.Game
import build.amphora.sdk.settings.ResolvedSetting
import build.amphora.sdk.settings.ResolvedSettings
import build.amphora.sdk.settings.SettingType
import build.amphora.sdk.settings.SettingsCatalog
import build.amphora.shell.rememberNow
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraSideSheet
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.GameCover
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.IconTile
import build.amphora.ui.components.ListRow
import build.amphora.ui.components.SectionLabel
import build.amphora.ui.components.Segmented
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.format.formatAgo
import build.amphora.ui.theme.Amphora
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.launch

/** What the quick-actions sheet is open on. */
internal data class QuickTarget(val game: Game, val sourceLabel: String?, val store: StoreCoverRef?)

/**
 * The console "…" menu for a game (long press, or X on a focused card): play or resume, open
 * the page, and the three settings players actually reach for — frame rate, resolution, touch —
 * written as this game's overrides, so nobody digs two pages deep to change them. Same side
 * sheet as the in-session quick menu.
 */
@Composable
internal fun GameQuickActions(
    target: QuickTarget?,
    running: Boolean,
    canLaunch: Boolean,
    onDismiss: () -> Unit,
    onPlay: (Game) -> Unit,
    onResume: () -> Unit,
    onOpen: (String) -> Unit,
    onOpenSettings: (String) -> Unit,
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
            onPlay = {
                onDismiss()
                onPlay(current.game)
            },
            onResume = {
                onDismiss()
                onResume()
            },
            onOpen = {
                onDismiss()
                onOpen(current.game.id)
            },
            onOpenSettings = {
                onDismiss()
                onOpenSettings(current.game.id)
            },
        )
    }
}

@Composable
private fun QuickSheetContent(
    target: QuickTarget,
    running: Boolean,
    canLaunch: Boolean,
    onPlay: () -> Unit,
    onResume: () -> Unit,
    onOpen: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val graph = LocalAppGraph.current
    val colors = Amphora.colors
    val game = target.game
    val model = viewModel(key = "quick:${game.id}") { GameViewModel(graph, game.id) }
    val resolved by model.resolvedSettings.collectAsStateWithLifecycle()
    val overrides by model.overrideCount.collectAsStateWithLifecycle()
    val cloudSupported by model.cloudSyncSupported.collectAsStateWithLifecycle()
    val cloudSyncing by model.cloudSyncing.collectAsStateWithLifecycle()
    val artwork = rememberGameArtwork(game, target.store)
    val now by rememberNow(periodMillis = 60_000)
    val scope = rememberCoroutineScope()
    val primaryFocus = remember { FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(game.id) {
        awaitFrame()
        runCatching { primaryFocus.requestFocus() }
    }
    val set: (String, String) -> Unit = { id, value ->
        val setting = resolved?.get(id)
        scope.launch { graph.sdk.settings.setGame(game, id, setting?.overrideFor(value) ?: value) }
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            GameCover(
                seed = game.id,
                title = game.title,
                icon = artwork.icon,
                cover = artwork.cover,
                palette = artwork.palette,
                shape = MaterialTheme.shapes.medium,
                aspectRatio = HEADER_RATIO,
                modifier = Modifier.width(112.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SectionLabel(stringResource(R.string.quick_title))
                    if (target.sourceLabel != null) Tag(target.sourceLabel, tone = Tone.Accent)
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.quick_section_tuning), Modifier.weight(1f))
            if (overrides > 0) {
                Text(
                    pluralStringResource(R.plurals.quick_overrides, overrides, overrides),
                    style = Amphora.type.monoSmall,
                    color = colors.accent,
                )
            }
        }
        resolved?.let { settings ->
            QuickChoice(
                stringResource(R.string.quick_fps),
                settings,
                FRAME_RATE,
                FPS_KEYS,
                onSelect = set,
            )
            QuickChoice(
                stringResource(R.string.quick_resolution),
                settings,
                SettingsCatalog.RESOLUTION,
                RES_KEYS,
                shortLabel = { key -> RES_SHORT[key] },
                onSelect = set,
            )
            QuickChoice(
                stringResource(R.string.quick_touch),
                settings,
                SettingsCatalog.TOUCH_MODE,
                null,
                onSelect = set,
            )
        }
        if (running) {
            Text(
                stringResource(R.string.quick_applies_next),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textFaint,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ListRow(
                title = stringResource(R.string.quick_all_settings),
                detail = stringResource(R.string.quick_all_settings_detail),
                leading = { IconTile(Icons.Outlined.Tune) },
                trailing = { Chevron() },
                onClick = onOpenSettings,
            )
            if (cloudSupported) {
                ListRow(
                    title = stringResource(R.string.quick_cloud_sync),
                    detail = stringResource(
                        if (cloudSyncing) R.string.quick_cloud_syncing else R.string.quick_cloud_sync_detail,
                    ),
                    leading = { IconTile(Icons.Outlined.CloudSync) },
                    onClick = if (cloudSyncing || running) null else model::syncCloudSavesNow,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

/** One setting as a segmented row; the current value joins the shortlist if it is not on it. */
@Composable
private fun QuickChoice(
    label: String,
    settings: ResolvedSettings,
    id: String,
    shortlist: List<String>?,
    onSelect: (String, String) -> Unit,
    shortLabel: (String) -> String? = { null },
) {
    val setting = settings[id]
    val options = (setting.spec.type as? SettingType.Choice)?.options ?: return
    val keys =
        shortlist?.let { list -> if (setting.value in list) list else list + setting.value } ?: options.map { it.key }
    val labels = keys.associateWith { key ->
        val option = options.firstOrNull { it.key == key }
        shortLabel(key) ?: option?.labelRes?.let { stringResource(it) } ?: option?.label ?: key
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                color = Amphora.colors.text,
                modifier = Modifier.weight(1f),
            )
            if (setting.gameValue != null) {
                Text(
                    "●",
                    style = Amphora.type.monoSmall,
                    color = Amphora.colors.accent,
                    modifier = Modifier.padding(end = 2.dp),
                )
            }
        }
        Segmented(
            options = keys,
            selected = setting.value,
            onSelect = { onSelect(id, it) },
            label = { labels.getValue(it) },
            stretch = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * The per-game value to store for [value]: none when it is what the game would get anyway
 * (no fix, and the global value or the default), so picking it back clears the override.
 */
private fun ResolvedSetting.overrideFor(value: String): String? =
    if (fix == null && value == (globalValue ?: spec.default)) null else value

@Composable
private fun Chevron() {
    Icon(
        Icons.AutoMirrored.Outlined.KeyboardArrowRight,
        contentDescription = null,
        tint = Amphora.colors.textFaint,
    )
}

private val FPS_KEYS = listOf("screen", "30", "60", "120")
private val RES_KEYS = listOf("1280x720", "1920x1080", "screen")
private val RES_SHORT =
    mapOf("1280x720" to "720p", "1600x900" to "900p", "1920x1080" to "1080p", "1920x1200" to "1200p")

/** Not a [SettingsCatalog] constant (yet): the catalog id of the frame-rate limit. */
private const val FRAME_RATE = "display.frameRate"
