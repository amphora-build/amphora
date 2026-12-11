package build.amphora.library

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SettingsApplications
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import build.amphora.LocalAppGraph
import build.amphora.Message
import build.amphora.R
import build.amphora.plugin.host.DiscoveredPlugin
import build.amphora.plugin.host.TrustStatus
import build.amphora.plugins.DownloadsSideSheet
import build.amphora.plugins.DownloadsSummaryBar
import build.amphora.plugins.controlInstall
import build.amphora.plugins.retryInstall
import build.amphora.sdk.container.PrefixInfo
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.library.BuiltinTool
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionState
import build.amphora.sdk.settings.ResolvedSettings
import build.amphora.shell.LaunchGate
import build.amphora.shell.Screen
import build.amphora.shell.ScreenLayout
import build.amphora.shell.gridItems
import build.amphora.shell.launchAnchor
import build.amphora.shell.rememberLaunchGate
import build.amphora.shell.rememberNow
import build.amphora.system.StorageAccess
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraMenu
import build.amphora.ui.components.AmphoraMenuDivider
import build.amphora.ui.components.AmphoraMenuItem
import build.amphora.ui.components.AmphoraMenuLabel
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.Callout
import build.amphora.ui.components.CoverBadge
import build.amphora.ui.components.CoverCard
import build.amphora.ui.components.DisclosurePanel
import build.amphora.ui.components.EmptyState
import build.amphora.ui.components.GameCover
import build.amphora.ui.components.IconTile
import build.amphora.ui.components.Panel
import build.amphora.ui.components.SearchField
import build.amphora.ui.components.SectionHeader
import build.amphora.ui.components.Segmented
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.components.defaultCoverPalette
import build.amphora.ui.format.Formats
import build.amphora.ui.format.formatAgo
import build.amphora.ui.theme.Amphora

private val QUICK_START_TOOLS = listOf(BuiltinTool.Minesweeper, BuiltinTool.Console)

/** Below this many games a title filter is noise; the grid fits on a screen or two. */
private const val SEARCH_MIN_GAMES = 6

