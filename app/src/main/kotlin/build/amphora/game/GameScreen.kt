package build.amphora.game

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AddToHomeScreen
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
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
import build.amphora.library.SessionHints
import build.amphora.library.SpotlightBackdrop
import build.amphora.library.StoreCoverRef
import build.amphora.library.rememberGameArtwork
import build.amphora.library.rememberStageScroll
import build.amphora.library.spotlightStageHeight
import build.amphora.plugin.CompatTier
import build.amphora.plugin.ControllerSupport
import build.amphora.plugin.GameVariant
import build.amphora.plugin.SyncPhase
import build.amphora.plugin.SyncStatus
import build.amphora.plugin.host.ActiveInstall
import build.amphora.plugin.host.CloudSyncProgress
import build.amphora.plugin.host.ManagedGameRecord
import build.amphora.plugins.DownloadsEntry
import build.amphora.plugins.InstallRow
import build.amphora.plugins.SourceMetadataBadges
import build.amphora.plugins.VariantAction
import build.amphora.plugins.preferredVariant
import build.amphora.plugins.rememberPluginIcon
import build.amphora.plugins.variantAction
import build.amphora.sdk.container.PrefixInfo
import build.amphora.sdk.engine.RedistCatalog
import build.amphora.sdk.engine.RedistInstallState
import build.amphora.sdk.engine.RedistRecommendation
import build.amphora.sdk.engine.RedistSource
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionState
import build.amphora.sdk.settings.ResolvedSetting
import build.amphora.sdk.settings.ResolvedSettings
import build.amphora.sdk.settings.ValueSource
import build.amphora.settings.display
import build.amphora.shell.ConfirmDialog
import build.amphora.shell.ContentMaxWidth
import build.amphora.shell.Screen
import build.amphora.shell.ScreenLayout
import build.amphora.shell.TextPromptDialog
import build.amphora.shell.launchAnchor
import build.amphora.shell.quickActionTarget
import build.amphora.shell.rememberCopier
import build.amphora.shell.rememberLaunchGate
import build.amphora.shell.rememberNow
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraMenu
import build.amphora.ui.components.AmphoraMenuDivider
import build.amphora.ui.components.AmphoraMenuItem
import build.amphora.ui.components.AmphoraSideSheet
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.Callout
import build.amphora.ui.components.Chip
import build.amphora.ui.components.DisclosurePanel
import build.amphora.ui.components.EmptyState
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.IconAction
import build.amphora.ui.components.IconTile
import build.amphora.ui.components.InlineDisclosure
import build.amphora.ui.components.KeyValueRow
import build.amphora.ui.components.Panel
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.Readout
import build.amphora.ui.components.SectionHeader
import build.amphora.ui.components.SectionLabel
import build.amphora.ui.components.SourceMark
import build.amphora.ui.components.StatusPill
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.components.defaultCoverPalette
import build.amphora.ui.components.focusableClick
import build.amphora.ui.components.verticalScrollEdgeFade
import build.amphora.ui.format.Formats
import build.amphora.ui.format.formatAgo
import build.amphora.ui.theme.Amphora
import build.amphora.ui.theme.overlineCase
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun GameScreen(
    id: String,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLog: (String) -> Unit,
    onOpenRecommendedSettings: () -> Unit = onOpenSettings,
) {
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
                onOpenRecommendedSettings = onOpenRecommendedSettings,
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
    onOpenRecommendedSettings: () -> Unit,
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
    val outdatedRedists by model.outdatedRedists.collectAsStateWithLifecycle()
    val managed by model.managed.collectAsStateWithLifecycle()
    val activeInstall by model.activeInstall.collectAsStateWithLifecycle()
    val sourceName by model.sourceName.collectAsStateWithLifecycle()
    val sourcePackage by model.sourcePackage.collectAsStateWithLifecycle()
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
    // One side sheet at a time: a single Back stack, never two sheets fighting over focus mid-exit.
    var sheet by rememberSaveable { mutableStateOf<DetailSheet?>(null) }
    var overflowOpen by remember { mutableStateOf(false) }
    val recommendedFixes by model.recommendedFixes.collectAsStateWithLifecycle()
    val startingSource by model.startingSourceAction.collectAsStateWithLifecycle()
    val failedInstall by model.failedInstall.collectAsStateWithLifecycle()
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var confirmImport by rememberSaveable { mutableStateOf(false) }
    var prefixDanger by rememberSaveable { mutableStateOf<PrefixDanger?>(null) }

    val showQuickExitBanner by produceState(initialValue = false, ended?.id, game.exePath) {
        val e = ended
        val hasCpuCap =
            e != null && e.reachedDesktop && e.problem == null &&
                runCatching { graph.sdk.logs.tail(e.id) }
                    .getOrNull()
                    ?.joinToString("\n")
                    ?.let(SessionHints::extractOemCpuCap) != null
        value =
            e != null &&
            (
                !e.reachedDesktop ||
                    e.problem != null ||
                    hasCpuCap ||
                    GameExeScanner.quickExitSuggested(e, game, graph.sdk.library::inspect)
                )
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
    val artwork = rememberGameArtwork(game, managed?.let { StoreCoverRef(it.pluginId, it.sourceGameId) }, stage = true)
    val listState = rememberLazyListState()
    val density = LocalDensity.current

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth < 600.dp
        val headerBand = if (compact) DETAIL_HEADER_BAND_COMPACT else DETAIL_HEADER_BAND
        val contentWidth = minOf(maxWidth, ContentMaxWidth) - (if (compact) 24.dp else 56.dp)
        val stageHeight = spotlightStageHeight(contentWidth).coerceAtLeast(DETAIL_STAGE_MIN)
        val artBand = maxWidth * 0.40f - 30.dp
        val stage = rememberStageScroll(listState, "hero", with(density) { headerBand.toPx() })
        // The same full-bleed stage as the home spotlight: opening a game keeps its art on screen.
        SpotlightBackdrop(
            game = game,
            artwork = artwork,
            height = headerBand + (if (compact) artBand + 140.dp else stageHeight) + DETAIL_STAGE_BLEED,
            headerBand = headerBand,
            stage = stage,
        )
        Screen(
            title = game.title,
            state = listState,
            // The header is the way back only; the game's own actions sit with Play.
            header = {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconAction(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.nav_back), onBack)
                    Spacer(Modifier.weight(1f))
                    DownloadsEntry()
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
                    onOpenLaunchOptions = { sheet = DetailSheet.LaunchOptions },
                    onOpenLog = onOpenLog,
                    onOpenRecommended = { sheet = DetailSheet.RecommendedFixes },
                    onOpenOverflow = { overflowOpen = true },
                    overflow = {
                        GameOverflowMenu(
                            open = overflowOpen,
                            onOpenChange = { overflowOpen = it },
                            canPinShortcut = canPinShortcut,
                            hidden = game.hidden,
                            uninstall = uninstall,
                            canRemove = session is SessionState.Idle && !updating,
                            onChangeArtwork = { sheet = DetailSheet.Artwork },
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
                    },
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
                        onSwitchExecutable = { sheet = DetailSheet.LaunchOptions },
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
                        sourcePackage = sourcePackage,
                        activeInstall = activeInstall,
                        failedInstall = failedInstall,
                        startingAction = startingSource,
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

            item(key = "saves") {
                SavesPanel(
                    game = game,
                    info = prefix,
                    pendingRedists = remember(recommendedRedists, installedRedists, outdatedRedists) {
                        recommendedRedists.filter { it.pack.id !in installedRedists || it.pack.id in outdatedRedists }
                    },
                    idle = session is SessionState.Idle && !backupBusy,
                    onExportSaves = { exportLauncher.launch(GameBackup.suggestArchiveName(game.title)) },
                    onImportSaves = { confirmImport = true },
                    onOpenRedist = { sheet = DetailSheet.Redist },
                    onReset = { prefixDanger = PrefixDanger.Reset },
                    onDelete = { prefixDanger = PrefixDanger.Delete },
                )
            }
            item(key = "diagnostics") {
                DiagnosticsRow(game = game, onOpen = { sheet = DetailSheet.Diagnostics })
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
        visible = sheet == DetailSheet.Artwork,
        game = game,
        store = managed?.let { StoreCoverRef(it.pluginId, it.sourceGameId) },
        artwork = artwork,
        onDismiss = { sheet = null },
    )
    LaunchOptionsSheet(
        visible = sheet == DetailSheet.LaunchOptions,
        game = game,
        managed = managed,
        running = (session as? SessionState.Live)?.session?.gameId == game.id || session is SessionState.Launching,
        canLaunch = ready && session is SessionState.Idle && !updating,
        onDismiss = { sheet = null },
        onPrimaryChanged = model::refreshPreview,
    )
    RecommendedFixesSheet(
        visible = sheet == DetailSheet.RecommendedFixes,
        fixes = recommendedFixes,
        onAdjust = {
            sheet = null
            onOpenRecommendedSettings()
        },
        onDismiss = { sheet = null },
    )
    RedistSideSheet(
        visible = sheet == DetailSheet.Redist,
        game = game,
        recommended = recommendedRedists,
        installedIds = installedRedists,
        outdatedIds = outdatedRedists,
        idle = session is SessionState.Idle && !backupBusy,
        onDismiss = { sheet = null },
    )
    DiagnosticsSideSheet(
        visible = sheet == DetailSheet.Diagnostics,
        game = game,
        preview = preview,
        onRefresh = model::refresh,
        onCopy = { copy(configLabel, it) },
        onDismiss = { sheet = null },
    )
}

/** The game page's side sheets; [GameContent] shows at most one. */
private enum class DetailSheet { LaunchOptions, Artwork, RecommendedFixes, Redist, Diagnostics }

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
    onOpenRecommended: () -> Unit,
    onOpenOverflow: () -> Unit,
    overflow: @Composable () -> Unit,
) {
    val gate = rememberLaunchGate()
    val live = (session as? SessionState.Live)?.session
    val mine = live?.takeIf { it.gameId == game.id }
    // Seconds tick only while this game runs (the session clock); idle, "last played" needs minutes.
    val now by rememberNow(periodMillis = if (mine != null) 1_000 else 60_000)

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
                RecommendedFixesPill(recommendedFixCount, onOpenRecommended)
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
            onOpenOverflow,
            overflow,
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
    onOpenOverflow: () -> Unit,
    overflow: @Composable () -> Unit,
) {
    val colors = Amphora.colors
    val context = LocalContext.current
    val runtimeState by model.runtimeState.collectAsStateWithLifecycle()
    val live = (session as? SessionState.Live)?.session
    val canInstallRuntime =
        !ready && !updating && session is SessionState.Idle &&
            (runtimeState is RuntimeState.Missing || runtimeState is RuntimeState.Failed)
    val installRuntimeLabel =
        when (val rs = runtimeState) {
            is RuntimeState.Missing ->
                when {
                    rs.sideloaded -> stringResource(R.string.runtime_btn_install_sideload)
                    rs.downloaded > 0L -> stringResource(R.string.runtime_btn_resume_download)
                    else -> stringResource(R.string.game_btn_install_runtime)
                }
            is RuntimeState.Failed -> stringResource(R.string.game_btn_install_runtime)
            else -> stringResource(R.string.game_btn_play)
        }
    // Gamepad X on any of the game's buttons opens "more", as on the home spotlight.
    val rowModifier = Modifier.quickActionTarget(onOpenOverflow)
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
            rowModifier,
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
            overflow()
        }
        return
    }
    if (wide) {
        FlowRow(
            rowModifier,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (canInstallRuntime) {
                AmphoraButton(
                    installRuntimeLabel,
                    model::installRuntime,
                    kind = ButtonKind.Primary,
                    size = ButtonSize.Large,
                    icon = Icons.Outlined.Download,
                )
            } else {
                AmphoraButton(
                    stringResource(R.string.game_btn_play),
                    { launch(LaunchTarget.Play(game), playBounds) },
                    modifier = Modifier.launchAnchor(anchors, LaunchTarget.Play(game)) { playBounds = it },
                    kind = ButtonKind.Primary,
                    size = ButtonSize.Large,
                    icon = Icons.Outlined.PlayArrow,
                    enabled = ready && session is SessionState.Idle && !updating,
                )
            }
            AmphoraButton(
                settingsLabel,
                onOpenSettings,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Large,
                icon = Icons.Outlined.Tune,
            )
            overflow()
        }
    } else {
        Row(
            rowModifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (canInstallRuntime) {
                AmphoraButton(
                    installRuntimeLabel,
                    model::installRuntime,
                    modifier = Modifier.weight(1f),
                    kind = ButtonKind.Primary,
                    size = ButtonSize.Large,
                    icon = Icons.Outlined.Download,
                )
            } else {
                AmphoraButton(
                    stringResource(R.string.game_btn_play),
                    { launch(LaunchTarget.Play(game), playBounds) },
                    modifier = Modifier.weight(1f).launchAnchor(anchors, LaunchTarget.Play(game)) { playBounds = it },
                    kind = ButtonKind.Primary,
                    size = ButtonSize.Large,
                    icon = Icons.Outlined.PlayArrow,
                    enabled = ready && session is SessionState.Idle && !updating,
                )
            }
            AmphoraButton(
                compactSettingsLabel,
                onOpenSettings,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Large,
                icon = Icons.Outlined.Tune,
            )
            overflow()
        }
    }
    val reason =
        when {
            updating -> stringResource(R.string.game_blocked_updating)
            !ready ->
                when (val rs = runtimeState) {
                    is RuntimeState.Working ->
                        stringResource(
                            R.string.game_runtime_working,
                            stringResource(rs.phase.labelRes),
                            (rs.fraction * 100).toInt(),
                        )
                    is RuntimeState.Failed -> rs.error.message(context)
                    is RuntimeState.Missing -> stringResource(R.string.game_blocked_runtime)
                    RuntimeState.Checking, is RuntimeState.Ready -> null
                }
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
    sourcePackage: String?,
    activeInstall: ActiveInstall?,
    failedInstall: ActiveInstall?,
    startingAction: SourceAction?,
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
    val variants = remember(remote) { remote?.variants.orEmpty().filterNotNull() }
    // The player's branch pick outlives a re-check (a fresh `remote`); unpicked, the installed one.
    var pickedVariantId by rememberSaveable(record.pluginId, record.sourceGameId) { mutableStateOf<String?>(null) }
    val selectedVariant =
        variants.firstOrNull { it.id == pickedVariantId } ?: remote?.let { preferredVariant(it, record) }
    val busy = updateState == SourceUpdateState.Checking || startingAction != null

    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.game_source_title)) {
            rememberPluginIcon(sourcePackage)?.let {
                SourceMark(sourceName, it, size = 20.dp, shape = RoundedCornerShape(5.dp))
                Spacer(Modifier.width(6.dp))
            }
            Tag(sourceName, tone = Tone.Accent)
        }
        if (variants.size > 1 && activeInstall == null) {
            // One row once the source has answered: the branch as a picker, the installed build beside it.
            BranchSelector(
                variants = variants,
                selectedId = selectedVariant?.id,
                installedId = record.variantId,
                build = buildLabel,
                enabled = !busy,
                onSelect = { pickedVariantId = it },
            )
        } else {
            val branchLabel = variants.firstOrNull { it.id == record.variantId }?.label?.ifBlank { null }
            KeyValueRow(
                stringResource(R.string.game_source_branch),
                branchLabel ?: record.variantId,
                labelWidth = SOURCE_LABEL_WIDTH,
            )
            if (buildLabel != null) {
                KeyValueRow(stringResource(R.string.game_source_build), buildLabel, labelWidth = SOURCE_LABEL_WIDTH)
            }
        }
        Spacer(Modifier.height(6.dp))
        SourceMetadataBadges(
            compatTier = remote?.compatTier?.takeIf { it != CompatTier.UNKNOWN } ?: record.compatTier,
            compatNote = remote?.compatNote ?: record.compatNote,
            controllerSupport =
            remote?.controllerSupport?.takeIf { it != ControllerSupport.UNKNOWN } ?: record.controllerSupport,
            preferDirectTouch = (remote?.preferDirectTouch == true) || record.preferDirectTouch,
        )
        val shownInstall = activeInstall ?: failedInstall?.takeIf { startingAction == null }
        if (shownInstall != null) {
            SourceBand(stringResource(R.string.game_source_updates)) {
                InstallRow(
                    install = shownInstall,
                    title = gameTitle,
                    source = sourceName,
                    onControl = { onControlInstall(shownInstall, it) },
                    onRetry = { onRetryInstall(shownInstall) },
                    // Already on this game's page: no "open game" button that goes nowhere.
                    onOpenGame = null,
                )
            }
        } else {
            SourceUpdateBand(
                record,
                updateState,
                selectedVariant,
                startingAction,
                running,
                onCheckUpdates,
                onStartAction,
            )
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

/** The label column of [SourcePanel]'s facts. */
private val SOURCE_LABEL_WIDTH = 72.dp

/**
 * Updates for a plugin game: check, then update (same branch, newer build), switch branch, or
 * verify. The buttons stay put while checking or starting (the band only grows a status line),
 * so nothing under a finger moves; a calm line always says where the check landed.
 */
@Composable
private fun SourceUpdateBand(
    record: ManagedGameRecord,
    updateState: SourceUpdateState,
    selectedVariant: GameVariant?,
    starting: SourceAction?,
    running: Boolean,
    onCheckUpdates: () -> Unit,
    onStartAction: (variantId: String, verify: Boolean) -> Unit,
) {
    val colors = Amphora.colors
    val action = selectedVariant?.let { variantAction(record, it) }
    val switching = action == VariantAction.Update && selectedVariant.id != record.variantId
    val targetVariantId = selectedVariant?.id ?: record.variantId
    val checking = updateState == SourceUpdateState.Checking
    val busy = checking || starting != null
    SourceBand(
        stringResource(R.string.game_source_updates),
        trailing = {
            when {
                updateState is SourceUpdateState.Failed ->
                    StatusPill(stringResource(R.string.pill_failed), Tone.Danger)
                switching -> StatusPill(stringResource(R.string.game_source_switch_branch), Tone.Info)
                action == VariantAction.Update ->
                    StatusPill(stringResource(R.string.catalog_status_update), Tone.Accent)
                action == VariantAction.Verify ->
                    StatusPill(stringResource(R.string.catalog_status_current), Tone.Ok)
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().animateContentSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (busy) ProgressTrack(null, ticks = false, height = 3.dp)
            val status = when {
                starting == SourceAction.Verify -> stringResource(R.string.game_source_starting_verify)
                starting == SourceAction.Update -> stringResource(R.string.game_source_starting_update)
                checking -> stringResource(R.string.game_source_checking)
                updateState is SourceUpdateState.Failed ->
                    stringResource(R.string.game_source_check_failed, updateState.message)
                updateState is SourceUpdateState.Loaded -> when {
                    selectedVariant == null -> stringResource(R.string.game_source_no_variants)
                    switching -> stringResource(
                        R.string.game_source_switch_detail,
                        selectedVariant.label?.ifBlank { null } ?: selectedVariant.id,
                    )
                    action == VariantAction.Update -> stringResource(
                        R.string.game_source_update_detail,
                        selectedVariant.buildToken?.let(::formatBuildSummary) ?: selectedVariant.id,
                    )
                    else -> stringResource(R.string.game_source_up_to_date)
                }
                else -> null
            }
            if (status != null) {
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (updateState is SourceUpdateState.Failed && !busy) colors.danger else colors.textMuted,
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (action == VariantAction.Update) {
                AmphoraButton(
                    stringResource(if (switching) R.string.game_source_switch_branch else R.string.btn_update),
                    { onStartAction(targetVariantId, false) },
                    kind = ButtonKind.Primary,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.Download,
                    enabled = !running && !busy,
                )
            }
            AmphoraButton(
                stringResource(
                    when {
                        checking -> R.string.game_source_checking_short
                        updateState == SourceUpdateState.Idle -> R.string.btn_check_updates
                        else -> R.string.btn_check_again
                    },
                ),
                onCheckUpdates,
                kind = if (action == VariantAction.Update) ButtonKind.Ghost else ButtonKind.Secondary,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.Refresh,
                enabled = !busy,
            )
            AmphoraButton(
                stringResource(R.string.btn_verify_files),
                { onStartAction(targetVariantId, true) },
                kind = ButtonKind.Secondary,
                size = ButtonSize.Compact,
                enabled = !running && !busy,
            )
        }
    }
}

/**
 * "Branch [<label> ▾]  build N": an anchored menu of the source's variants (the installed one
 * marked), with the installed [build] beside it, laid out on [SourcePanel]'s fact columns.
 */
@Composable
private fun BranchSelector(
    variants: List<GameVariant>,
    selectedId: String?,
    installedId: String,
    build: String?,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    val colors = Amphora.colors
    var open by remember { mutableStateOf(false) }
    val label: (GameVariant) -> String = { v -> v.label?.ifBlank { null } ?: v.id }
    val selected = variants.firstOrNull { it.id == selectedId }
    Row(
        Modifier.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(R.string.game_source_branch),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textMuted,
            modifier = Modifier.width(SOURCE_LABEL_WIDTH),
        )
        Box {
            AmphoraButton(
                selected?.let(label) ?: "—",
                { open = true },
                kind = ButtonKind.Secondary,
                size = ButtonSize.Compact,
                enabled = enabled,
                trailingIcon = Icons.Outlined.KeyboardArrowDown,
            )
            AmphoraMenu(expanded = open, onDismiss = { open = false }) {
                variants.forEach { v ->
                    AmphoraMenuItem(
                        if (v.id == installedId) {
                            stringResource(R.string.game_source_branch_installed, label(v))
                        } else {
                            label(v)
                        },
                        {
                            open = false
                            onSelect(v.id)
                        },
                        selected = v.id == selectedId,
                    )
                }
            }
        }
        if (build != null) {
            Text(build, style = Amphora.type.mono, color = colors.textMuted, maxLines = 1)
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

/**
 * The stage's "N recommended settings applied" badge, as a button: it opens the list of what was
 * applied and why, so a maintained fix is never a silent tag.
 */
@Composable
private fun RecommendedFixesPill(count: Int, onClick: () -> Unit) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.small
    Row(
        Modifier
            .clip(shape)
            .background(colors.ok.copy(alpha = 0.12f))
            .border(1.dp, colors.ok.copy(alpha = 0.45f), shape)
            .focusableClick(shape, onClick = onClick)
            .padding(start = 8.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            pluralStringResource(R.plurals.game_tag_recommended, count, count),
            style = Amphora.type.overline,
            color = colors.ok,
            maxLines = 1,
        )
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.ok,
            modifier = Modifier.size(14.dp),
        )
    }
}

/**
 * Saves and container, flat: status and sizes, the save actions and runtime libraries up front,
 * the prefix's facts and its two ways to start over (13 §3.7: rebuilding keeps `C:\\users`,
 * deleting takes it too) one quiet fold below.
 */
@Composable
private fun SavesPanel(
    game: Game,
    info: PrefixInfo?,
    pendingRedists: List<RedistRecommendation>,
    idle: Boolean,
    onExportSaves: () -> Unit,
    onImportSaves: () -> Unit,
    onOpenRedist: () -> Unit,
    onReset: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = Amphora.colors
    var maintenanceOpen by rememberSaveable(game.id) { mutableStateOf(false) }
    Panel(Modifier.fillMaxWidth().animateContentSize()) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                stringResource(R.string.game_section_saves_prefix),
                style = MaterialTheme.typography.titleMedium,
                color = colors.text,
                modifier = Modifier.weight(1f),
            )
            when {
                info == null -> Unit
                info.stale -> StatusPill(stringResource(R.string.pill_rebuild), Tone.Info)
                info.initialized -> StatusPill(stringResource(R.string.pill_ready), Tone.Ok)
                else -> StatusPill(stringResource(R.string.pill_not_created), Tone.Neutral)
            }
        }
        Spacer(Modifier.height(10.dp))
        if (info == null) {
            ProgressTrack(null, ticks = false, height = 4.dp)
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Readout(stringResource(R.string.readout_userdata), Formats.bytes(info.userdataBytes))
                Readout(stringResource(R.string.readout_disk_used), Formats.bytes(info.bytes))
            }
        }
        if (pendingRedists.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(
                    R.string.game_saves_redist_hint,
                    pendingRedists.joinToString(", ") { it.pack.shortTitle },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.ok,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(12.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AmphoraButton(
                stringResource(R.string.btn_export_saves),
                onExportSaves,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.Upload,
                enabled = idle,
            )
            AmphoraButton(
                stringResource(R.string.btn_import_saves),
                onImportSaves,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.Download,
                enabled = idle,
            )
            AmphoraButton(
                stringResource(R.string.redist_section_label),
                onOpenRedist,
                kind = if (pendingRedists.isNotEmpty()) ButtonKind.Primary else ButtonKind.Secondary,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.Inventory2,
                badge = pendingRedists.size,
                badgeDescription = pluralStringResource(
                    R.plurals.game_redist_badge_description,
                    pendingRedists.size,
                    pendingRedists.size,
                ),
            )
        }
        if (info != null) {
            Spacer(Modifier.height(10.dp))
            InlineDisclosure(
                label = stringResource(R.string.game_saves_maintenance),
                expanded = maintenanceOpen,
                onToggle = { maintenanceOpen = !maintenanceOpen },
            ) {
                PrefixFacts(game, info)
                Spacer(Modifier.height(10.dp))
                Hairline()
                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AmphoraButton(
                        stringResource(R.string.btn_rebuild_prefix),
                        onReset,
                        kind = ButtonKind.Danger,
                        size = ButtonSize.Compact,
                        icon = Icons.Outlined.RestartAlt,
                        enabled = idle && info.record != null,
                    )
                    AmphoraButton(
                        stringResource(R.string.btn_delete_prefix_saves),
                        onDelete,
                        kind = ButtonKind.Danger,
                        size = ButtonSize.Compact,
                        icon = Icons.Outlined.DeleteOutline,
                        enabled = idle && (info.record != null || info.userdataFiles > 0),
                    )
                }
            }
        }
    }
}

