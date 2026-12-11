package build.amphora.game

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AddToHomeScreen
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import build.amphora.ExternalLaunch
import build.amphora.LocalAppGraph
import build.amphora.R
import build.amphora.artwork.ArtworkPickerSheet
import build.amphora.library.EndedSessionBanner
import build.amphora.library.GameArtwork
import build.amphora.library.GameStage
import build.amphora.library.MonoOffer
import build.amphora.library.SpotlightBackdrop
import build.amphora.library.StoreCoverRef
import build.amphora.library.rememberGameArtwork
import build.amphora.library.spotlightStageHeight
import build.amphora.plugin.CompatTier
import build.amphora.plugin.ControllerSupport
import build.amphora.plugin.SyncPhase
import build.amphora.plugin.SyncStatus
import build.amphora.plugin.host.ActiveInstall
import build.amphora.plugin.host.CloudSyncProgress
import build.amphora.plugin.host.ManagedGameRecord
import build.amphora.plugins.InstallRow
import build.amphora.plugins.SourceMetadataBadges
import build.amphora.plugins.VariantAction
import build.amphora.plugins.preferredVariant
import build.amphora.plugins.variantAction
import build.amphora.sdk.container.PrefixInfo
import build.amphora.sdk.engine.RedistCatalog
import build.amphora.sdk.engine.RedistInstallState
import build.amphora.sdk.engine.RedistRecommendation
import build.amphora.sdk.engine.RedistSource
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionState
import build.amphora.sdk.settings.ResolvedSettings
import build.amphora.shell.ConfirmDialog
import build.amphora.shell.ContentMaxWidth
import build.amphora.shell.Screen
import build.amphora.shell.ScreenLayout
import build.amphora.shell.TextPromptDialog
import build.amphora.shell.launchAnchor
import build.amphora.shell.rememberCopier
import build.amphora.shell.rememberLaunchGate
import build.amphora.shell.rememberNow
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraMenu
import build.amphora.ui.components.AmphoraMenuDivider
import build.amphora.ui.components.AmphoraMenuItem
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.Callout
import build.amphora.ui.components.Chip
import build.amphora.ui.components.DisclosurePanel
import build.amphora.ui.components.EmptyState
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.IconAction
import build.amphora.ui.components.IconTile
import build.amphora.ui.components.KeyValueRow
import build.amphora.ui.components.Panel
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.Readout
import build.amphora.ui.components.SectionHeader
import build.amphora.ui.components.SectionLabel
import build.amphora.ui.components.StatusPill
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.components.defaultCoverPalette
import build.amphora.ui.components.focusableClick
import build.amphora.ui.format.Formats
import build.amphora.ui.format.formatAgo
import build.amphora.ui.theme.Amphora
import build.amphora.ui.theme.overlineCase
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun GameScreen(id: String, onBack: () -> Unit, onOpenSettings: () -> Unit, onOpenLog: (String) -> Unit) {
    val graph = LocalAppGraph.current
    val model = viewModel { GameViewModel(graph, id) }
    val lookup by model.game.collectAsStateWithLifecycle()
    var removing by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(lookup, removing) { if (removing && lookup is GameLookup.Missing) onBack() }
    LifecycleResumeEffect(model) {
        model.refreshPreview()
        onPauseOrDispose {}
    }

    when (val current = lookup) {
        GameLookup.Loading -> Screen(title = " ", onBack = onBack) {}
        GameLookup.Missing ->
            Screen(title = stringResource(R.string.game_title_fallback), onBack = onBack) {
                item {
                    Panel(Modifier.fillMaxWidth()) {
                        EmptyState(
                            Icons.Outlined.ErrorOutline,
                            stringResource(R.string.game_missing_title),
                            detail = stringResource(R.string.game_missing_detail),
                        )
                    }
                }
            }
        is GameLookup.Found ->
            GameContent(
                game = current.game,
                model = model,
                onBack = onBack,
                onOpenSettings = onOpenSettings,
                onOpenLog = onOpenLog,
                onRemove = {
                    removing = true
                    model.remove()
                },
            )
    }
}

