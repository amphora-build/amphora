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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import build.amphora.plugin.host.TrustStatus
import build.amphora.plugins.DownloadsSideSheet
import build.amphora.plugins.DownloadsSummaryBar
import build.amphora.plugins.controlInstall
import build.amphora.plugins.retryInstall
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.library.BuiltinTool
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionState
import build.amphora.shell.ContentMaxWidth
import build.amphora.shell.LocalSearchRequests
import build.amphora.shell.Screen
import build.amphora.shell.ScreenLayout
import build.amphora.shell.gridItems
import build.amphora.shell.quickActionTarget
import build.amphora.shell.rememberLaunchGate
import build.amphora.shell.rememberNow
import build.amphora.system.StorageAccess
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.Callout
import build.amphora.ui.components.CoverBadge
import build.amphora.ui.components.CoverCard
import build.amphora.ui.components.EmptyState
import build.amphora.ui.components.GameCover
import build.amphora.ui.components.Panel
import build.amphora.ui.components.SearchField
import build.amphora.ui.components.SectionHeader
import build.amphora.ui.components.Segmented
import build.amphora.ui.components.Tone
import build.amphora.ui.components.defaultCoverPalette
import build.amphora.ui.format.Formats
import build.amphora.ui.format.formatAgo
import build.amphora.ui.theme.Amphora

private val QUICK_START_TOOLS = listOf(BuiltinTool.Minesweeper, BuiltinTool.Console)

/** Screen top padding + the header row + list spacing: where the spotlight stage starts. */
private val STAGE_HEADER_BAND = 92.dp

/** Phones put search on a second header row. */
private val STAGE_HEADER_BAND_COMPACT = 116.dp

/** How far the stage art runs on under the Recent shelf before it has melted into the canvas. */
private val STAGE_BLEED = 120.dp

/** Below this many games a title filter is noise; the grid fits on a screen or two. */
private const val SEARCH_MIN_GAMES = 6