@Composable
private fun PrefixFacts(game: Game, info: PrefixInfo) {
    val colors = Amphora.colors
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val shared = game.prefixId != game.id
    val baseDesc = stringResource(
        when {
            info.stale -> R.string.prefix_desc_stale
            info.initialized -> R.string.prefix_desc_ready
            else -> R.string.prefix_desc_uninit
        },
    )
    Text(
        baseDesc + if (shared) stringResource(R.string.prefix_desc_shared, game.prefixId) else "",
        style = MaterialTheme.typography.bodySmall,
        color = colors.textMuted,
    )
    Spacer(Modifier.height(6.dp))
    SelectionContainer {
        Column {
            KeyValueRow(stringResource(R.string.readout_files), info.files.toString(), labelWidth = DETAIL_LABEL_WIDTH)
            KeyValueRow(stringResource(R.string.readout_links), info.links.toString(), labelWidth = DETAIL_LABEL_WIDTH)
            KeyValueRow(stringResource(R.string.kv_prefix), info.id, labelWidth = DETAIL_LABEL_WIDTH)
            KeyValueRow(stringResource(R.string.kv_directory), info.dir.path, labelWidth = DETAIL_LABEL_WIDTH)
            KeyValueRow("C:\\users", info.userdata.path, labelWidth = DETAIL_LABEL_WIDTH)
            info.record?.let { record ->
                KeyValueRow(stringResource(R.string.kv_recipe), record.recipe, labelWidth = DETAIL_LABEL_WIDTH)
                KeyValueRow(
                    stringResource(R.string.kv_created),
                    date.format(Date(record.createdAt)),
                    mono = false,
                    labelWidth = DETAIL_LABEL_WIDTH,
                )
            }
        }
    }
}