@Composable
private fun GameContent(
    game: Game,
    model: GameViewModel,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLog: (String) -> Unit,
    onRemove: () -> Unit,
) {
    val session by model.session.collectAsStateWithLifecycle()
    val ready by model.runtimeReady.collectAsStateWithLifecycle()
    val preview by model.preview.collectAsStateWithLifecycle()
    val prefix by model.prefix.collectAsStateWithLifecycle()
    val resolvedSettings by model.resolvedSettings.collectAsStateWithLifecycle()
    val overrideCount by model.overrideCount.collectAsStateWithLifecycle()
    val recommendedFixCount by model.recommendedFixCount.collectAsStateWithLifecycle()
    val recommendedRedists by model.recommendedRedists.collectAsStateWithLifecycle()
    val installedRedists by model.installedRedists.collectAsStateWithLifecycle()
    val managed by model.managed.collectAsStateWithLifecycle()
    val activeInstall by model.activeInstall.collectAsStateWithLifecycle()
    val sourceName by model.sourceName.collectAsStateWithLifecycle()
    val sourceUpdate by model.sourceUpdate.collectAsStateWithLifecycle()
    val cloudSyncSupported by model.cloudSyncSupported.collectAsStateWithLifecycle()
    val cloudSyncing by model.cloudSyncing.collectAsStateWithLifecycle()
    val cloudSyncProgress by model.cloudSyncProgress.collectAsStateWithLifecycle()
    val backupBusy by model.backupBusy.collectAsStateWithLifecycle()
    val ended by model.ended.collectAsStateWithLifecycle()
    val mono by model.mono.collectAsStateWithLifecycle()
    val updating = activeInstall != null
    val uninstall = managed != null
    val graph = LocalAppGraph.current
    val context = LocalContext.current
    val canPinShortcut = remember(context) { ExternalLaunch.canPinShortcut(context) }
    val copy = rememberCopier()
    var renaming by rememberSaveable { mutableStateOf(false) }
    var pickingArtwork by rememberSaveable { mutableStateOf(false) }
    var launchOptionsOpen by rememberSaveable { mutableStateOf(false) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var confirmImport by rememberSaveable { mutableStateOf(false) }
    var prefixDanger by rememberSaveable { mutableStateOf<PrefixDanger?>(null) }

    val showQuickExitBanner by produceState(initialValue = false, ended?.id, game.exePath) {
        val e = ended
        value =
            when {
                e == null -> false
                !e.reachedDesktop || e.problem != null -> true
                e.seconds < 15L ->
                    withContext(Dispatchers.IO) {
                        GameExeScanner.scan(game, graph.sdk.library::inspect).any { !it.isCurrent }
                    }
                else -> false
            }
    }

    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            if (uri != null) model.exportSaves(uri)
        }
    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) model.importSaves(uri)
        }

    val configLabel = stringResource(R.string.config_title)
    val artwork = rememberGameArtwork(game, managed?.let { StoreCoverRef(it.pluginId, it.sourceGameId) })
    val listState = rememberLazyListState()
    val density = LocalDensity.current

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth < 600.dp
        val headerBand = if (compact) DETAIL_HEADER_BAND_COMPACT else DETAIL_HEADER_BAND
        val contentWidth = minOf(maxWidth, ContentMaxWidth) - (if (compact) 24.dp else 56.dp)
        val stageHeight = spotlightStageHeight(contentWidth).coerceAtLeast(DETAIL_STAGE_MIN)
        val artBand = maxWidth * 0.40f - 30.dp
        val stageScrollPx by remember(listState, density, headerBand) {
            derivedStateOf {
                when (listState.firstVisibleItemIndex) {
                    0 -> listState.firstVisibleItemScrollOffset.toFloat()
                    1 -> with(density) { headerBand.toPx() } + listState.firstVisibleItemScrollOffset
                    else -> Float.MAX_VALUE
                }
            }
        }
        // The same full-bleed stage as the home spotlight: opening a game keeps its art on screen.
        SpotlightBackdrop(
            game = game,
            artwork = artwork,
            height = headerBand + (if (compact) artBand + 140.dp else stageHeight) + DETAIL_STAGE_BLEED,
            headerBand = headerBand,
            scrollPx = stageScrollPx,
        )
        Screen(
            title = game.title,
            state = listState,
            header = {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconAction(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.nav_back), onBack)
                    Spacer(Modifier.weight(1f))
                    GameOverflowMenu(
                        canPinShortcut = canPinShortcut,
                        hidden = game.hidden,
                        uninstall = uninstall,
                        canRemove = session is SessionState.Idle && !updating,
                        onChangeArtwork = { pickingArtwork = true },
                        onPinShortcut = {
                            val ok = ExternalLaunch.pinGameShortcut(context, graph, game)
                            if (ok) {
                                graph.messages.show(
                                    graph.string(R.string.msg_shortcut_requested, game.title),
                                    build.amphora.Message.Tone.Ok,
                                )
                            } else {
                                graph.messages.show(
                                    graph.string(R.string.msg_shortcut_unsupported),
                                    build.amphora.Message.Tone.Warn,
                                )
                            }
                        },
                        onRename = { renaming = true },
                        onToggleHidden = { model.setHidden(!game.hidden) },
                        onRemove = { confirmRemove = true },
                    )
                }
            },
        ) { layout ->
            item(key = "hero") {
                Hero(
                    game = game,
                    managed = managed,
                    artwork = artwork,
                    resolved = resolvedSettings,
                    prefix = prefix,
                    session = session,
                    ready = ready,
                    updating = updating,
                    overrideCount = overrideCount,
                    recommendedFixCount = recommendedFixCount,
                    layout = layout,
                    stageHeight = stageHeight,
                    artBand = artBand,
                    model = model,
                    onOpenSettings = onOpenSettings,
                    onOpenLaunchOptions = { launchOptionsOpen = true },
                    onOpenLog = onOpenLog,
                )
            }

            if (showQuickExitBanner && ended != null) {
                val endedSession = ended!!
                item(key = "ended:${endedSession.id}") {
                    EndedSessionBanner(
                        session = endedSession,
                        onOpenLog = { onOpenLog(endedSession.id) },
                        onDismiss = { model.dismissEnded(endedSession.id) },
                        mono = MonoOffer(mono, model.monoSize, model::installMono),
                        onSwitchExecutable = { launchOptionsOpen = true },
                    )
                }
            }

            val warnings = (preview as? PreviewState.Ready)?.preview?.warnings.orEmpty()
            if (warnings.isNotEmpty()) {
                item(key = "warnings") { Warnings(warnings) }
            }

            managed?.let { record ->
                item(key = "source") {
                    SourcePanel(
                        record = record,
                        gameTitle = game.title,
                        sourceName = sourceName ?: record.pluginId,
                        activeInstall = activeInstall,
                        updateState = sourceUpdate,
                        running = (session as? SessionState.Live)?.session?.gameId == game.id ||
                            session is SessionState.Launching,
                        onCheckUpdates = model::checkForUpdates,
                        onStartAction = model::startSourceAction,
                        onControlInstall = model::controlInstall,
                        onRetryInstall = model::retryInstall,
                        cloudSyncSupported = cloudSyncSupported,
                        cloudSyncing = cloudSyncing,
                        cloudSyncProgress = cloudSyncProgress,
                        onSyncCloudNow = model::syncCloudSavesNow,
                        onToggleCloudAuto = model::setCloudAutoSync,
                    )
                }
            }

            val sections: @Composable () -> List<DetailSection> = {
                listOf(
                    prefixSection(
                        game = game,
                        info = prefix,
                        recommendedRedists = recommendedRedists,
                        installedRedists = installedRedists,
                        idle = session is SessionState.Idle && !backupBusy,
                        onExportSaves = { exportLauncher.launch(GameBackup.suggestArchiveName(game.title)) },
                        onImportSaves = { confirmImport = true },
                        onReset = { prefixDanger = PrefixDanger.Reset },
                        onDelete = { prefixDanger = PrefixDanger.Delete },
                    ),
                    diagnosticsSection(
                        game = game,
                        preview = preview,
                        onRefresh = model::refresh,
                        onCopy = { copy(configLabel, it) },
                    ),
                )
            }
            item(key = "details") {
                if (layout.wide) {
                    DetailTabs(sections())
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        sections().forEach { GameDisclosure(it) }
                    }
                }
            }
        }
    }

    if (renaming) {
        val blankError = stringResource(R.string.game_rename_blank)
        TextPromptDialog(
            title = stringResource(R.string.game_rename_title),
            initial = game.title,
            confirmLabel = stringResource(R.string.btn_save),
            placeholder = game.exeName,
            validate = { if (it.isBlank()) blankError else null },
            onConfirm = model::rename,
            onDismiss = { renaming = false },
        )
    }
    if (confirmImport) {
        ConfirmDialog(
            title = stringResource(R.string.backup_import_dialog_title),
            message = stringResource(R.string.backup_import_dialog_body, game.title),
            confirmLabel = stringResource(R.string.btn_import_saves),
            danger = true,
            onConfirm = { importLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
            onDismiss = { confirmImport = false },
        )
    }
    if (confirmRemove) {
        val baseRemoveMsg =
            stringResource(
                if (uninstall) R.string.game_uninstall_dialog_body else R.string.game_remove_dialog_body,
            )
        val saveWarn =
            prefix?.takeIf { it.userdataFiles > 0 }?.let {
                "\n\n" + stringResource(R.string.game_remove_saves_hint, Formats.bytes(it.userdataBytes))
            }.orEmpty()
        ConfirmDialog(
            title = stringResource(
                if (uninstall) R.string.game_uninstall_dialog_title else R.string.game_remove_dialog_title,
                game.title,
            ),
            message = baseRemoveMsg + saveWarn,
            detail = game.directory.path,
            confirmLabel = stringResource(if (uninstall) R.string.btn_uninstall else R.string.btn_remove),
            danger = true,
            neutralLabel = if (!game.hidden) stringResource(R.string.game_btn_hide_instead) else null,
            onNeutral = if (!game.hidden) ({ model.setHidden(true) }) else null,
            onConfirm = onRemove,
            onDismiss = { confirmRemove = false },
        )
    }
    when (prefixDanger) {
        PrefixDanger.Reset ->
            ConfirmDialog(
                title = stringResource(R.string.prefix_reset_dialog_title),
                message = stringResource(R.string.prefix_reset_dialog_body),
                confirmLabel = stringResource(R.string.btn_rebuild),
                danger = true,
                onConfirm = model::resetPrefix,
                onDismiss = { prefixDanger = null },
            )
        PrefixDanger.Delete ->
            ConfirmDialog(
                title = stringResource(R.string.prefix_delete_dialog_title),
                message = stringResource(R.string.prefix_delete_dialog_body),
                confirmLabel = stringResource(R.string.btn_delete),
                danger = true,
                onConfirm = model::deletePrefixData,
                onDismiss = { prefixDanger = null },
            )
        null -> Unit
    }
    ArtworkPickerSheet(
        visible = pickingArtwork,
        game = game,
        store = managed?.let { StoreCoverRef(it.pluginId, it.sourceGameId) },
        artwork = artwork,
        onDismiss = { pickingArtwork = false },
    )
    LaunchOptionsSheet(
        visible = launchOptionsOpen,
        game = game,
        managed = managed,
        running = (session as? SessionState.Live)?.session?.gameId == game.id || session is SessionState.Launching,
        canLaunch = ready && session is SessionState.Idle && !updating,
        onDismiss = { launchOptionsOpen = false },
        onPrimaryChanged = model::refreshPreview,
    )
}