@Composable
fun LibraryScreen(
    onOpenGame: (String) -> Unit,
    onAddGame: () -> Unit,
    onOpenStore: () -> Unit,
    onOpenLog: (String) -> Unit,
    onOpenGameSettings: (String) -> Unit,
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
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.All) }
    var downloadsSheetOpen by rememberSaveable { mutableStateOf(false) }
    var quick by remember { mutableStateOf<QuickTarget?>(null) }
    val openQuick: (Game) -> Unit = { game ->
        val source = sourceOf(game.id)
        quick = QuickTarget(game, source?.label, source?.cover)
    }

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
    // A game's normal end is told by the spotlight it returns to (that game, "just ended", with its
    // log one tap away); only tools, which have no spotlight, still get a toast.
    val endedInSpotlight = normalEnded?.takeIf { ended -> games.orEmpty().any { it.id == ended.gameId } }
    LaunchedEffect(normalEnded?.id) {
        val ended = normalEnded?.takeIf { it !== endedInSpotlight } ?: return@LaunchedEffect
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
    val density = LocalDensity.current
    // How far the list has carried the stage up: the header and spotlight are the first two items.
    val stageScrollPx by remember(listState, density) {
        derivedStateOf {
            when (listState.firstVisibleItemIndex) {
                0 -> listState.firstVisibleItemScrollOffset.toFloat()
                1 -> with(density) { STAGE_HEADER_BAND.toPx() } + listState.firstVisibleItemScrollOffset
                else -> Float.MAX_VALUE
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val gutter = if (maxWidth < 600.dp) 12.dp else 28.dp
        val stageHeight = spotlightStageHeight(minOf(maxWidth, ContentMaxWidth) - gutter * 2)
        val headerBand = if (maxWidth < 600.dp) STAGE_HEADER_BAND_COMPACT else STAGE_HEADER_BAND
        if (hero != null) {
            SpotlightBackdrop(
                game = hero,
                artwork = heroArtwork ?: GameArtwork(),
                height = headerBand + stageHeight + STAGE_BLEED,
                headerBand = headerBand,
                scrollPx = stageScrollPx,
            )
        }
        Screen(
            title = stringResource(R.string.library_title),
            state = listState,
            header = {
                LibraryHeader(
                    games = games,
                    query = ui.query,
                    onQuery = model::setQuery,
                    onAddGame = onAddGame,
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
                                    EmptyLibraryActions(onOpenStore = onOpenStore, onAddGame = onAddGame)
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
                        gameGrid(matches, layout, ui.liveGameId, sourceOf, onOpenGame, openQuick)
                    }
                }
                else -> {
                    val spotlight = hero!!
                    item(key = "spotlight", contentType = "hero") {
                        SpotlightBanner(
                            game = spotlight,
                            sourceLabel = sourceOf(spotlight.id)?.label,
                            artwork = heroArtwork ?: GameArtwork(),
                            resolved = ui.heroSettings,
                            running = ui.liveGameId == spotlight.id,
                            canLaunch = ui.canLaunch,
                            onOpen = { onOpenGame(spotlight.id) },
                            onPlay = { origin -> gate.request(LaunchTarget.Play(spotlight), origin) },
                            onResume = model::resume,
                            justEnded = endedInSpotlight?.takeIf { it.gameId == spotlight.id },
                            onOpenLog = onOpenLog,
                            height = stageHeight,
                            onMore = { openQuick(spotlight) },
                        )
                    }
                    val recent = ui.recent
                    if (recent.size >= 2) {
                        item(key = "recent", contentType = "shelf") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                SectionHeader(stringResource(R.string.library_section_recent))
                                RecentShelf(
                                    games = recent,
                                    selectedId = spotlight.id,
                                    artworkOf = { rememberGameArtwork(it, sourceOf(it.id)?.cover) },
                                    onSelect = model::spotlight,
                                    onOpen = onOpenGame,
                                    onQuick = openQuick,
                                    capsuleWidth = shelfCapsuleWidth(layout.width),
                                )
                            }
                        }
                    }
                    val hasStore = games.any { managedGames.containsKey(it.id) }
                    val hasLocal = games.any { !managedGames.containsKey(it.id) }
                    val activeFilter = if (hasStore && hasLocal) filter else LibraryFilter.All
                    val shown = ui.all.filter { game ->
                        when (activeFilter) {
                            LibraryFilter.All -> true
                            LibraryFilter.Store -> managedGames.containsKey(game.id)
                            LibraryFilter.Local -> !managedGames.containsKey(game.id)
                        }
                    }
                    item(key = "all-games-header", contentType = "section") {
                        GridHeader(
                            title = stringResource(R.string.library_section_all),
                            count = shown.size,
                            sort = ui.sort,
                            showSort = games.size >= 3,
                            onSort = model::setSort,
                            filter = activeFilter.takeIf { hasStore && hasLocal },
                            onFilter = { filter = it },
                            compact = !layout.wide,
                        )
                    }
                    gameGrid(shown, layout, ui.liveGameId, sourceOf, onOpenGame, openQuick)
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
        GameQuickActions(
            target = quick,
            running = quick?.game?.id != null && quick?.game?.id == ui.liveGameId,
            canLaunch = ui.canLaunch,
            onDismiss = { quick = null },
            onPlay = { game -> gate.request(LaunchTarget.Play(game), null) },
            onResume = model::resume,
            onOpen = onOpenGame,
            onOpenSettings = onOpenGameSettings,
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
private fun LibraryHeader(games: List<Game>?, query: String, onQuery: (String) -> Unit, onAddGame: () -> Unit) {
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
    val searchFocus = remember { FocusRequester() }
    val searchRequests = LocalSearchRequests.current
    LaunchedEffect(searchRequests, showSearch) {
        if (showSearch) {
            searchRequests.collect {
                withFrameNanos {}
                runCatching { searchFocus.requestFocus() }
                searchRequests.resetReplayCache()
            }
        }
    }
    val search = @Composable { modifier: Modifier ->
        SearchField(
            focusRequester = searchFocus,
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
            AmphoraButton(
                stringResource(R.string.btn_add),
                onAddGame,
                kind = ButtonKind.Secondary,
                icon = Icons.Outlined.Add,
            )
        }
        if (showSearch && compact) search(Modifier.fillMaxWidth())
    }
}

@Composable
private fun EmptyLibraryActions(onOpenStore: () -> Unit, onAddGame: () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AmphoraButton(
            stringResource(R.string.library_browse_store),
            onOpenStore,
            kind = ButtonKind.Primary,
            icon = Icons.Outlined.Storefront,
        )
        AmphoraButton(
            stringResource(R.string.library_add_local),
            onAddGame,
            kind = ButtonKind.Secondary,
            icon = Icons.Outlined.Folder,
        )
    }
}

/** Which games the grid shows: everything, store installs, or local executables. */
private enum class LibraryFilter { All, Store, Local }

/** A grid's section header: title and count, the source filter, and the sort switch. */
@Composable
private fun GridHeader(
    title: String,
    count: Int,
    sort: LibrarySort,
    showSort: Boolean,
    onSort: (LibrarySort) -> Unit,
    filter: LibraryFilter? = null,
    onFilter: (LibraryFilter) -> Unit = {},
    compact: Boolean = false,
) {
    val sortLabels = mapOf(
        LibrarySort.Recent to stringResource(R.string.library_sort_recent),
        LibrarySort.Name to stringResource(R.string.library_sort_name),
        LibrarySort.Playtime to stringResource(R.string.library_sort_playtime),
    )
    val filterLabels = mapOf(
        LibraryFilter.All to stringResource(R.string.library_filter_all),
        LibraryFilter.Store to stringResource(R.string.library_filter_store),
        LibraryFilter.Local to stringResource(R.string.library_filter_local),
    )
    val filterControl = @Composable {
        if (filter != null) {
            Segmented(
                options = LibraryFilter.entries,
                selected = filter,
                onSelect = onFilter,
                label = { filterLabels.getValue(it) },
            )
        }
    }
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader("$title · $count") {
            if (!compact) filterControl()
            if (showSort) {
                Spacer(Modifier.width(10.dp))
                Segmented(
                    options = LibrarySort.entries,
                    selected = sort,
                    onSelect = onSort,
                    label = { sortLabels.getValue(it) },
                )
            }
        }
        if (compact) filterControl()
    }
}

/**
 * Header-ratio cells (the store art's own shape, as in the catalog): four across a landscape
 * tablet, two or three on portrait, so titles and playtime stay whole.
 */
private fun ScreenLayout.gameColumns(compact: Boolean): Int =
    columns(if (compact) 168.dp else 216.dp, gridSpacing(compact))

private fun gridSpacing(compact: Boolean): Dp = if (compact) 10.dp else 14.dp

private fun androidx.compose.foundation.lazy.LazyListScope.gameGrid(
    games: List<Game>,
    layout: ScreenLayout,
    liveGameId: String?,
    sourceOf: (String) -> GameSource?,
    onOpenGame: (String) -> Unit,
    onQuick: (Game) -> Unit,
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
            onQuick = { onQuick(game) },
        )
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

/** Playtime short enough for a card footer: "45 min", "12.5 hr". */
@Composable
private fun formatCardPlaytime(seconds: Long): String = when {
    seconds < 60L -> stringResource(R.string.playtime_less_than_min)
    seconds < 3600L -> stringResource(R.string.play_total_minutes, (seconds / 60L).toInt())
    else -> stringResource(R.string.play_total_hours, "%.1f".format(java.util.Locale.ROOT, seconds / 3600.0))
}

@Composable
private fun GameCard(game: Game, source: GameSource?, running: Boolean, onOpen: () -> Unit, onQuick: () -> Unit) {
    val colors = Amphora.colors
    val now by rememberNow(periodMillis = 60_000)
    val artwork = rememberGameArtwork(game, source?.cover)
    val playedAt = game.lastPlayedAt
    val meta =
        when {
            playedAt == null -> stringResource(R.string.library_never_played)
            game.playSeconds < 60L -> formatAgo(playedAt, now)
            else -> "${formatAgo(playedAt, now)} · ${formatCardPlaytime(game.playSeconds)}"
        }
    CoverCard(
        title = game.title,
        onClick = onOpen,
        meta = meta,
        edge = if (running) colors.ok.copy(alpha = 0.55f) else null,
        onClickLabel = stringResource(R.string.library_open_game, game.title),
        onLongClick = onQuick,
        onLongClickLabel = stringResource(R.string.library_more_actions, game.title),
        modifier = Modifier.quickActionTarget(onQuick),
    ) { coverShape ->
        GameCover(
            seed = game.id,
            title = game.title,
            icon = artwork.icon,
            cover = artwork.cover,
            palette = artwork.palette,
            shape = coverShape,
            bordered = false,
            aspectRatio = HEADER_RATIO,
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