/** The label column of the detail page's key/value facts, so values line up down a sheet. */
private val DETAIL_LABEL_WIDTH = 88.dp

/**
 * Files and diagnostics, one compact row with one affordance: the executable at a glance, the full
 * readout (and its reload) a tap away.
 */
@Composable
private fun DiagnosticsRow(game: Game, onOpen: () -> Unit) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.large
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.hairline, shape)
            .focusableClick(shape, onClickLabel = stringResource(R.string.game_section_diagnostics), onClick = onOpen)
            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        IconTile(Icons.Outlined.Description, tint = colors.textMuted)
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.game_section_diagnostics),
                style = MaterialTheme.typography.titleSmall,
                color = colors.text,
                maxLines = 1,
            )
            Text(
                "${game.exeName} · ${Formats.bytes(game.exeSize)}",
                style = Amphora.type.monoSmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.textMuted,
            modifier = Modifier.size(18.dp),
        )
    }
}

/** A detail sheet's title row: what it is, an optional one-line summary, [actions] and close. */
@Composable
private fun SheetHeader(
    title: String,
    summary: String?,
    onDismiss: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val colors = Amphora.colors
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = colors.text)
            if (summary != null) Text(summary, style = Amphora.type.monoSmall, color = colors.textMuted)
        }
        actions()
        IconAction(Icons.Outlined.Close, stringResource(R.string.btn_close), onDismiss)
    }
    Spacer(Modifier.height(12.dp))
    Hairline()
}