private enum class PrefixDanger { Reset, Delete }

/** Screen top padding + the back / overflow row + list spacing: where the stage starts. */
private val DETAIL_HEADER_BAND = 84.dp
private val DETAIL_HEADER_BAND_COMPACT = 66.dp

/** The page stage carries readouts and two rows of actions: never shorter than this. */
private val DETAIL_STAGE_MIN = 292.dp

/** How far the art runs on under the first panels before it has melted into the canvas. */
private val DETAIL_STAGE_BLEED = 96.dp

@Composable
private fun Hero(
    game: Game,
    managed: ManagedGameRecord?,
    artwork: GameArtwork,
    resolved: ResolvedSettings?,
    prefix: PrefixInfo?,
    session: SessionState,
    ready: Boolean,
    updating: Boolean,
    overrideCount: Int,
    recommendedFixCount: Int,
    layout: ScreenLayout,
    stageHeight: Dp,
    artBand: Dp,
    model: GameViewModel,
    onOpenSettings: () -> Unit,
    onOpenLaunchOptions: () -> Unit,
    onOpenLog: (String) -> Unit,
) {
    val gate = rememberLaunchGate()
    val now by rememberNow(periodMillis = 1_000)
    val live = (session as? SessionState.Live)?.session
    val mine = live?.takeIf { it.gameId == game.id }

    val activeTargetLabel =
        remember(managed, game.exeName) {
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

    GameStage(
        game = game,
        artwork = artwork,
        resolved = resolved,
        prefix = prefix,
        running = mine != null,
        wide = layout.wide,
        height = stageHeight,
        artBand = artBand,
        eyebrowTrailing = {
            if (game.hidden) {
                Tag(stringResource(R.string.library_tag_hidden), tone = Tone.Neutral)
            }
            if (recommendedFixCount > 0) {
                Tag(
                    pluralStringResource(R.plurals.game_tag_recommended, recommendedFixCount, recommendedFixCount),
                    tone = Tone.Ok,
                )
            }
        },
        body = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Readout(stringResource(R.string.game_readout_playtime), formatPlaytime(game.playSeconds))
                Readout(
                    stringResource(R.string.game_readout_last),
                    game.lastPlayedAt?.let { formatAgo(it, now) } ?: "—",
                )
                if (mine != null) {
                    Readout(
                        stringResource(R.string.game_readout_current),
                        Formats.clock((now - mine.startedAt) / 1000),
                        tone = Tone.Ok,
                    )
                }
            }
        },
    ) {
        Actions(
            game,
            session,
            ready,
            updating,
            overrideCount,
            wide = layout.wide,
            { target, origin -> gate.request(target, origin) },
            model,
            onOpenSettings,
            onOpenLog,
        )
        Spacer(Modifier.height(10.dp))
        LaunchTargetChip(
            label = stringResource(R.string.launch_options_chip, activeTargetLabel),
            onClick = onOpenLaunchOptions,
        )
    }
}

