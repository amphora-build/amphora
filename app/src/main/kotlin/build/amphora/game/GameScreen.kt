package build.amphora.game

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AddToHomeScreen
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import build.amphora.ExternalLaunch
import build.amphora.LocalAppGraph
import build.amphora.R
import build.amphora.library.GameArtwork
import build.amphora.library.HeroSpecColumn
import build.amphora.library.rememberGameArtwork
import build.amphora.plugin.CompatTier
import build.amphora.plugin.ControllerSupport
import build.amphora.plugin.SyncPhase
import build.amphora.plugin.SyncStatus
import build.amphora.plugin.host.ActiveInstall
import build.amphora.plugin.host.CloudSyncProgress
import build.amphora.plugin.host.ManagedGameRecord
import build.amphora.plugin.host.StoredLaunchTarget
import build.amphora.plugins.InstallRow
import build.amphora.plugins.SourceMetadataBadges
import build.amphora.plugins.VariantAction
import build.amphora.plugins.preferredVariant
import build.amphora.plugins.variantAction
import build.amphora.sdk.container.PrefixInfo
import build.amphora.sdk.engine.Component
import build.amphora.sdk.engine.RedistCatalog
import build.amphora.sdk.engine.RedistInstallState
import build.amphora.sdk.engine.RedistRecommendation
import build.amphora.sdk.engine.RedistSource
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionState
import build.amphora.sdk.settings.ResolvedSettings
import build.amphora.sdk.settings.SettingsCatalog
import build.amphora.shell.ConfirmDialog
import build.amphora.shell.Screen
import build.amphora.shell.ScreenLayout
import build.amphora.shell.TextPromptDialog
import build.amphora.shell.launchAnchor
import build.amphora.shell.rememberCopier
import build.amphora.shell.rememberLaunchGate
import build.amphora.shell.rememberNow
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.Chip
import build.amphora.ui.components.EmptyState
import build.amphora.ui.components.GameCover
import build.amphora.ui.components.GameCoverBackdrop
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.KeyValueRow
import build.amphora.ui.components.Panel
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.Readout
import build.amphora.ui.components.SectionHeader
import build.amphora.ui.components.SectionLabel
import build.amphora.ui.components.StatusDot
import build.amphora.ui.components.StatusPill
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.components.defaultCoverPalette
import build.amphora.ui.format.Formats
import build.amphora.ui.format.formatAgo
import build.amphora.ui.theme.Amphora
import java.text.DateFormat
import java.util.Date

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
            Screen(title = stringResource(R.string.game_title_fallback), overline = "Game", onBack = onBack) {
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
    val updating = activeInstall != null
    val uninstall = managed != null
    val graph = LocalAppGraph.current
    val context = LocalContext.current
    val canPinShortcut = remember(context) { ExternalLaunch.canPinShortcut(context) }
    val copy = rememberCopier()
    var renaming by rememberSaveable { mutableStateOf(false) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var confirmImport by rememberSaveable { mutableStateOf(false) }
    var prefixDanger by rememberSaveable { mutableStateOf<PrefixDanger?>(null) }

    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            if (uri != null) model.exportSaves(uri)
        }
    val importLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) model.importSaves(uri)
        }

    val configLabel = stringResource(R.string.config_title)
    val artwork = rememberGameArtwork(game)
    val ambientColor = remember(game.id, artwork.palette) {
        (artwork.palette ?: defaultCoverPalette(game.id)).from
    }

    Box(Modifier.fillMaxSize()) {
        // Same static 6% top ambient wash as Library for visual continuity.
        Canvas(Modifier.fillMaxWidth().height(340.dp)) {
            drawRect(
                Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to ambientColor.copy(alpha = 0.07f),
                        0.55f to ambientColor.copy(alpha = 0.03f),
                        1.0f to Color.Transparent,
                    ),
                    center = Offset(size.width * 0.28f, 0f),
                    radius = size.maxDimension * 0.85f,
                ),
            )
        }
        Screen(
            title = game.title,
            overline = stringResource(R.string.game_overline),
            onBack = onBack,
            actions = {
                if (canPinShortcut) {
                    AmphoraButton(
                        stringResource(R.string.game_action_shortcut),
                        {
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
                        kind = ButtonKind.Secondary,
                        size = ButtonSize.Compact,
                        icon = Icons.AutoMirrored.Outlined.AddToHomeScreen,
                    )
                }
                AmphoraButton(
                    stringResource(R.string.game_action_rename),
                    { renaming = true },
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.DriveFileRenameOutline,
                )
            },
        ) { layout ->
            item(key = "hero") {
                Hero(
                    game = game,
                    artwork = artwork,
                    resolved = resolvedSettings,
                    prefix = prefix,
                    session = session,
                    ready = ready,
                    updating = updating,
                    overrideCount = overrideCount,
                    recommendedFixCount = recommendedFixCount,
                    layout = layout,
                    model = model,
                    onOpenSettings = onOpenSettings,
                    onOpenLog = onOpenLog,
                )
            }

            if (!layout.wide && resolvedSettings != null) {
                item(key = "profile") {
                    ActiveProfileStrip(
                        resolved = resolvedSettings!!,
                        onClick = onOpenSettings,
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
                        onSelectLaunchTarget = model::selectLaunchTarget,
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

            if (layout.wide) {
                item(key = "file-prefix-row") {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        FilePanel(game, onRefresh = model::refresh, modifier = Modifier.weight(1f))
                        PrefixPanel(
                            game = game,
                            info = prefix,
                            recommendedRedists = recommendedRedists,
                            installedRedists = installedRedists,
                            idle = session is SessionState.Idle && !backupBusy,
                            onExportSaves = { exportLauncher.launch(GameBackup.suggestArchiveName(game.title)) },
                            onImportSaves = { confirmImport = true },
                            onReset = { prefixDanger = PrefixDanger.Reset },
                            onDelete = { prefixDanger = PrefixDanger.Delete },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else {
                item(key = "file") { FilePanel(game, onRefresh = model::refresh) }
                item(key = "prefix") {
                    PrefixPanel(
                        game = game,
                        info = prefix,
                        recommendedRedists = recommendedRedists,
                        installedRedists = installedRedists,
                        idle = session is SessionState.Idle && !backupBusy,
                        onExportSaves = { exportLauncher.launch(GameBackup.suggestArchiveName(game.title)) },
                        onImportSaves = { confirmImport = true },
                        onReset = { prefixDanger = PrefixDanger.Reset },
                        onDelete = { prefixDanger = PrefixDanger.Delete },
                    )
                }
            }

            item(key = "config") {
                when (val p = preview) {
                    is PreviewState.Ready ->
                        EffectiveConfigPanel(game.title, p.preview, onCopy = { copy(configLabel, it) })
                    PreviewState.Computing ->
                        Panel(Modifier.fillMaxWidth()) {
                            SectionHeader(configLabel, tag = "Effective config")
                            ProgressTrack(null, ticks = false, height = 4.dp)
                        }
                    PreviewState.NoRuntime ->
                        Panel(Modifier.fillMaxWidth()) {
                            SectionHeader(configLabel, tag = "Effective config")
                            Text(
                                stringResource(R.string.config_no_runtime),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Amphora.colors.textMuted,
                            )
                        }
                    is PreviewState.Failed ->
                        Panel(Modifier.fillMaxWidth(), border = Amphora.colors.danger.copy(alpha = 0.3f)) {
                            SectionHeader(configLabel, tag = "Effective config")
                            Text(
                                stringResource(R.string.config_failed, p.message),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Amphora.colors.danger,
                            )
                        }
                }
            }

            item(key = "danger") {
                Panel(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(
                                    if (uninstall) R.string.game_uninstall_title else R.string.game_remove_title,
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                color = Amphora.colors.text,
                            )
                            Text(
                                stringResource(
                                    if (uninstall) R.string.game_uninstall_detail else R.string.game_remove_detail,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = Amphora.colors.textMuted,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        AmphoraButton(
                            stringResource(if (uninstall) R.string.btn_uninstall else R.string.btn_remove),
                            { confirmRemove = true },
                            kind = ButtonKind.Danger,
                            icon = Icons.Outlined.DeleteOutline,
                            enabled = session is SessionState.Idle && !updating,
                        )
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
                game.directory.path,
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
            confirmLabel = stringResource(if (uninstall) R.string.btn_uninstall else R.string.btn_remove),
            danger = true,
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
}

private enum class PrefixDanger { Reset, Delete }

@Composable
private fun Hero(
    game: Game,
    artwork: GameArtwork,
    resolved: ResolvedSettings?,
    prefix: PrefixInfo?,
    session: SessionState,
    ready: Boolean,
    updating: Boolean,
    overrideCount: Int,
    recommendedFixCount: Int,
    layout: ScreenLayout,
    model: GameViewModel,
    onOpenSettings: () -> Unit,
    onOpenLog: (String) -> Unit,
) {
    val colors = Amphora.colors
    val gate = rememberLaunchGate()
    val now by rememberNow(periodMillis = 1_000)
    val live = (session as? SessionState.Live)?.session
    val mine = live?.takeIf { it.gameId == game.id }
    val shape = MaterialTheme.shapes.large

    Box(
        Modifier
            .fillMaxWidth()
            .then(if (layout.wide) Modifier.height(296.dp) else Modifier)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.hairlineStrong, shape),
    ) {
        GameCoverBackdrop(seed = game.id, palette = artwork.palette, modifier = Modifier.matchParentSize())
        Column(
            Modifier
                .fillMaxWidth()
                .then(if (layout.wide) Modifier.fillMaxHeight() else Modifier)
                .padding(if (layout.wide) 22.dp else 16.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(if (layout.wide) Modifier.fillMaxHeight() else Modifier),
                horizontalArrangement = Arrangement.spacedBy(if (layout.wide) 26.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GameCover(
                    seed = game.id,
                    title = game.title,
                    icon = artwork.icon,
                    cover = artwork.cover,
                    palette = artwork.palette,
                    modifier = if (layout.wide) Modifier.fillMaxHeight() else Modifier.width(104.dp),
                )
                Column(Modifier.weight(1f).then(if (layout.wide) Modifier.fillMaxHeight() else Modifier)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (mine != null) {
                            StatusDot(Tone.Ok, pulse = true, size = 6.dp)
                        }
                        Text(
                            stringResource(
                                when {
                                    mine != null -> R.string.pill_running
                                    game.lastPlayedAt != null -> R.string.library_hero_recent
                                    else -> R.string.library_hero_ready
                                },
                            ).uppercase(),
                            style = Amphora.type.overline,
                            color = if (mine != null) colors.ok else colors.textMuted,
                        )
                        if (recommendedFixCount > 0) {
                            Box(
                                Modifier
                                    .clip(MaterialTheme.shapes.extraSmall)
                                    .clickable(onClick = onOpenSettings),
                            ) {
                                Tag(
                                    pluralStringResource(
                                        R.plurals.game_tag_recommended,
                                        recommendedFixCount,
                                        recommendedFixCount,
                                    ),
                                    tone = Tone.Ok,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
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
                    if (layout.wide) {
                        Spacer(Modifier.weight(1f))
                        Spacer(Modifier.height(16.dp))
                        Actions(
                            game,
                            session,
                            ready,
                            updating,
                            overrideCount,
                            wide = true,
                            { target, origin -> gate.request(target, origin) },
                            model,
                            onOpenSettings,
                            onOpenLog,
                        )
                    }
                }
                if (layout.wide) {
                    HeroSpecColumn(
                        game = game,
                        resolved = resolved,
                        prefix = prefix,
                        onClick = onOpenSettings,
                        modifier = Modifier.width(256.dp).fillMaxHeight(),
                    )
                }
            }
            if (!layout.wide) {
                Spacer(Modifier.height(16.dp))
                Actions(
                    game,
                    session,
                    ready,
                    updating,
                    overrideCount,
                    wide = false,
                    { target, origin -> gate.request(target, origin) },
                    model,
                    onOpenSettings,
                    onOpenLog,
                )
            }
        }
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
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AmphoraButton(
                stringResource(R.string.game_btn_play),
                { launch(LaunchTarget.Play(game), playBounds) },
                modifier = Modifier.fillMaxWidth().launchAnchor(anchors, LaunchTarget.Play(game)) { playBounds = it },
                kind = ButtonKind.Primary,
                size = ButtonSize.Large,
                icon = Icons.Outlined.PlayArrow,
                enabled = ready && session is SessionState.Idle && !updating,
            )
            AmphoraButton(
                settingsLabel,
                onOpenSettings,
                modifier = Modifier.fillMaxWidth(),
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

/** Source metadata, on-demand update check, branch switching, and file verification for plugin games. */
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
    onSelectLaunchTarget: (Int) -> Unit,
    onControlInstall: (ActiveInstall, Int) -> Unit,
    onRetryInstall: (ActiveInstall) -> Unit,
    cloudSyncSupported: Boolean,
    cloudSyncing: Boolean,
    cloudSyncProgress: CloudSyncProgress?,
    onSyncCloudNow: () -> Unit,
    onToggleCloudAuto: (Boolean) -> Unit,
) {
    val colors = Amphora.colors
    val buildLabel = remember(record.buildToken) { formatBuildSummary(record.buildToken) }
    val remote = (updateState as? SourceUpdateState.Loaded)?.remote
    val variants = remember(remote) { remote?.variants.orEmpty().filterNotNull() }
    var pickedVariantId by rememberSaveable(record.pluginId, record.sourceGameId, remote) {
        mutableStateOf(remote?.let { preferredVariant(it, record)?.id } ?: record.variantId)
    }
    val selectedVariant = variants.firstOrNull { it.id == pickedVariantId } ?: variants.firstOrNull()
    val action = selectedVariant?.let { variantAction(record, it) }

    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.game_source_title), tag = sourceName)
        KeyValueRow(stringResource(R.string.game_source_branch), record.variantId, mono = true)
        if (buildLabel != null) {
            KeyValueRow(stringResource(R.string.game_source_build), buildLabel, mono = true)
        }
        val shownCompatTier =
            remote?.compatTier?.takeIf { it != CompatTier.UNKNOWN } ?: record.compatTier
        val shownCompatNote = remote?.compatNote ?: record.compatNote
        val shownController =
            remote?.controllerSupport?.takeIf { it != ControllerSupport.UNKNOWN } ?: record.controllerSupport
        val shownDirectTouch = (remote?.preferDirectTouch == true) || record.preferDirectTouch
        SourceMetadataBadges(
            compatTier = shownCompatTier,
            compatNote = shownCompatNote,
            controllerSupport = shownController,
            preferDirectTouch = shownDirectTouch,
        )
        if (record.launchTargets.size > 1) {
            val activeIdx =
                record.selectedLaunchIndex.takeIf { it in record.launchTargets.indices }
                    ?: record.launchTargets.indexOfFirst { it.primary }.takeIf { it >= 0 }
                    ?: 0
            val chipLabels = remember(record.launchTargets) { formatLaunchTargetLabels(record.launchTargets) }
            Spacer(Modifier.height(4.dp))
            SectionLabel(stringResource(R.string.game_source_launch_option))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                record.launchTargets.forEachIndexed { idx, _ ->
                    Chip(
                        label = chipLabels[idx],
                        selected = idx == activeIdx,
                        onClick = { if (!running) onSelectLaunchTarget(idx) },
                    )
                }
            }
        }

        if (activeInstall != null) {
            InstallRow(
                install = activeInstall,
                title = gameTitle,
                source = sourceName,
                onControl = { onControlInstall(activeInstall, it) },
                onRetry = { onRetryInstall(activeInstall) },
                onOpenGame = {},
            )
            return@Panel
        }

        when (updateState) {
            SourceUpdateState.Idle -> {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AmphoraButton(
                        stringResource(R.string.btn_check_updates),
                        onCheckUpdates,
                        kind = ButtonKind.Secondary,
                        size = ButtonSize.Compact,
                        icon = Icons.Outlined.Refresh,
                    )
                    AmphoraButton(
                        stringResource(R.string.btn_verify_files),
                        { onStartAction(record.variantId, true) },
                        kind = ButtonKind.Ghost,
                        size = ButtonSize.Compact,
                        enabled = !running,
                    )
                }
            }
            SourceUpdateState.Checking -> {
                ProgressTrack(null, ticks = false, height = 4.dp)
                Text(
                    stringResource(R.string.game_source_checking),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
            }
            is SourceUpdateState.Failed -> {
                Text(
                    stringResource(R.string.game_source_check_failed, updateState.message),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.danger,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AmphoraButton(
                        stringResource(R.string.btn_check_again),
                        onCheckUpdates,
                        kind = ButtonKind.Secondary,
                        size = ButtonSize.Compact,
                        icon = Icons.Outlined.Refresh,
                    )
                    AmphoraButton(
                        stringResource(R.string.btn_verify_files),
                        { onStartAction(record.variantId, true) },
                        kind = ButtonKind.Ghost,
                        size = ButtonSize.Compact,
                        enabled = !running,
                    )
                }
            }
            is SourceUpdateState.Loaded -> {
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
                if (action == VariantAction.Update) {
                    Text(
                        stringResource(R.string.catalog_status_update),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.accent,
                    )
                } else if (action == VariantAction.Verify) {
                    Text(
                        stringResource(R.string.catalog_status_current),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val targetVariantId = selectedVariant?.id ?: record.variantId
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
                        stringResource(R.string.btn_verify_files),
                        { onStartAction(targetVariantId, true) },
                        kind = if (action == VariantAction.Update) ButtonKind.Ghost else ButtonKind.Secondary,
                        size = ButtonSize.Compact,
                        enabled = !running,
                    )
                    AmphoraButton(
                        stringResource(R.string.btn_check_again),
                        onCheckUpdates,
                        kind = ButtonKind.Ghost,
                        size = ButtonSize.Compact,
                        icon = Icons.Outlined.Refresh,
                    )
                }
            }
        }

        if (cloudSyncSupported) {
            Spacer(Modifier.height(6.dp))
            Hairline()
            Spacer(Modifier.height(6.dp))
            CloudSyncRow(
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

@Composable
private fun CloudSyncRow(
    record: ManagedGameRecord,
    syncing: Boolean,
    progress: CloudSyncProgress?,
    running: Boolean,
    onSyncNow: () -> Unit,
    onToggleAuto: (Boolean) -> Unit,
) {
    val colors = Amphora.colors
    val dateFmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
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
    SectionLabel(stringResource(R.string.game_cloud_title))
    Text(
        text = statusLine,
        style = MaterialTheme.typography.bodySmall,
        color =
        when {
            record.lastCloudSyncStatus == SyncStatus.CONFLICT || record.cloudPendingUpload -> colors.warn
            else -> colors.textMuted
        },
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

private fun formatLaunchTargetLabels(targets: List<StoredLaunchTarget>): List<String> {
    val rawLabels =
        targets.map { t ->
            t.label.trim().ifEmpty { t.exeRelPath.substringAfterLast('/') }
        }
    val counts = rawLabels.groupingBy { it }.eachCount()
    return targets.mapIndexed { idx, t ->
        val base = rawLabels[idx]
        if ((counts[base] ?: 0) <= 1) {
            base
        } else {
            val detail =
                t.args.joinToString(" ").trim().ifEmpty { t.exeRelPath.substringAfterLast('/') }
            "$base ($detail)"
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

/** Compact 1-row summary of the active runtime profile directly below the hero. */
@Composable
private fun ActiveProfileStrip(resolved: ResolvedSettings, onClick: () -> Unit) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.medium
    val resRaw = resolved.value(SettingsCatalog.RESOLUTION)
    val resLabel = when (resRaw) {
        "screen" -> stringResource(R.string.game_profile_res_screen)
        "custom" -> resolved.value(SettingsCatalog.RESOLUTION_CUSTOM).ifEmpty { "1280x720" }.replace('x', '×')
        else -> resRaw.replace('x', '×')
    }
    val scaleLabel = when (resolved.value(SettingsCatalog.SCALE)) {
        "stretch" -> stringResource(R.string.game_profile_scale_stretch)
        "integer" -> stringResource(R.string.game_profile_scale_integer)
        else -> stringResource(R.string.game_profile_scale_fit)
    }
    val fpsRaw = resolved.value("display.frameRate")
    val fpsLabel = when (fpsRaw) {
        "screen" -> stringResource(R.string.game_profile_fps_screen)
        "game" -> stringResource(R.string.game_profile_fps_game)
        "unlimited" -> stringResource(R.string.game_profile_fps_unlimited)
        else -> stringResource(R.string.game_profile_fps_cap, fpsRaw)
    }
    val d3dLabel = if (resolved.value("d3d.d3d11") == "wined3d") "WineD3D" else "DXVK"
    val syncLabel = if (resolved.value("wine.sync") == "wineserver") "wineserver" else "fsync"
    val summary = listOf(resLabel, scaleLabel, fpsLabel, d3dLabel, syncLabel).joinToString(" · ")

    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceSunken)
            .border(1.dp, colors.hairline, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            stringResource(R.string.game_profile_label).uppercase(),
            style = Amphora.type.overline,
            color = colors.textFaint,
            maxLines = 1,
        )
        Text(
            summary,
            style = Amphora.type.monoSmall,
            color = colors.text,
            maxLines = 1,
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
        )
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.textFaint,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun Warnings(warnings: List<String>) {
    val colors = Amphora.colors
    Panel(Modifier.fillMaxWidth(), color = colors.warn.copy(alpha = 0.06f), border = colors.warn.copy(alpha = 0.3f)) {
        warnings.forEach { warning ->
            Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
                Icon(Icons.Outlined.WarningAmber, null, tint = colors.warn, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text(warning, style = MaterialTheme.typography.bodyMedium, color = colors.text)
            }
        }
    }
}

/** Collapsible disclosure panel used for technical details on GameScreen. */
@Composable
internal fun CollapsibleDetailPanel(
    title: String,
    tag: String,
    summary: String,
    modifier: Modifier = Modifier,
    headerTrailing: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = Amphora.colors
    var expanded by rememberSaveable(tag) { mutableStateOf(false) }
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, label = "panelChevron")
    val toggleLabel = stringResource(if (expanded) R.string.game_panel_collapse else R.string.game_panel_expand, title)

    Panel(modifier = modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) {
        Row(
            modifier =
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClickLabel = toggleLabel) { expanded = !expanded }
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                if (!tag.equals(title, ignoreCase = true)) {
                    Text(tag.uppercase(), style = Amphora.type.overline, color = colors.textFaint)
                    Spacer(Modifier.height(2.dp))
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (summary.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        summary,
                        style = Amphora.type.monoSmall,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                headerTrailing()
                Icon(
                    Icons.Outlined.ExpandMore,
                    contentDescription = toggleLabel,
                    tint = colors.textMuted,
                    modifier = Modifier.size(20.dp).rotate(rotation),
                )
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 18.dp)) {
                Hairline()
                Spacer(Modifier.height(14.dp))
                content()
            }
        }
    }
}

@Composable
private fun FilePanel(game: Game, onRefresh: () -> Unit, modifier: Modifier = Modifier) {
    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    CollapsibleDetailPanel(
        title = stringResource(R.string.game_section_executable),
        tag = "Executable",
        summary = "${game.exeName} · ${Formats.bytes(game.exeSize)}",
        modifier = modifier,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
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
    }
}

/**
 * The game's prefix (13 §3.7): what it takes on disk, and the two ways to
 * start over. Rebuilding keeps `C:\\users`; deleting takes it too.
 */
@Composable
private fun PrefixPanel(
    game: Game,
    info: PrefixInfo?,
    recommendedRedists: List<RedistRecommendation>,
    installedRedists: Set<String>,
    idle: Boolean,
    onExportSaves: () -> Unit,
    onImportSaves: () -> Unit,
    onReset: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    val shared = game.prefixId != game.id
    val pendingRecommended = remember(recommendedRedists, installedRedists) {
        recommendedRedists.filter { it.pack.id !in installedRedists }
    }
    val summary = when {
        info == null -> stringResource(R.string.prefix_summary_measuring)
        info.stale || info.initialized -> Formats.bytes(info.bytes)
        else -> ""
    }
    CollapsibleDetailPanel(
        title = stringResource(R.string.game_section_prefix),
        tag = "Prefix",
        summary = summary,
        modifier = modifier,
        headerTrailing = {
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
            return@CollapsibleDetailPanel
        }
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
            Readout("C:\\users", Formats.bytes(info.userdataBytes))
        }
        Spacer(Modifier.height(12.dp))
        KeyValueRow(stringResource(R.string.kv_prefix), info.id)
        KeyValueRow(stringResource(R.string.kv_directory), info.dir.path)
        KeyValueRow("C:\\users", info.userdata.path)
        info.record?.let { record ->
            KeyValueRow(stringResource(R.string.kv_recipe), record.recipe)
            KeyValueRow(stringResource(R.string.kv_created), date.format(Date(record.createdAt)), mono = false)
        }
        Spacer(Modifier.height(14.dp))
        CommonRedistSection(
            game = game,
            recommended = recommendedRedists,
            installedIds = installedRedists,
            idle = idle,
        )
        Spacer(Modifier.height(14.dp))
        Hairline()
        Spacer(Modifier.height(14.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AmphoraButton(
                stringResource(R.string.btn_export_saves),
                onExportSaves,
                kind = ButtonKind.Secondary,
                icon = Icons.Outlined.Upload,
                enabled = idle,
            )
            AmphoraButton(
                stringResource(R.string.btn_import_saves),
                onImportSaves,
                kind = ButtonKind.Secondary,
                icon = Icons.Outlined.Download,
                enabled = idle,
            )
            AmphoraButton(
                stringResource(R.string.btn_rebuild_prefix),
                onReset,
                kind = ButtonKind.Secondary,
                icon = Icons.Outlined.RestartAlt,
                enabled = idle && info.record != null,
            )
            AmphoraButton(
                stringResource(R.string.btn_delete_prefix_saves),
                onDelete,
                kind = ButtonKind.Danger,
                icon = Icons.Outlined.DeleteOutline,
                enabled = idle && (info.record != null || info.userdataFiles > 0),
            )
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
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            packs.forEach { pack ->
                val installed = pack.id in installedIds
                val isRec = pack.id in pendingRecommendedIds
                val label =
                    if (installed) {
                        "${pack.shortTitle} · ${stringResource(R.string.redist_installed_tag)}"
                    } else {
                        "${pack.shortTitle} · ${Formats.bytes(pack.size)}"
                    }
                AmphoraButton(
                    label,
                    { graph.installRedist(game, pack) },
                    kind = if (isRec) ButtonKind.Primary else ButtonKind.Secondary,
                    size = ButtonSize.Compact,
                    icon = if (installed) Icons.Outlined.Check else Icons.Outlined.Download,
                    enabled = idle && !busy,
                )
            }
        }
    }
}