/** Every maintained fix applied to this game: the setting, its value, why, and where it comes from. */
@Composable
private fun RecommendedFixesSheet(
    visible: Boolean,
    fixes: List<ResolvedSetting>,
    onAdjust: () -> Unit,
    onDismiss: () -> Unit,
) {
    AmphoraSideSheet(visible = visible, onDismiss = onDismiss, width = if (Amphora.compact) null else 420.dp) {
        val colors = Amphora.colors
        val androidContext = LocalContext.current
        val applied = fixes.count { it.source is ValueSource.Fix }
        SheetHeader(
            stringResource(R.string.game_fixes_sheet_title),
            pluralStringResource(R.plurals.game_tag_recommended, applied, applied),
            onDismiss,
        )
        val scroll = rememberScrollState()
        Column(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScrollEdgeFade(scroll)
                .verticalScroll(scroll)
                .padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // One maintained fix often sets several settings for the same reason: say why once per fix.
            val groups = fixes.filter { it.fix != null }.groupBy { it.fix!!.reason to it.fix!!.source }
            groups.entries.forEachIndexed { index, (key, items) ->
                if (index > 0) Hairline()
                val (reason, source) = key
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items.forEach { item ->
                        val recommended = item.fix!!.values[item.spec.id] ?: item.value
                        val overridden = item.source !is ValueSource.Fix
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    item.spec.doc.title(androidContext),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = colors.text,
                                    modifier = Modifier.weight(1f),
                                )
                                Tag(
                                    display(item, recommended),
                                    tone = if (overridden) Tone.Neutral else Tone.Ok,
                                )
                            }
                            if (overridden) {
                                Text(
                                    stringResource(R.string.game_fix_overridden, display(item, item.value)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.info,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(reason, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                    Text(
                        stringResource(R.string.game_fix_source, source),
                        style = Amphora.type.monoSmall,
                        color = colors.textFaint,
                    )
                }
            }
        }
        Hairline()
        Spacer(Modifier.height(12.dp))
        AmphoraButton(
            stringResource(R.string.game_fixes_adjust),
            onAdjust,
            kind = ButtonKind.Secondary,
            icon = Icons.Outlined.Tune,
        )
    }
}

/** The common runtime libraries for this game, recommended ones first, each installable in the prefix. */
@Composable
private fun RedistSideSheet(
    visible: Boolean,
    game: Game,
    recommended: List<RedistRecommendation>,
    installedIds: Set<String>,
    outdatedIds: Set<String>,
    idle: Boolean,
    onDismiss: () -> Unit,
) {
    AmphoraSideSheet(visible = visible, onDismiss = onDismiss, width = if (Amphora.compact) null else 440.dp) {
        SheetHeader(stringResource(R.string.redist_section_label), null, onDismiss)
        val scroll = rememberScrollState()
        Column(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScrollEdgeFade(scroll)
                .verticalScroll(scroll)
                .padding(top = 12.dp, bottom = 16.dp),
        ) {
            CommonRedistSection(
                game = game,
                recommended = recommended,
                installedIds = installedIds,
                outdatedIds = outdatedIds,
                idle = idle,
            )
        }
    }
}

/**
 * Everything the launch is made of: the executable's fingerprint, then the effective command,
 * desktop and overrides, with the engine's static defaults folded away. Selectable as one block;
 * Copy uses the same formatter as the text shown.
 */
@Composable
private fun DiagnosticsSideSheet(
    visible: Boolean,
    game: Game,
    preview: PreviewState,
    onRefresh: () -> Unit,
    onCopy: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AmphoraSideSheet(visible = visible, onDismiss = onDismiss, width = if (Amphora.compact) null else 520.dp) {
        val date = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
        SheetHeader(
            stringResource(R.string.game_section_diagnostics),
            "${game.exeName} · ${Formats.bytes(game.exeSize)}",
            onDismiss,
        ) {
            AmphoraButton(
                stringResource(R.string.btn_reload),
                onRefresh,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.Refresh,
            )
        }
        val scroll = rememberScrollState()
        Column(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScrollEdgeFade(scroll)
                .verticalScroll(scroll)
                .padding(top = 12.dp, bottom = 16.dp),
        ) {
            SectionLabel(stringResource(R.string.game_section_executable))
            SelectionContainer {
                Column {
                    KeyValueRow(stringResource(R.string.game_kv_file), game.exeName, labelWidth = DETAIL_LABEL_WIDTH)
                    KeyValueRow(
                        stringResource(R.string.game_kv_dir),
                        game.directory.path,
                        labelWidth = DETAIL_LABEL_WIDTH,
                    )
                    KeyValueRow(
                        stringResource(R.string.game_kv_arch),
                        stringResource(
                            if (game.arch.native) R.string.game_arch_detail_native else R.string.game_arch_detail_x86,
                            game.arch.label,
                        ),
                        labelWidth = DETAIL_LABEL_WIDTH,
                    )
                    KeyValueRow(
                        stringResource(R.string.game_kv_size),
                        Formats.bytes(game.exeSize),
                        labelWidth = DETAIL_LABEL_WIDTH,
                    )
                    KeyValueRow(
                        stringResource(R.string.game_kv_sha256),
                        game.exeSha256,
                        labelWidth = DETAIL_LABEL_WIDTH,
                    )
                    KeyValueRow(
                        stringResource(R.string.game_kv_appid),
                        game.detectedAppId?.toString() ?: stringResource(R.string.game_appid_missing),
                        labelWidth = DETAIL_LABEL_WIDTH,
                    )
                    KeyValueRow(
                        stringResource(R.string.game_kv_added),
                        date.format(Date(game.addedAt)),
                        mono = false,
                        labelWidth = DETAIL_LABEL_WIDTH,
                    )
                    Spacer(Modifier.height(14.dp))
                    Hairline()
                    Spacer(Modifier.height(14.dp))
                    ConfigSectionContent(game.title, preview, onCopy)
                }
            }
        }
    }
}

/** Secondary header actions (artwork, rename, shortcut, hide, and destructive remove at bottom). */
@Composable
private fun GameOverflowMenu(
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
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
    val close = { onOpenChange(false) }
    Box {
        IconAction(Icons.Outlined.MoreHoriz, stringResource(R.string.game_more_actions), { onOpenChange(true) })
        AmphoraMenu(expanded = open, onDismiss = close) {
            AmphoraMenuItem(
                stringResource(R.string.game_action_artwork),
                {
                    close()
                    onChangeArtwork()
                },
                icon = Icons.Outlined.Image,
            )
            AmphoraMenuItem(
                stringResource(R.string.game_action_rename),
                {
                    close()
                    onRename()
                },
                icon = Icons.Outlined.DriveFileRenameOutline,
            )
            if (canPinShortcut) {
                AmphoraMenuItem(
                    stringResource(R.string.game_action_shortcut),
                    {
                        close()
                        onPinShortcut()
                    },
                    icon = Icons.AutoMirrored.Outlined.AddToHomeScreen,
                )
            }
            AmphoraMenuItem(
                stringResource(if (hidden) R.string.game_action_unhide else R.string.game_action_hide),
                {
                    close()
                    onToggleHidden()
                },
                icon = if (hidden) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
            )
            AmphoraMenuDivider()
            AmphoraMenuItem(
                stringResource(if (uninstall) R.string.btn_uninstall else R.string.btn_remove),
                {
                    close()
                    onRemove()
                },
                icon = Icons.Outlined.DeleteOutline,
                danger = true,
                enabled = canRemove,
            )
        }
    }
}

@Composable
private fun CommonRedistSection(
    game: Game,
    recommended: List<RedistRecommendation>,
    installedIds: Set<String>,
    outdatedIds: Set<String>,
    idle: Boolean,
) {
    val graph = LocalAppGraph.current
    val colors = Amphora.colors
    val redistState by graph.sdk.redist.state.collectAsStateWithLifecycle()
    val pendingRecommended = remember(recommended, installedIds, outdatedIds) {
        recommended.filter { it.pack.id !in installedIds || it.pack.id in outdatedIds }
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
                val outdated = installed && pack.id in outdatedIds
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
                    when {
                        outdated -> Tag(stringResource(R.string.redist_update_tag), tone = Tone.Accent)
                        installed -> Tag(stringResource(R.string.redist_installed_tag), tone = Tone.Ok)
                        else -> Text(Formats.bytes(pack.size), style = Amphora.type.monoSmall, color = colors.textFaint)
                    }
                    AmphoraButton(
                        stringResource(
                            when {
                                outdated -> R.string.btn_update
                                installed -> R.string.btn_reinstall
                                else -> R.string.btn_install
                            },
                        ),
                        { graph.installRedist(game, pack) },
                        kind = when {
                            outdated || isRec -> ButtonKind.Primary
                            installed -> ButtonKind.Ghost
                            else -> ButtonKind.Secondary
                        },
                        size = ButtonSize.Compact,
                        icon = if (installed && !outdated) Icons.Outlined.Refresh else Icons.Outlined.Download,
                        enabled = idle && !busy,
                    )
                }
            }
        }
    }
}