@Composable
private fun LaunchTargetChip(label: String, onClick: () -> Unit) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.small
    Row(
        modifier =
        Modifier
            .clip(shape)
            .background(colors.surface.copy(alpha = 0.86f))
            .border(1.dp, colors.hairlineStrong, shape)
            .focusableClick(shape, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            Icons.Outlined.SwapHoriz,
            contentDescription = null,
            tint = colors.textMuted,
            modifier = Modifier.size(15.dp),
        )
        Text(
            label,
            style = Amphora.type.monoSmall,
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(
            Icons.Outlined.KeyboardArrowDown,
            contentDescription = null,
            tint = colors.textFaint,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun formatPlaytime(seconds: Long): String {
    if (seconds <= 0L) return "—"
    val mins = seconds / 60L
    return when {
        mins < 1L -> stringResource(R.string.playtime_less_than_min)
        mins < 60L -> stringResource(R.string.playtime_minutes, mins)
        else -> stringResource(R.string.playtime_hours_minutes, mins / 60L, mins % 60L)
    }
}

/** Play + Settings right beside it; or — while this game runs — resume, settings, end, log. */
@Composable
private fun Actions(
    game: Game,
    session: SessionState,
    ready: Boolean,
    updating: Boolean,
    overrideCount: Int,
    wide: Boolean,
    launch: (LaunchTarget, Rect?) -> Unit,
    model: GameViewModel,
    onOpenSettings: () -> Unit,
    onOpenLog: (String) -> Unit,
) {
    val colors = Amphora.colors
    val live = (session as? SessionState.Live)?.session
    var playBounds by remember { mutableStateOf<Rect?>(null) }
    val anchors = LocalAppGraph.current.launcher.anchors
    val settingsLabel =
        if (overrideCount > 0) {
            pluralStringResource(R.plurals.game_btn_settings_count, overrideCount, overrideCount)
        } else {
            stringResource(R.string.game_btn_settings)
        }
    val compactSettingsLabel =
        stringResource(R.string.game_btn_settings) + if (overrideCount > 0) " · $overrideCount" else ""
    if (live != null && live.gameId == game.id) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            AmphoraButton(
                stringResource(R.string.game_btn_resume),
                model::resume,
                kind = ButtonKind.Primary,
                size = ButtonSize.Large,
                icon = Icons.Outlined.PlayArrow,
            )
            AmphoraButton(
                settingsLabel,
                onOpenSettings,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Large,
                icon = Icons.Outlined.Tune,
            )
            AmphoraButton(
                stringResource(R.string.game_btn_end),
                model::end,
                kind = ButtonKind.Danger,
                icon = Icons.Outlined.PowerSettingsNew,
            )
            AmphoraButton(stringResource(R.string.session_btn_log), { onOpenLog(live.id) }, kind = ButtonKind.Ghost)
        }
        return
    }
    if (wide) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            AmphoraButton(
                stringResource(R.string.game_btn_play),
                { launch(LaunchTarget.Play(game), playBounds) },
                modifier = Modifier.launchAnchor(anchors, LaunchTarget.Play(game)) { playBounds = it },
                kind = ButtonKind.Primary,
                size = ButtonSize.Large,
                icon = Icons.Outlined.PlayArrow,
                enabled = ready && session is SessionState.Idle && !updating,
            )
            AmphoraButton(
                settingsLabel,
                onOpenSettings,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Large,
                icon = Icons.Outlined.Tune,
            )
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AmphoraButton(
                stringResource(R.string.game_btn_play),
                { launch(LaunchTarget.Play(game), playBounds) },
                modifier = Modifier.weight(1f).launchAnchor(anchors, LaunchTarget.Play(game)) { playBounds = it },
                kind = ButtonKind.Primary,
                size = ButtonSize.Large,
                icon = Icons.Outlined.PlayArrow,
                enabled = ready && session is SessionState.Idle && !updating,
            )
            AmphoraButton(
                compactSettingsLabel,
                onOpenSettings,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Large,
                icon = Icons.Outlined.Tune,
            )
        }
    }
    val reason =
        when {
            updating -> stringResource(R.string.game_blocked_updating)
            !ready -> stringResource(R.string.game_blocked_runtime)
            live != null -> stringResource(R.string.game_blocked_live, live.title)
            session is SessionState.Launching -> stringResource(R.string.game_blocked_launching, session.title)
            else -> null
        }
    if (reason != null) {
        Text(
            reason,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/**
 * A plugin game's source, in scannable bands: identity (who, branch, build, compatibility),
 * launch option, updates (check, switch branch, verify), and cloud saves.
 */
@Composable
private fun SourcePanel(
    record: ManagedGameRecord,
    gameTitle: String,
    sourceName: String,
    activeInstall: ActiveInstall?,
    updateState: SourceUpdateState,
    running: Boolean,
    onCheckUpdates: () -> Unit,
    onStartAction: (variantId: String, verify: Boolean) -> Unit,
    onControlInstall: (ActiveInstall, Int) -> Unit,
    onRetryInstall: (ActiveInstall) -> Unit,
    cloudSyncSupported: Boolean,
    cloudSyncing: Boolean,
    cloudSyncProgress: CloudSyncProgress?,
    onSyncCloudNow: () -> Unit,
    onToggleCloudAuto: (Boolean) -> Unit,
) {
    val buildLabel = remember(record.buildToken) { formatBuildSummary(record.buildToken) }
    val remote = (updateState as? SourceUpdateState.Loaded)?.remote

    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.game_source_title)) {
            Tag(sourceName, tone = Tone.Accent)
        }
        KeyValueRow(stringResource(R.string.game_source_branch), record.variantId)
        if (buildLabel != null) KeyValueRow(stringResource(R.string.game_source_build), buildLabel)
        Spacer(Modifier.height(6.dp))
        SourceMetadataBadges(
            compatTier = remote?.compatTier?.takeIf { it != CompatTier.UNKNOWN } ?: record.compatTier,
            compatNote = remote?.compatNote ?: record.compatNote,
            controllerSupport =
            remote?.controllerSupport?.takeIf { it != ControllerSupport.UNKNOWN } ?: record.controllerSupport,
            preferDirectTouch = (remote?.preferDirectTouch == true) || record.preferDirectTouch,
        )
        if (activeInstall != null) {
            SourceBand(stringResource(R.string.game_source_updates)) {
                InstallRow(
                    install = activeInstall,
                    title = gameTitle,
                    source = sourceName,
                    onControl = { onControlInstall(activeInstall, it) },
                    onRetry = { onRetryInstall(activeInstall) },
                    onOpenGame = {},
                )
            }
        } else {
            SourceUpdateBand(record, updateState, running, onCheckUpdates, onStartAction)
        }
        if (cloudSyncSupported) {
            CloudSyncBand(
                record = record,
                syncing = cloudSyncing,
                progress = cloudSyncProgress,
                running = running,
                onSyncNow = onSyncCloudNow,
                onToggleAuto = onToggleCloudAuto,
            )
        }
    }
}