@Composable
fun LibraryScreen(
    onOpenGame: (String) -> Unit,
    onAddGame: () -> Unit,
    onOpenSource: (String) -> Unit,
    onOpenSourcesManager: () -> Unit,
    onOpenLog: (String) -> Unit,
) {
    val graph = LocalAppGraph.current
    val model = viewModel { LibraryViewModel(graph) }
    val ui by model.state.collectAsStateWithLifecycle()
    val mono by model.mono.collectAsStateWithLifecycle()
    val plugins by graph.plugins.plugins.collectAsStateWithLifecycle()
    val managedGames by graph.plugins.managedGames.collectAsStateWithLifecycle()
    val activeInstalls by graph.plugins.installs.collectAsStateWithLifecycle()
    val enabledPlugins = remember(plugins) { plugins.filter { it.trust == TrustStatus.Enabled } }
    val pluginNames = remember(plugins) { plugins.associate { it.pluginId to it.displayName.ifBlank { it.pluginId } } }
    // Only plugin-installed games carry a source: a "Local" badge on every other card is noise.
    val sourceOf: (String) -> GameSource? = remember(managedGames, pluginNames) {
        { gameId ->
            managedGames[gameId]?.let { record ->
                GameSource(
                    label = pluginNames[record.pluginId] ?: record.pluginId,
                    cover = StoreCoverRef(record.pluginId, record.sourceGameId),
                )
            }
        }
    }
    val downloadTelemetry by graph.downloadTelemetry.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var hasStorageAccess by remember { mutableStateOf(StorageAccess.granted()) }
    var hasNotifications by remember { mutableStateOf(hasNotificationPermission(context)) }
    var notifDismissed by rememberSaveable { mutableStateOf(false) }
    var toolsExpanded by rememberSaveable { mutableStateOf(false) }
    var downloadsSheetOpen by rememberSaveable { mutableStateOf(false) }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasNotifications = granted || hasNotificationPermission(context)
    }
    val requestNotifications = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LifecycleResumeEffect(model, context) {
        model.refresh()
        hasStorageAccess = StorageAccess.granted()
        hasNotifications = hasNotificationPermission(context)
        onPauseOrDispose {}
    }
    val gate = rememberLaunchGate()
    val games = ui.games
    val showNotifPrompt = !hasNotifications && !notifDismissed
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    // Scrolling the grid ends a search edit, so no caret keeps blinking over the results.
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) focusManager.clearFocus()
    }

    // Downgrade normal (exit-0) session exits from a sticky banner to a dismissible toast with Log action.
    val normalEnded =
        (ui.session as? SessionState.Idle)?.let { ui.ended }
            ?.takeIf { it.reachedDesktop && it.problem == null }
    LaunchedEffect(normalEnded?.id) {
        val ended = normalEnded ?: return@LaunchedEffect
        model.dismissEnded(ended.id)
        graph.messages.show(
            text = graph.string(R.string.session_ended_ok_snackbar, ended.title, Formats.clock(ended.seconds)),
            tone = Message.Tone.Ok,
            actionLabel = graph.string(R.string.session_btn_log),
            onAction = { onOpenLog(ended.id) },
        )
    }

    val hero = ui.hero?.takeIf { !ui.searching }
    val heroArtwork = hero?.let { rememberGameArtwork(it, sourceOf(it.id)?.cover) }
    val ambientColor = remember(hero?.id, heroArtwork?.palette) {
        hero?.let { (heroArtwork?.palette ?: defaultCoverPalette(it.id)).from }
    }

    Box(Modifier.fillMaxSize()) {
        // Static 6% top ambient light tinted from the Hero game's harmonized palette.
        if (ambientColor != null) {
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
        }
        Screen(
            title = stringResource(R.string.library_title),
            state = listState,
            header = {
                LibraryHeader(
                    games = games,
                    query = ui.query,
                    onQuery = model::setQuery,
                    enabledPlugins = enabledPlugins,
                    onAddGame = onAddGame,
                    onOpenSource = onOpenSource,
                    onOpenSourcesManager = onOpenSourcesManager,
                )
            },
        ) { layout ->
            if (activeInstalls.isNotEmpty()) {
                item(key = "plugin-installs", contentType = "installs") {
                    DownloadsSummaryBar(
                        installs = activeInstalls,
                        titleOf = { install ->
                            install.title
                                ?: games.orEmpty().firstOrNull { it.id == install.gameId }?.title
                                ?: install.sourceGameId
                        },
                        onOpenSheet = { downloadsSheetOpen = true },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
            ui.unsupported?.let { support ->
                item(key = "unsupported", contentType = "callout") {
                    Callout(
                        title = stringResource(R.string.library_unsupported_title),
                        tone = Tone.Danger,
                        icon = Icons.Outlined.ReportProblem,
                        detail = support.reason(context),
                        detailTone = Tone.Danger,
                        modifier = Modifier.animateItem(),
                    ) {
                        Text(
                            stringResource(R.string.library_unsupported_detail),
                            style = MaterialTheme.typography.bodySmall,
                            color = Amphora.colors.textMuted,
                        )
                    }
                }
            }
            if (ui.runtime !is RuntimeState.Ready) {
                item(key = "runtime", contentType = "runtime") {
                    build.amphora.runtime.RuntimePanel(
                        ui.runtime,
                        model.sideloadDir,
                        model::install,
                        model::cancelInstall,
                        Modifier.animateItem(),
                    )
                }
            }
            if (!hasStorageAccess) {
                item(key = "storage", contentType = "callout") {
                    Callout(
                        title = stringResource(R.string.library_readiness_storage_title),
                        tone = Tone.Warn,
                        icon = Icons.Outlined.Key,
                        detail = stringResource(R.string.library_readiness_storage_detail),
                        modifier = Modifier.animateItem(),
                        actions = {
                            AmphoraButton(
                                stringResource(R.string.btn_grant_access),
                                { StorageAccess.request(context) },
                                kind = ButtonKind.Primary,
                                size = ButtonSize.Compact,
                            )
                        },
                    )
                }
            }
            when (val session = ui.session) {
                is SessionState.Live ->
                    item(key = "session", contentType = "session") {
                        LiveSessionBanner(session.session, model::resume, model::end, Modifier.animateItem())
                    }
                is SessionState.Launching ->
                    if (session.step.slow) {
                        item(key = "session", contentType = "session") {
                            LaunchingBanner(session.title, session.step, Modifier.animateItem())
                        }
                    }
                is SessionState.Idle ->
                    ui.ended?.takeIf { !it.reachedDesktop || it.problem != null }?.let { ended ->
                        item(key = "ended:${ended.id}", contentType = "ended") {
                            EndedSessionBanner(
                                ended,
                                { onOpenLog(ended.id) },
                                { model.dismissEnded(ended.id) },
                                Modifier.animateItem(),
                                mono = MonoOffer(mono, model.monoSize, model::installMono),
                            )
                        }
                    }
            }

            when {
                games == null -> Unit
                games.isEmpty() -> {
                    item(key = "games-header", contentType = "section") {
                        SectionHeader(stringResource(R.string.library_section_games), Modifier.padding(top = 4.dp))
                    }
                    item(key = "games-empty", contentType = "empty") {
                        Panel(Modifier.fillMaxWidth()) {
                            EmptyState(
                                icon = Icons.Outlined.SportsEsports,
                                title = stringResource(R.string.library_empty_title),
                                detail = stringResource(R.string.library_empty_detail),
                                action = {
                                    EmptyLibraryActions(
                                        firstSource = enabledPlugins.firstOrNull(),
                                        onOpenSource = onOpenSource,
                                        onAddGame = onAddGame,
                                        onOpenSourcesManager = onOpenSourcesManager,
                                    )
                                },
                            )
                        }
                    }
                }
                ui.searching -> {
                    val matches = ui.matches
                    item(key = "results-header", contentType = "section") {
                        GridHeader(
                            title = stringResource(R.string.library_section_results),
                            count = matches.size,
                            sort = ui.sort,
                            showSort = matches.size >= 2,
                            onSort = model::setSort,
                        )
                    }
                    if (matches.isEmpty()) {
                        item(key = "results-empty", contentType = "empty") {
                            Panel(Modifier.fillMaxWidth()) {
                                EmptyState(
                                    icon = Icons.Outlined.Search,
                                    title = stringResource(R.string.library_search_empty_title, ui.query.trim()),
                                    detail = stringResource(R.string.library_search_empty_detail),
                                    action = {
                                        AmphoraButton(stringResource(R.string.btn_clear), { model.setQuery("") })
                                    },
                                )
                            }
                        }
                    } else {
                        gameGrid(matches, layout, ui.liveGameId, sourceOf, onOpenGame)
                    }
                }
                else -> {
                    val spotlight = hero!!
                    val rest = ui.rest
                    item(key = "hero:${spotlight.id}", contentType = "hero") {
                        HeroGameCard(
                            game = spotlight,
                            source = sourceOf(spotlight.id),
                            artwork = heroArtwork ?: GameArtwork(),
                            resolved = ui.heroSettings,
                            prefix = ui.heroPrefix,
                            running = ui.liveGameId == spotlight.id,
                            canLaunch = ui.canLaunch,
                            wide = layout.wide,
                            onOpen = { onOpenGame(spotlight.id) },
                            onPlay = { origin -> gate.request(LaunchTarget.Play(spotlight), origin) },
                            onResume = model::resume,
                        )
                    }
                    if (rest.isNotEmpty()) {
                        item(key = "more-games-header", contentType = "section") {
                            GridHeader(
                                title = stringResource(R.string.library_section_more_games),
                                count = rest.size,
                                sort = ui.sort,
                                showSort = rest.size >= 3,
                                onSort = model::setSort,
                            )
                        }
                        gameGrid(rest, layout, ui.liveGameId, sourceOf, onOpenGame)
                    }
                }
            }

            if (games != null && games.isEmpty()) {
                item(key = "try-engine-header", contentType = "section") {
                    SectionHeader(stringResource(R.string.library_section_try_engine), Modifier.padding(top = 8.dp)) {
                        Text(
                            stringResource(
                                if (ui.ready) R.string.library_tools_ready else R.string.library_tools_need_runtime,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = Amphora.colors.textFaint,
                        )
                    }
                }
                gridItems(
                    QUICK_START_TOOLS,
                    layout.columns(232.dp).coerceAtMost(2),
                    key = { "quick:${it.name}" },
                    contentType = "tools",
                ) { tool ->
                    ToolTile(tool, enabled = ui.canLaunch, gate = gate)
                }
            }

            if (!ui.searching) {
                item(key = "tools-disclosure", contentType = "tools") {
                    UtilitiesPanel(
                        expanded = toolsExpanded,
                        ready = ui.ready,
                        canLaunch = ui.canLaunch,
                        columns = layout.columns(232.dp),
                        gate = gate,
                        onToggle = { toolsExpanded = !toolsExpanded },
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
            if (showNotifPrompt) {
                item(key = "notif", contentType = "callout") {
                    Callout(
                        title = stringResource(R.string.library_readiness_notif_title),
                        overline = stringResource(R.string.library_readiness_optional),
                        tone = Tone.Info,
                        icon = Icons.Outlined.NotificationsNone,
                        detail = stringResource(R.string.library_readiness_notif_detail),
                        modifier = Modifier.animateItem(),
                        actions = {
                            AmphoraButton(
                                stringResource(R.string.library_readiness_dismiss),
                                { notifDismissed = true },
                                kind = ButtonKind.Ghost,
                                size = ButtonSize.Compact,
                            )
                            AmphoraButton(
                                stringResource(R.string.library_readiness_allow),
                                requestNotifications,
                                kind = ButtonKind.Secondary,
                                size = ButtonSize.Compact,
                            )
                        },
                    )
                }
            }
        }

        DownloadsSideSheet(
            visible = downloadsSheetOpen,
            installs = activeInstalls,
            telemetry = downloadTelemetry,
            titleOf = { install ->
                install.title
                    ?: games.orEmpty().firstOrNull { it.id == install.gameId }?.title
                    ?: install.sourceGameId
            },
            sourceOf = { install -> pluginNames[install.pluginId] ?: install.pluginId },
            onControl = { install, action -> graph.controlInstall(install, action) },
            onRetry = { install -> graph.retryInstall(install) },
            onOpenGame = onOpenGame,
            onDismiss = { downloadsSheetOpen = false },
            width = if (Amphora.compact) null else 440.dp,
        )
    }
}

private fun hasNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

/**
 * The library's one-band header: title and totals, the title filter (once the library is big
 * enough to need one) and the Add menu. Phones move the filter to a second row.
 */
@Composable
private fun LibraryHeader(
    games: List<Game>?,
    query: String,
    onQuery: (String) -> Unit,
    enabledPlugins: List<DiscoveredPlugin>,
    onAddGame: () -> Unit,
    onOpenSource: (String) -> Unit,
    onOpenSourcesManager: () -> Unit,
) {
    val colors = Amphora.colors
    val compact = Amphora.compact
    val showSearch = (games?.size ?: 0) >= SEARCH_MIN_GAMES || query.isNotEmpty()
    val totals =
        when {
            games == null -> null
            games.isEmpty() -> stringResource(R.string.library_subtitle_empty)
            games.sumOf { it.playSeconds } < 60L ->
                pluralStringResource(R.plurals.library_subtitle_games_only, games.size, games.size)
            else -> pluralStringResource(R.plurals.library_subtitle_count, games.size, games.size, playTotal(games))
        }
    val search = @Composable { modifier: Modifier ->
        SearchField(
            query = query,
            onQuery = onQuery,
            placeholder = pluralStringResource(
                R.plurals.library_search_placeholder,
                games?.size ?: 0,
                games?.size ?: 0,
            ),
            clearContentDescription = stringResource(R.string.btn_clear),
            modifier = modifier,
        )
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.library_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = colors.text,
                    maxLines = 1,
                )
                if (totals != null) {
                    Text(
                        totals,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        maxLines = if (games.isNullOrEmpty()) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (showSearch && !compact) {
                Spacer(Modifier.width(16.dp))
                search(Modifier.width(300.dp))
            }
            Spacer(Modifier.width(10.dp))
            AddMenuButton(enabledPlugins, onAddGame, onOpenSource, onOpenSourcesManager)
        }
        if (showSearch && compact) search(Modifier.fillMaxWidth())
    }
}

/** "+ Add": a local .exe, any enabled game source, or the source manager. */
@Composable
private fun AddMenuButton(
    enabledPlugins: List<DiscoveredPlugin>,
    onAddGame: () -> Unit,
    onOpenSource: (String) -> Unit,
    onOpenSourcesManager: () -> Unit,
) {
    val colors = Amphora.colors
    var open by remember { mutableStateOf(false) }
    Box {
        AmphoraButton(
            stringResource(R.string.btn_add),
            { open = true },
            kind = ButtonKind.Secondary,
            icon = Icons.Outlined.Add,
        )
        AmphoraMenu(expanded = open, onDismiss = { open = false }, minWidth = 260.dp) {
            AmphoraMenuItem(
                stringResource(R.string.sources_local_folder),
                onClick = {
                    open = false
                    onAddGame()
                },
                detail = stringResource(R.string.library_add_local_detail),
                icon = Icons.Outlined.Folder,
            )
            AmphoraMenuDivider()
            AmphoraMenuLabel(stringResource(R.string.plugins_title))
            enabledPlugins.forEach { plugin ->
                AmphoraMenuItem(
                    plugin.displayName.ifBlank { plugin.pluginId },
                    onClick = {
                        open = false
                        onOpenSource(plugin.pluginId)
                    },
                    detail = stringResource(R.string.library_add_source_detail),
                    icon = Icons.Outlined.Explore,
                    iconTint = colors.accent,
                )
            }
            AmphoraMenuItem(
                stringResource(R.string.catalog_manage_sources),
                onClick = {
                    open = false
                    onOpenSourcesManager()
                },
                icon = Icons.Outlined.Extension,
            )
        }
    }
}

@Composable
private fun EmptyLibraryActions(
    firstSource: DiscoveredPlugin?,
    onOpenSource: (String) -> Unit,
    onAddGame: () -> Unit,
    onOpenSourcesManager: () -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (firstSource != null) {
            AmphoraButton(
                firstSource.displayName.ifBlank { firstSource.pluginId },
                { onOpenSource(firstSource.pluginId) },
                kind = ButtonKind.Primary,
                icon = Icons.Outlined.Explore,
            )
        }
        AmphoraButton(
            stringResource(R.string.sources_local_folder),
            onAddGame,
            kind = if (firstSource == null) ButtonKind.Primary else ButtonKind.Secondary,
            icon = Icons.Outlined.Folder,
        )
        if (firstSource == null) {
            AmphoraButton(
                stringResource(R.string.catalog_manage_sources),
                onOpenSourcesManager,
                kind = ButtonKind.Secondary,
                icon = Icons.Outlined.Extension,
            )
        }
    }
}

/** A grid's section header: title, how many, and the sort switch. */
@Composable
private fun GridHeader(title: String, count: Int, sort: LibrarySort, showSort: Boolean, onSort: (LibrarySort) -> Unit) {
    val sortLabels = mapOf(
        LibrarySort.Recent to stringResource(R.string.library_sort_recent),
        LibrarySort.Name to stringResource(R.string.library_sort_name),
        LibrarySort.Playtime to stringResource(R.string.library_sort_playtime),
    )
    SectionHeader("$title · $count", Modifier.padding(top = 4.dp)) {
        if (showSort) {
            Segmented(
                options = LibrarySort.entries,
                selected = sort,
                onSelect = onSort,
                label = { sortLabels.getValue(it) },
            )
        }
    }
}

/**
 * Cover grid cells: six across a landscape tablet (a full row under the Hero), three on a ~500dp
 * portrait, two on phones under 400dp, so titles and playtime stay whole.
 */
private fun ScreenLayout.gameColumns(compact: Boolean): Int =
    columns(if (compact) 136.dp else 140.dp, gridSpacing(compact))

private fun gridSpacing(compact: Boolean): Dp = if (compact) 10.dp else 14.dp

private fun androidx.compose.foundation.lazy.LazyListScope.gameGrid(
    games: List<Game>,
    layout: ScreenLayout,
    liveGameId: String?,
    sourceOf: (String) -> GameSource?,
    onOpenGame: (String) -> Unit,
) {
    val compact = layout.width < 600.dp
    gridItems(
        games,
        layout.gameColumns(compact),
        key = { it.id },
        contentType = "games",
        spacing = gridSpacing(compact),
    ) { game ->
        GameCard(
            game = game,
            source = sourceOf(game.id),
            running = liveGameId == game.id,
            onOpen = { onOpenGame(game.id) },
        )
    }
}

/** The Wine utilities, folded away until asked for: the library is for games. */
@Composable
private fun UtilitiesPanel(
    expanded: Boolean,
    ready: Boolean,
    canLaunch: Boolean,
    columns: Int,
    gate: LaunchGate,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val count = BuiltinTool.entries.size
    DisclosurePanel(
        title = stringResource(R.string.library_section_tools),
        expanded = expanded,
        onToggle = onToggle,
        modifier = modifier,
        icon = Icons.Outlined.Terminal,
        summary = stringResource(if (ready) R.string.library_tools_ready else R.string.library_tools_need_runtime),
        toggleLabel =
        if (expanded) {
            stringResource(R.string.library_utilities_toggle_collapse)
        } else {
            pluralStringResource(R.plurals.library_utilities_toggle_expand, count, count)
        },
        headerTrailing = { Tag("$count") },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BuiltinTool.entries.chunked(columns.coerceAtLeast(1)).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { tool ->
                        Box(Modifier.weight(1f)) { ToolTile(tool, enabled = canLaunch, gate = gate, inset = true) }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun playTotal(games: List<Game>): String {
    val seconds = games.sumOf { it.playSeconds }
    return when {
        seconds < 60 -> stringResource(R.string.play_total_minutes, 0)
        seconds < 3600 -> stringResource(R.string.play_total_minutes, seconds / 60)
        else -> stringResource(R.string.play_total_hours, "%.1f".format(java.util.Locale.ROOT, seconds / 3600.0))
    }
}

/** Where a plugin-installed game came from, and the store cover to fall back on. */
private data class GameSource(val label: String, val cover: StoreCoverRef)

@Composable
private fun HeroGameCard(
    game: Game,
    source: GameSource?,
    artwork: GameArtwork,
    resolved: ResolvedSettings?,
    prefix: PrefixInfo?,
    running: Boolean,
    canLaunch: Boolean,
    wide: Boolean,
    onOpen: () -> Unit,
    onPlay: (Rect?) -> Unit,
    onResume: () -> Unit,
) {
    val colors = Amphora.colors
    val now by rememberNow(periodMillis = 60_000)
    var playBounds by remember { mutableStateOf<Rect?>(null) }
    val meta = buildList {
        game.lastPlayedAt?.let { add(formatAgo(it, now)) }
        if (game.playSeconds > 0L) add(formatHeroPlaytime(game.playSeconds))
    }.joinToString(" · ")
    val buttonSize = if (wide) ButtonSize.Large else ButtonSize.Compact
    GameStage(
        game = game,
        artwork = artwork,
        resolved = resolved,
        prefix = prefix,
        running = running,
        wide = wide,
        title = game.title,
        onClick = onOpen,
        onClickLabel = stringResource(R.string.library_open_game, game.title),
        eyebrowTrailing = { if (source != null) Tag(text = source.label, tone = Tone.Accent) },
        body = {
            Text(
                meta.ifEmpty { stringResource(R.string.library_never_played) },
                style = Amphora.type.mono,
                color = colors.textMuted,
                maxLines = 1,
            )
        },
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(if (wide) 12.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (running) {
                AmphoraButton(
                    stringResource(R.string.game_btn_resume),
                    onClick = onResume,
                    kind = ButtonKind.Primary,
                    size = buttonSize,
                    icon = Icons.Outlined.PlayArrow,
                )
            } else {
                AmphoraButton(
                    stringResource(R.string.game_btn_play),
                    onClick = { onPlay(playBounds) },
                    modifier =
                    Modifier.launchAnchor(LocalAppGraph.current.launcher.anchors, LaunchTarget.Play(game)) {
                        playBounds = it
                    },
                    kind = ButtonKind.Primary,
                    size = buttonSize,
                    icon = Icons.Outlined.PlayArrow,
                    enabled = canLaunch,
                )
            }
            AmphoraButton(
                stringResource(R.string.library_hero_details),
                onClick = onOpen,
                kind = ButtonKind.Secondary,
                size = buttonSize,
                icon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            )
        }
    }
}

@Composable
private fun formatHeroPlaytime(seconds: Long): String {
    val mins = seconds / 60L
    return when {
        mins < 1L -> stringResource(R.string.playtime_less_than_min)
        mins < 60L -> stringResource(R.string.playtime_minutes, mins)
        else -> stringResource(R.string.playtime_hours_minutes, mins / 60L, mins % 60L)
    }
}

/** Playtime short enough for a card footer: "45 min", "12.5 hr". */
@Composable
private fun formatCardPlaytime(seconds: Long): String = when {
    seconds < 60L -> stringResource(R.string.playtime_less_than_min)
    seconds < 3600L -> stringResource(R.string.play_total_minutes, (seconds / 60L).toInt())
    else -> stringResource(R.string.play_total_hours, "%.1f".format(java.util.Locale.ROOT, seconds / 3600.0))
}

@Composable
private fun GameCard(game: Game, source: GameSource?, running: Boolean, onOpen: () -> Unit) {
    val colors = Amphora.colors
    val now by rememberNow(periodMillis = 60_000)
    val artwork = rememberGameArtwork(game, source?.cover)
    val playedAt = game.lastPlayedAt
    val meta =
        when {
            playedAt == null -> stringResource(R.string.library_never_played)
            game.playSeconds <= 0L -> formatAgo(playedAt, now)
            else -> "${formatAgo(playedAt, now)} · ${formatCardPlaytime(game.playSeconds)}"
        }
    CoverCard(
        title = game.title,
        onClick = onOpen,
        meta = meta,
        edge = if (running) colors.ok.copy(alpha = 0.55f) else null,
        onClickLabel = stringResource(R.string.library_open_game, game.title),
    ) { coverShape ->
        GameCover(
            seed = game.id,
            title = game.title,
            icon = artwork.icon,
            cover = artwork.cover,
            palette = artwork.palette,
            shape = coverShape,
            bordered = false,
            modifier = Modifier.fillMaxWidth(),
        )
        if (running) {
            CoverBadge(
                stringResource(R.string.pill_running),
                tone = Tone.Ok,
                dot = true,
                pulse = true,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
            )
        }
        if (source != null) {
            CoverBadge(
                source.label,
                tone = Tone.Accent,
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).widthIn(max = 132.dp),
            )
        }
    }
}

@Composable
private fun ToolTile(tool: BuiltinTool, enabled: Boolean, gate: LaunchGate, inset: Boolean = false) {
    val colors = Amphora.colors
    var tileBounds by remember { mutableStateOf<Rect?>(null) }
    Panel(
        modifier =
        Modifier
            .fillMaxWidth()
            .launchAnchor(LocalAppGraph.current.launcher.anchors, LaunchTarget.Tool(tool)) { tileBounds = it }
            .alpha(if (enabled) 1f else 0.5f),
        color = if (inset) colors.surfaceRaised else colors.surface,
        shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(12.dp),
        onClick = if (enabled) ({ gate.request(LaunchTarget.Tool(tool), tileBounds, accentMorph = false) }) else null,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(tool.icon, tint = colors.accent)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(tool.titleRes),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.text,
                        maxLines = 1,
                    )
                    Text(tool.command.first(), style = Amphora.type.monoSmall, color = colors.textFaint, maxLines = 1)
                }
                Text(
                    stringResource(tool.detailRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val BuiltinTool.icon: ImageVector
    get() =
        when (this) {
            BuiltinTool.Console -> Icons.Outlined.Terminal
            BuiltinTool.Notepad -> Icons.Outlined.EditNote
            BuiltinTool.Explorer -> Icons.Outlined.FolderOpen
            BuiltinTool.Regedit -> Icons.Outlined.AccountTree
            BuiltinTool.Winecfg -> Icons.Outlined.Tune
            BuiltinTool.TaskManager -> Icons.Outlined.QueryStats
            BuiltinTool.Control -> Icons.Outlined.SettingsApplications
            BuiltinTool.Minesweeper -> Icons.Outlined.GridOn
        }