/** One titled band of [SourcePanel], set off from the one above by a hairline. */
@Composable
private fun SourceBand(
    label: String,
    trailing: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Spacer(Modifier.height(14.dp))
    Hairline()
    Spacer(Modifier.height(14.dp))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionLabel(label, Modifier.weight(1f))
            trailing()
        }
        content()
    }
}

@Composable
private fun SourceUpdateBand(
    record: ManagedGameRecord,
    updateState: SourceUpdateState,
    running: Boolean,
    onCheckUpdates: () -> Unit,
    onStartAction: (variantId: String, verify: Boolean) -> Unit,
) {
    val colors = Amphora.colors
    val remote = (updateState as? SourceUpdateState.Loaded)?.remote
    val variants = remember(remote) { remote?.variants.orEmpty().filterNotNull() }
    var pickedVariantId by rememberSaveable(record.pluginId, record.sourceGameId, remote) {
        mutableStateOf(remote?.let { preferredVariant(it, record)?.id } ?: record.variantId)
    }
    val selectedVariant = variants.firstOrNull { it.id == pickedVariantId } ?: variants.firstOrNull()
    val action = selectedVariant?.let { variantAction(record, it) }
    val targetVariantId = selectedVariant?.id ?: record.variantId
    SourceBand(
        stringResource(R.string.game_source_updates),
        trailing = {
            when {
                updateState is SourceUpdateState.Failed ->
                    StatusPill(stringResource(R.string.pill_failed), Tone.Danger)
                action == VariantAction.Update ->
                    StatusPill(stringResource(R.string.catalog_status_update), Tone.Accent)
                action == VariantAction.Verify ->
                    StatusPill(stringResource(R.string.catalog_status_current), Tone.Ok)
            }
        },
    ) {
        when (updateState) {
            SourceUpdateState.Checking -> {
                ProgressTrack(null, ticks = false, height = 4.dp)
                Text(
                    stringResource(R.string.game_source_checking),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
            }
            is SourceUpdateState.Failed ->
                Text(
                    stringResource(R.string.game_source_check_failed, updateState.message),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.danger,
                )
            is SourceUpdateState.Loaded ->
                if (variants.size > 1) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        variants.forEach { v ->
                            Chip(
                                label = v.label?.ifBlank { null } ?: v.id,
                                selected = v.id == selectedVariant?.id,
                                onClick = { pickedVariantId = v.id },
                            )
                        }
                    }
                }
            SourceUpdateState.Idle -> Unit
        }
        if (updateState != SourceUpdateState.Checking) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (action == VariantAction.Update) {
                    AmphoraButton(
                        stringResource(R.string.btn_update),
                        { onStartAction(targetVariantId, false) },
                        kind = ButtonKind.Primary,
                        size = ButtonSize.Compact,
                        icon = Icons.Outlined.Download,
                        enabled = !running,
                    )
                }
                AmphoraButton(
                    stringResource(
                        if (updateState ==
                            SourceUpdateState.Idle
                        ) {
                            R.string.btn_check_updates
                        } else {
                            R.string.btn_check_again
                        },
                    ),
                    onCheckUpdates,
                    kind = if (action == VariantAction.Update) ButtonKind.Ghost else ButtonKind.Secondary,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.Refresh,
                )
                AmphoraButton(
                    stringResource(R.string.btn_verify_files),
                    { onStartAction(targetVariantId, true) },
                    kind = ButtonKind.Ghost,
                    size = ButtonSize.Compact,
                    enabled = !running,
                )
            }
        }
    }
}

@Composable
private fun CloudSyncBand(
    record: ManagedGameRecord,
    syncing: Boolean,
    progress: CloudSyncProgress?,
    running: Boolean,
    onSyncNow: () -> Unit,
    onToggleAuto: (Boolean) -> Unit,
) {
    val colors = Amphora.colors
    val dateFmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val attention = record.lastCloudSyncStatus == SyncStatus.CONFLICT || record.cloudPendingUpload
    val statusLine =
        when {
            syncing ->
                if (progress != null && progress.totalBytes > 0L) {
                    val totalFiles = progress.totalFiles.coerceAtLeast(1)
                    pluralStringResource(
                        R.plurals.cloud_sync_progress_detail,
                        totalFiles,
                        progress.doneFiles,
                        totalFiles,
                        Formats.bytes(progress.doneBytes),
                        Formats.bytes(progress.totalBytes),
                    )
                } else {
                    when (progress?.phase) {
                        SyncPhase.DOWNLOADING -> stringResource(R.string.cloud_sync_phase_downloading)
                        SyncPhase.UPLOADING -> stringResource(R.string.cloud_sync_phase_uploading)
                        SyncPhase.COMMITTING -> stringResource(R.string.cloud_sync_phase_committing)
                        else -> stringResource(R.string.cloud_sync_phase_checking)
                    }
                }
            record.cloudPendingUpload -> stringResource(R.string.game_cloud_status_pending)
            record.lastCloudSyncStatus == SyncStatus.CONFLICT -> stringResource(R.string.game_cloud_status_conflict)
            record.lastCloudSyncMs > 0L ->
                stringResource(R.string.game_cloud_status_synced, dateFmt.format(Date(record.lastCloudSyncMs)))
            else -> stringResource(R.string.game_cloud_status_never)
        }
    SourceBand(
        stringResource(R.string.game_cloud_title),
        trailing = {
            when {
                syncing -> StatusPill(stringResource(R.string.pill_syncing), Tone.Accent, pulse = true)
                record.lastCloudSyncStatus == SyncStatus.CONFLICT ->
                    StatusPill(stringResource(R.string.pill_conflict), Tone.Warn)
                record.cloudPendingUpload -> StatusPill(stringResource(R.string.pill_pending), Tone.Warn)
                record.lastCloudSyncMs > 0L -> StatusPill(stringResource(R.string.pill_synced), Tone.Ok)
            }
        },
    ) {
        Text(
            text = statusLine,
            style = MaterialTheme.typography.bodySmall,
            color = if (attention) colors.warn else colors.textMuted,
        )
        if (syncing) {
            val barProgress =
                progress?.takeIf { it.totalBytes > 0L }?.let {
                    (it.doneBytes.toFloat() / it.totalBytes.toFloat()).coerceIn(0f, 1f)
                }
            ProgressTrack(progress = barProgress, ticks = false, height = 4.dp)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            AmphoraButton(
                stringResource(R.string.btn_sync_cloud_now),
                onSyncNow,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.Refresh,
                enabled = !running && !syncing,
            )
            Chip(
                label =
                stringResource(
                    if (record.cloudAutoSync) R.string.game_cloud_auto_on else R.string.game_cloud_auto_off,
                ),
                selected = record.cloudAutoSync,
                onClick = { onToggleAuto(!record.cloudAutoSync) },
            )
        }
    }
}

private fun formatBuildSummary(buildToken: String): String? {
    val clean = buildToken.trim()
    if (clean.isEmpty()) return null
    if (clean.startsWith("b:")) {
        val buildId = clean.removePrefix("b:").substringBefore(';').trim()
        if (buildId.isNotEmpty()) return "build $buildId"
    }
    return clean.take(28)
}

@Composable
private fun Warnings(warnings: List<String>) {
    val colors = Amphora.colors
    Callout(
        stringResource(R.string.game_warnings_title),
        tone = Tone.Warn,
        icon = Icons.Outlined.WarningAmber,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            warnings.forEach { warning ->
                Text(warning, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
            }
        }
    }
}

/** Technical detail on Game detail, folded until asked for; the fold survives navigation. */
@Composable
internal fun GameDisclosure(
    title: String,
    summary: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    iconTint: Color = Amphora.colors.textMuted,
    headerTrailing: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberSaveable(title) { mutableStateOf(false) }
    DisclosurePanel(
        title = title,
        expanded = expanded,
        onToggle = { expanded = !expanded },
        modifier = modifier,
        summary = summary,
        summaryMono = true,
        icon = icon,
        iconTint = iconTint,
        toggleLabel = stringResource(if (expanded) R.string.game_panel_collapse else R.string.game_panel_expand, title),
        headerTrailing = headerTrailing,
        content = content,
    )
}

/** One block of technical detail: a folding row on compact screens, a tile + body on wide ones. */
internal class DetailSection(
    val key: String,
    val title: String,
    val summary: String,
    val icon: ImageVector,
    val iconTint: Color? = null,
    val trailing: @Composable RowScope.() -> Unit = {},
    val content: @Composable ColumnScope.() -> Unit,
)

@Composable
private fun GameDisclosure(section: DetailSection) {
    GameDisclosure(
        title = section.title,
        summary = section.summary,
        icon = section.icon,
        iconTint = section.iconTint ?: Amphora.colors.textMuted,
        headerTrailing = section.trailing,
        content = section.content,
    )
}

/**
 * Wide layout for the detail sections: four equal tiles in one row (no full-width rows with a
 * gulf between title and status), and the chosen section opening full width underneath.
 */
@Composable
private fun DetailTabs(sections: List<DetailSection>) {
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = sections.firstOrNull { it.key == selectedKey }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            sections.forEach { section ->
                DetailTile(
                    section = section,
                    selected = section.key == selectedKey,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                ) { selectedKey = if (selectedKey == section.key) null else section.key }
            }
        }
        AnimatedContent(
            targetState = selected,
            contentKey = { it?.key },
            transitionSpec = {
                (fadeIn(tween(180)) + expandVertically(tween(220))) togetherWith
                    (fadeOut(tween(120)) + shrinkVertically(tween(180)))
            },
            label = "detailBody",
        ) { section ->
            if (section == null) {
                Spacer(Modifier.fillMaxWidth())
            } else {
                Panel(Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            section.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = Amphora.colors.text,
                            modifier = Modifier.weight(1f),
                        )
                        IconAction(
                            Icons.Outlined.Close,
                            stringResource(R.string.game_panel_collapse, section.title),
                            { selectedKey = null },
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    section.content(this)
                }
            }
        }
    }
}

@Composable
private fun DetailTile(section: DetailSection, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.large
    Column(
        modifier
            .clip(shape)
            .background(if (selected) colors.surfaceRaised else colors.surface)
            .border(1.dp, if (selected) colors.accent.copy(alpha = 0.55f) else colors.hairline, shape)
            .focusableClick(shape, onClickLabel = section.title, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            IconTile(section.icon, tint = section.iconTint ?: if (selected) colors.accent else colors.textMuted)
            Text(
                section.title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                section.trailing(this)
                Icon(
                    if (selected) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                    contentDescription = null,
                    tint = if (selected) colors.accent else colors.textFaint,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (section.summary.isNotEmpty()) {
            Text(
                section.summary,
                style = Amphora.type.monoSmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Secondary header actions (artwork, rename, shortcut, hide, and destructive remove at bottom). */
@Composable
private fun GameOverflowMenu(
    canPinShortcut: Boolean,
    hidden: Boolean,
    uninstall: Boolean,
    canRemove: Boolean,
    onChangeArtwork: () -> Unit,
    onPinShortcut: () -> Unit,
    onRename: () -> Unit,
    onToggleHidden: () -> Unit,
    onRemove: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconAction(Icons.Outlined.MoreHoriz, stringResource(R.string.game_more_actions), { open = true })
        AmphoraMenu(expanded = open, onDismiss = { open = false }) {
            AmphoraMenuItem(
                stringResource(R.string.game_action_artwork),
                {
                    open = false
                    onChangeArtwork()
                },
                icon = Icons.Outlined.Image,
            )
            AmphoraMenuItem(
                stringResource(R.string.game_action_rename),
                {
                    open = false
                    onRename()
                },
                icon = Icons.Outlined.DriveFileRenameOutline,
            )
            if (canPinShortcut) {
                AmphoraMenuItem(
                    stringResource(R.string.game_action_shortcut),
                    {
                        open = false
                        onPinShortcut()
                    },
                    icon = Icons.AutoMirrored.Outlined.AddToHomeScreen,
                )
            }
            AmphoraMenuItem(
                stringResource(if (hidden) R.string.game_action_unhide else R.string.game_action_hide),
                {
                    open = false
                    onToggleHidden()
                },
                icon = if (hidden) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
            )
            AmphoraMenuDivider()
            AmphoraMenuItem(
                stringResource(if (uninstall) R.string.btn_uninstall else R.string.btn_remove),
                {
                    open = false
                    onRemove()
                },
                icon = Icons.Outlined.DeleteOutline,
                danger = true,
                enabled = canRemove,
            )
        }
    }
}

/** Combined diagnostics section: executable fingerprint + reload, and effective launch config + copy. */
@Composable
private fun diagnosticsSection(
    game: Game,
    preview: PreviewState,
    onRefresh: () -> Unit,
    onCopy: (String) -> Unit,
): DetailSection {
    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    return DetailSection(
        key = "diagnostics",
        title = stringResource(R.string.game_section_diagnostics),
        summary = "${game.exeName} · ${Formats.bytes(game.exeSize)}",
        icon = Icons.Outlined.Description,
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionLabel(stringResource(R.string.game_section_executable), Modifier.weight(1f))
            AmphoraButton(
                stringResource(R.string.btn_reload),
                onRefresh,
                kind = ButtonKind.Ghost,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.Refresh,
            )
        }
        KeyValueRow(stringResource(R.string.game_kv_file), game.exeName)
        KeyValueRow(stringResource(R.string.game_kv_dir), game.directory.path)
        KeyValueRow(
            stringResource(R.string.game_kv_arch),
            stringResource(
                if (game.arch.native) R.string.game_arch_detail_native else R.string.game_arch_detail_x86,
                game.arch.label,
            ),
        )
        KeyValueRow(stringResource(R.string.game_kv_size), Formats.bytes(game.exeSize))
        KeyValueRow(stringResource(R.string.game_kv_sha256), game.exeSha256)
        KeyValueRow(
            stringResource(R.string.game_kv_appid),
            game.detectedAppId?.toString() ?: stringResource(R.string.game_appid_missing),
        )
        KeyValueRow(stringResource(R.string.game_kv_added), date.format(Date(game.addedAt)), mono = false)
        Spacer(Modifier.height(14.dp))
        Hairline()
        Spacer(Modifier.height(14.dp))
        ConfigSectionContent(game.title, preview, onCopy)
    }
}

/**
 * The game's prefix (13 §3.7): what it takes on disk, and the two ways to
 * start over. Rebuilding keeps `C:\\users`; deleting takes it too.
 */
@Composable
private fun prefixSection(
    game: Game,
    info: PrefixInfo?,
    recommendedRedists: List<RedistRecommendation>,
    installedRedists: Set<String>,
    idle: Boolean,
    onExportSaves: () -> Unit,
    onImportSaves: () -> Unit,
    onReset: () -> Unit,
    onDelete: () -> Unit,
): DetailSection {
    val shared = game.prefixId != game.id
    val pendingRecommended = remember(recommendedRedists, installedRedists) {
        recommendedRedists.filter { it.pack.id !in installedRedists }
    }
    val summary = when {
        info == null -> stringResource(R.string.prefix_summary_measuring)
        info.stale || info.initialized -> Formats.bytes(info.bytes)
        else -> ""
    }
    return DetailSection(
        key = "prefix",
        title = stringResource(R.string.game_section_saves_prefix),
        summary = summary,
        icon = Icons.Outlined.Inventory2,
        trailing = {
            if (pendingRecommended.isNotEmpty()) {
                Tag(stringResource(R.string.redist_recommended_tag), tone = Tone.Ok)
            }
            when {
                info == null -> Unit
                info.stale -> StatusPill(stringResource(R.string.pill_rebuild), Tone.Warn)
                info.initialized -> StatusPill(stringResource(R.string.pill_ready), Tone.Ok)
                else -> StatusPill(stringResource(R.string.pill_not_created), Tone.Neutral)
            }
        },
    ) {
        if (info == null) {
            ProgressTrack(null, ticks = false, height = 4.dp)
        } else {
            PrefixBody(
                game = game,
                info = info,
                shared = shared,
                recommendedRedists = recommendedRedists,
                installedRedists = installedRedists,
                idle = idle,
                onExportSaves = onExportSaves,
                onImportSaves = onImportSaves,
                onReset = onReset,
                onDelete = onDelete,
            )
        }
    }
}

/**
 * Prefix facts and actions beside the runtime-library list when there is room (two columns on
 * a tablet), stacked otherwise, so neither half floats in an empty full-width panel.
 */
@Composable
private fun PrefixBody(
    game: Game,
    info: PrefixInfo,
    shared: Boolean,
    recommendedRedists: List<RedistRecommendation>,
    installedRedists: Set<String>,
    idle: Boolean,
    onExportSaves: () -> Unit,
    onImportSaves: () -> Unit,
    onReset: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = Amphora.colors
    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    val facts: @Composable () -> Unit = {
        Column {
            val baseDesc =
                stringResource(
                    when {
                        info.stale -> R.string.prefix_desc_stale
                        info.initialized -> R.string.prefix_desc_ready
                        else -> R.string.prefix_desc_uninit
                    },
                )
            Text(
                baseDesc + if (shared) stringResource(R.string.prefix_desc_shared, game.prefixId) else "",
                style = MaterialTheme.typography.bodySmall,
                color = if (info.stale) colors.warn else colors.textMuted,
            )
            Spacer(Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Readout(stringResource(R.string.readout_disk_used), Formats.bytes(info.bytes))
                Readout(stringResource(R.string.readout_files), info.files.toString())
                Readout(stringResource(R.string.readout_links), info.links.toString())
                Readout(stringResource(R.string.readout_userdata), Formats.bytes(info.userdataBytes))
            }
            Spacer(Modifier.height(12.dp))
            KeyValueRow(stringResource(R.string.kv_prefix), info.id)
            KeyValueRow(stringResource(R.string.kv_directory), info.dir.path)
            KeyValueRow("C:\\users", info.userdata.path)
            info.record?.let { record ->
                KeyValueRow(stringResource(R.string.kv_recipe), record.recipe)
                KeyValueRow(stringResource(R.string.kv_created), date.format(Date(record.createdAt)), mono = false)
            }
        }
    }
    val redist: @Composable () -> Unit = {
        CommonRedistSection(
            game = game,
            recommended = recommendedRedists,
            installedIds = installedRedists,
            idle = idle,
        )
    }
    val exportButton: @Composable () -> Unit = {
        AmphoraButton(
            stringResource(R.string.btn_export_saves),
            onExportSaves,
            kind = ButtonKind.Secondary,
            size = ButtonSize.Compact,
            icon = Icons.Outlined.Upload,
            enabled = idle,
        )
    }
    val importButton: @Composable () -> Unit = {
        AmphoraButton(
            stringResource(R.string.btn_import_saves),
            onImportSaves,
            kind = ButtonKind.Secondary,
            size = ButtonSize.Compact,
            icon = Icons.Outlined.Download,
            enabled = idle,
        )
    }
    val rebuildButton: @Composable () -> Unit = {
        AmphoraButton(
            stringResource(R.string.btn_rebuild_prefix),
            onReset,
            kind = ButtonKind.Secondary,
            size = ButtonSize.Compact,
            icon = Icons.Outlined.RestartAlt,
            enabled = idle && info.record != null,
        )
    }
    val deleteButton: @Composable () -> Unit = {
        AmphoraButton(
            stringResource(R.string.btn_delete_prefix_saves),
            onDelete,
            kind = ButtonKind.Danger,
            size = ButtonSize.Compact,
            icon = Icons.Outlined.DeleteOutline,
            enabled = idle && (info.record != null || info.userdataFiles > 0),
        )
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val twoColumn = maxWidth >= 760.dp
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (twoColumn) {
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Box(Modifier.weight(1f)) { facts() }
                    Box(Modifier.weight(1f)) { redist() }
                }
            } else {
                facts()
                Hairline()
                redist()
            }
            Hairline()
            if (twoColumn) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FlowRow(
                        Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        exportButton()
                        importButton()
                        rebuildButton()
                    }
                    deleteButton()
                }
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    exportButton()
                    importButton()
                    rebuildButton()
                    deleteButton()
                }
            }
        }
    }
}

@Composable
private fun CommonRedistSection(
    game: Game,
    recommended: List<RedistRecommendation>,
    installedIds: Set<String>,
    idle: Boolean,
) {
    val graph = LocalAppGraph.current
    val colors = Amphora.colors
    val redistState by graph.sdk.redist.state.collectAsStateWithLifecycle()
    val pendingRecommended = remember(recommended, installedIds) {
        recommended.filter { it.pack.id !in installedIds }
    }
    val pendingRecommendedIds = remember(pendingRecommended) { pendingRecommended.map { it.pack.id }.toSet() }
    val packs = remember(game.arch, recommended) {
        val ordered = LinkedHashMap<String, build.amphora.sdk.engine.RedistPackage>()
        recommended.forEach { ordered[it.pack.id] = it.pack }
        RedistCatalog.primaryForArch(game.arch).forEach { ordered.putIfAbsent(it.id, it) }
        ordered.values.toList()
    }
    val activeHere =
        when (val s = redistState) {
            is RedistInstallState.Downloading -> s.gameId == game.id
            is RedistInstallState.Verifying -> s.gameId == game.id
            is RedistInstallState.Launching -> s.gameId == game.id
            else -> false
        }
    val busy =
        redistState is RedistInstallState.Downloading ||
            redistState is RedistInstallState.Verifying ||
            redistState is RedistInstallState.Launching

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionLabel(stringResource(R.string.redist_section_label))
            if (pendingRecommended.isNotEmpty()) {
                Tag(stringResource(R.string.redist_recommended_tag), tone = Tone.Ok)
            }
        }
        Text(
            stringResource(R.string.redist_section_desc),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
        )
        if (pendingRecommended.isNotEmpty()) {
            val names = pendingRecommended.joinToString(", ") { it.pack.shortTitle }
            val hasScript = pendingRecommended.any { r -> r.sources.any { it is RedistSource.InstallScript } }
            val hasFix = pendingRecommended.any { r -> r.sources.any { it is RedistSource.MaintainedFix } }
            val sourceLabel =
                buildList {
                    if (hasScript) add(stringResource(R.string.redist_source_installscript))
                    if (hasFix) add(stringResource(R.string.redist_source_fix))
                }.joinToString(" · ")
            Text(
                stringResource(R.string.redist_recommended_hint, names, sourceLabel),
                style = MaterialTheme.typography.bodySmall,
                color = colors.ok,
            )
        }
        if (activeHere) {
            when (val s = redistState) {
                is RedistInstallState.Downloading -> {
                    Text(
                        stringResource(R.string.redist_downloading, s.pack.shortTitle, Formats.percent(s.progress)),
                        style = Amphora.type.monoSmall,
                        color = colors.textMuted,
                    )
                    ProgressTrack(s.progress, ticks = false, height = 4.dp)
                }
                is RedistInstallState.Verifying -> {
                    Text(
                        stringResource(R.string.redist_verifying, s.pack.shortTitle),
                        style = Amphora.type.monoSmall,
                        color = colors.textMuted,
                    )
                    ProgressTrack(null, ticks = false, height = 4.dp)
                }
                is RedistInstallState.Launching -> {
                    Text(
                        stringResource(R.string.redist_launching, s.pack.shortTitle),
                        style = Amphora.type.monoSmall,
                        color = colors.textMuted,
                    )
                    ProgressTrack(null, ticks = false, height = 4.dp)
                }
                else -> Unit
            }
        }
        Column(Modifier.fillMaxWidth()) {
            packs.forEachIndexed { index, pack ->
                if (index > 0) Hairline()
                val installed = pack.id in installedIds
                val isRec = pack.id in pendingRecommendedIds
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        pack.shortTitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (installed) {
                        Tag(stringResource(R.string.redist_installed_tag), tone = Tone.Ok)
                    } else {
                        Text(Formats.bytes(pack.size), style = Amphora.type.monoSmall, color = colors.textFaint)
                    }
                    AmphoraButton(
                        stringResource(if (installed) R.string.btn_reinstall else R.string.btn_install),
                        { graph.installRedist(game, pack) },
                        kind = when {
                            isRec -> ButtonKind.Primary
                            installed -> ButtonKind.Ghost
                            else -> ButtonKind.Secondary
                        },
                        size = ButtonSize.Compact,
                        icon = if (installed) Icons.Outlined.Refresh else Icons.Outlined.Download,
                        enabled = idle && !busy,
                    )
                }
            }
        }
    }
}
