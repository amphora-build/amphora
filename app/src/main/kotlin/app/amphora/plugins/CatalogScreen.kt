package app.amphora.plugins

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityOptionsCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.amphora.LocalAppGraph
import app.amphora.Message
import app.amphora.R
import app.amphora.plugin.SourceGame
import app.amphora.plugin.host.ActiveInstall
import app.amphora.plugin.host.DiscoveredPlugin
import app.amphora.plugin.host.HandshakeResult
import app.amphora.plugin.host.TrustStatus
import app.amphora.sdk.session.LaunchTarget
import app.amphora.shell.LaunchGate
import app.amphora.shell.Screen
import app.amphora.shell.ScreenLayout
import app.amphora.shell.gridItems
import app.amphora.shell.rememberLaunchGate
import app.amphora.ui.components.AmphoraButton
import app.amphora.ui.components.AmphoraSideSheet
import app.amphora.ui.components.ButtonKind
import app.amphora.ui.components.ButtonSize
import app.amphora.ui.components.Chip
import app.amphora.ui.components.EmptyState
import app.amphora.ui.components.GameCover
import app.amphora.ui.components.Hairline
import app.amphora.ui.components.IconAction
import app.amphora.ui.components.IconTile
import app.amphora.ui.components.ListRow
import app.amphora.ui.components.Panel
import app.amphora.ui.components.ProgressTrack
import app.amphora.ui.components.Readout
import app.amphora.ui.components.SectionHeader
import app.amphora.ui.components.SectionLabel
import app.amphora.ui.components.StatusDot
import app.amphora.ui.components.StatusPill
import app.amphora.ui.components.Tone
import app.amphora.ui.format.Formats
import app.amphora.ui.theme.Amphora
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Permanent Sources tab: shows where games come from (remote plugin sources + local folder import).
 * With zero enabled plugins it presents a clean landing page for local folder import and installed
 * plugin management; with >=1 enabled plugins it opens the active source directly with an always-
 * visible source switcher dropdown in the title.
 */
@Composable
fun SourcesScreen(
    selectedPluginId: String?,
    onSelectPlugin: (String?) -> Unit,
    onOpenGame: (String) -> Unit,
    onOpenLocalFolder: () -> Unit,
    onOpenSources: () -> Unit,
) {
    val graph = LocalAppGraph.current
    val plugins by graph.plugins.plugins.collectAsStateWithLifecycle()
    val enabled = remember(plugins) { plugins.filter { it.trust == TrustStatus.Enabled } }
    val activeId = enabled.firstOrNull { it.pluginId == selectedPluginId }?.pluginId ?: enabled.firstOrNull()?.pluginId

    LaunchedEffect(activeId) {
        if (activeId != null && selectedPluginId != activeId) onSelectPlugin(activeId)
    }

    if (activeId == null) {
        EmptySourcesLanding(
            discovered = plugins,
            onOpenLocalFolder = onOpenLocalFolder,
            onOpenSources = onOpenSources,
        )
        return
    }

    CatalogScreen(
        pluginId = activeId,
        onBack = null,
        onOpenGame = onOpenGame,
        onOpenLocalFolder = onOpenLocalFolder,
        onOpenSources = onOpenSources,
        allPlugins = plugins,
        onSelectPlugin = onSelectPlugin,
    )
}

@Composable
private fun EmptySourcesLanding(
    discovered: List<DiscoveredPlugin>,
    onOpenLocalFolder: () -> Unit,
    onOpenSources: () -> Unit,
) {
    val colors = Amphora.colors
    Screen(
        title = stringResource(R.string.tab_sources),
        overline = "Sources",
        actions = {
            AmphoraButton(
                stringResource(R.string.catalog_manage_sources),
                onOpenSources,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.Extension,
            )
        },
    ) {
        item(key = "local-folder") {
            Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(6.dp)) {
                ListRow(
                    title = stringResource(R.string.sources_local_folder),
                    detail = stringResource(R.string.sources_local_folder_detail),
                    leading = { IconTile(Icons.Outlined.Folder) },
                    trailing = {
                        Icon(
                            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            contentDescription = null,
                            tint = colors.textFaint,
                        )
                    },
                    onClick = onOpenLocalFolder,
                )
            }
        }
        item(key = "plugins-guide") {
            Panel(Modifier.fillMaxWidth()) {
                EmptyState(
                    icon = Icons.Outlined.Extension,
                    title = if (discovered.isNotEmpty()) {
                        stringResource(R.string.plugins_section_installed)
                    } else {
                        stringResource(R.string.plugins_empty_title)
                    },
                    detail = stringResource(R.string.sources_empty_guide),
                    action = {
                        AmphoraButton(
                            stringResource(R.string.catalog_manage_sources),
                            onOpenSources,
                            kind = ButtonKind.Primary,
                            icon = Icons.Outlined.Extension,
                        )
                    },
                )
            }
        }
    }
}

/**
 * One enabled game source plugin: ultra-compact 2-row header (source switcher dropdown + inline
 * search + refresh; feed & filter chips + count), 4:3 cover grid with infinite scroll prefetch,
 * collapsible active downloads bar, and a swipeable [AmphoraSideSheet] detail drawer.
 */
@Composable
fun CatalogScreen(
    pluginId: String,
    onBack: (() -> Unit)?,
    onOpenGame: (String) -> Unit,
    onOpenLocalFolder: (() -> Unit)? = null,
    onOpenSources: (() -> Unit)? = null,
    allPlugins: List<DiscoveredPlugin> = emptyList(),
    onSelectPlugin: ((String) -> Unit)? = null,
) {
    val graph = LocalAppGraph.current
    val context = LocalContext.current
    val gate = rememberLaunchGate()
    val model = viewModel(key = "catalog:$pluginId") { CatalogViewModel(graph, pluginId) }
    val ui by model.ui.collectAsStateWithLifecycle()
    val plugin by model.plugin.collectAsStateWithLifecycle()
    val installs by model.installs.collectAsStateWithLifecycle()
    val detail by model.detail.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var installsExpanded by rememberSaveable(pluginId) { mutableStateOf(false) }

    val setup = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        model.onSetupReturned()
    }
    val openSetup = { intent: PendingIntent ->
        try {
            setup.launch(IntentSenderRequest.Builder(intent).build(), setupOptions())
        } catch (e: RuntimeException) {
            graph.messages.show(
                graph.string(R.string.catalog_setup_failed, e.message ?: e.javaClass.simpleName),
                Message.Tone.Error,
            )
        }
    }
    val openBrowser: (String) -> Unit = { rawUrl ->
        val uri = runCatching { rawUrl.toUri() }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        if (uri != null && (scheme == "https" || scheme == "http")) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        }
    }

    val connected = ui.connection as? CatalogConnection.Connected
    val info = connected?.handshake?.info
    val name = plugin?.displayName?.ifBlank { null } ?: info?.displayName ?: pluginId
    val ready = connected != null && !connected.handshake.needsSetup
    val displayedGames = remember(ui, installs) { ui.filteredGames(installs) }
    val hasNextPage = if (ui.isRemoteSearch) ui.searchNextPageToken != null else ui.nextPageToken != null
    val isBusy = if (ui.isRemoteSearch) ui.searching else ui.loading

    // True infinite scroll: prefetch the next page automatically when within 2 rows of the bottom.
    LaunchedEffect(listState, ui.isRemoteSearch, ui.selectedFeedId, ui.filter, hasNextPage) {
        if (!hasNextPage || ui.filter == CatalogFilter.Installed) return@LaunchedEffect
        snapshotFlow {
            val infoLayout = listState.layoutInfo
            val last = infoLayout.visibleItemsInfo.lastOrNull()?.index ?: -1
            last to infoLayout.totalItemsCount
        }.distinctUntilChanged().collect { (last, total) ->
            if (total > 0 && last >= total - 3) {
                model.loadMore()
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wideScreen = maxWidth >= 600.dp

        Screen(
            title = name,
            onBack = onBack,
            state = listState,
            header = {
                CompactSourcesHeader(
                    sourceName = name,
                    accountName = info?.accountName,
                    onBack = onBack,
                    allPlugins = allPlugins,
                    activePluginId = pluginId,
                    setupIntent = if (ready) info?.setupIntent else null,
                    onSelectPlugin = onSelectPlugin,
                    onOpenSetup = openSetup,
                    onOpenLocalFolder = onOpenLocalFolder,
                    onOpenSources = onOpenSources,
                    ready = ready,
                    canSearch = connected?.canSearch == true,
                    query = ui.query,
                    onQuery = model::setQuery,
                    onSubmitSearch = model::submitSearch,
                    refreshing = isBusy || ui.connection == CatalogConnection.Connecting,
                    onRefresh = { if (ready) model.reload() else model.connect() },
                    feeds = connected?.feeds.orEmpty(),
                    selectedFeedId = ui.selectedFeedId,
                    onSelectFeed = model::selectFeed,
                    filter = ui.filter,
                    onSelectFilter = model::setFilter,
                    isRemoteSearch = ui.isRemoteSearch,
                    countText = if ((if (ui.isRemoteSearch) ui.searchLoaded else ui.loaded) && ready) {
                        displayedGames.size.toString() +
                            if (hasNextPage && ui.filter != CatalogFilter.Installed) "+" else ""
                    } else {
                        null
                    },
                )
            },
        ) { layout ->
            val active = installs.installs
            if (active.isNotEmpty()) {
                item(key = "installs") {
                    CollapsibleInstallsPanel(
                        installs = active,
                        expanded = installsExpanded,
                        onToggle = { installsExpanded = !installsExpanded },
                        titleOf = { install ->
                            install.title
                                ?: installs.games.firstOrNull { it.id == install.gameId }?.title
                                ?: ui.games.firstOrNull { it.sourceGameId == install.sourceGameId }?.title
                                ?: ui.searchResults.firstOrNull { it.sourceGameId == install.sourceGameId }?.title
                                ?: install.sourceGameId
                        },
                        source = name,
                        onControl = { install, action -> model.control(install, action) },
                        onRetry = { model.retry(it) },
                        onOpenGame = onOpenGame,
                    )
                }
            }
            when (val connection = ui.connection) {
                CatalogConnection.Connecting ->
                    item(key = "state") {
                        Panel(Modifier.fillMaxWidth()) {
                            SectionHeader(stringResource(R.string.catalog_connecting, name), tag = "Binding")
                            ProgressTrack(null, ticks = false, height = 4.dp)
                        }
                    }
                CatalogConnection.Unavailable ->
                    item(key = "state") {
                        Problem(
                            stringResource(R.string.catalog_unavailable_title),
                            stringResource(R.string.catalog_unavailable_detail),
                            model::connect,
                        )
                    }
                is CatalogConnection.Failed ->
                    item(key = "state") {
                        Problem(stringResource(R.string.catalog_failed_title), connection.message, model::connect)
                    }
                is CatalogConnection.Connected ->
                    if (connection.handshake.needsSetup) {
                        item(key = "state") { NeedsSetup(connection.handshake, openSetup) }
                    } else {
                        catalogGrid(layout, ui, displayedGames, installs, connection.canInstall, model)
                    }
            }
        }

        val currentDetail = detail
        var retainedDetail by remember { mutableStateOf<GameDetail?>(null) }
        if (currentDetail != null) retainedDetail = currentDetail

        AmphoraSideSheet(
            visible = currentDetail != null,
            onDismiss = model::closeGame,
            width = if (wideScreen) 420.dp else null,
        ) {
            val activeDetail = currentDetail ?: retainedDetail ?: return@AmphoraSideSheet
            GameDetailSheetContent(
                detail = activeDetail,
                installs = installs,
                sourceName = name,
                canInstall = connected?.canInstall == true,
                cachedCover = model::cachedCover,
                loadCover = model::cover,
                gate = gate,
                onInstall = model::install,
                onControl = model::control,
                onRetryInstall = model::retry,
                onOpenGame = { id ->
                    model.closeGame()
                    onOpenGame(id)
                },
                onOpenBrowser = openBrowser,
                onRetryDetail = model::retryDetail,
                onDismiss = model::closeGame,
            )
        }
    }
}

/**
 * Ultra-compact 2-row Sources header:
 * - Row 1 (48dp): permanent source switcher pill (`itch.io ▾`) + elastic search field + refresh
 * - Row 2 (36dp): horizontal feed & filter chips + right-aligned live count
 */
@Composable
private fun CompactSourcesHeader(
    sourceName: String,
    accountName: String?,
    onBack: (() -> Unit)?,
    allPlugins: List<DiscoveredPlugin>,
    activePluginId: String,
    setupIntent: PendingIntent?,
    onSelectPlugin: ((String) -> Unit)?,
    onOpenSetup: (PendingIntent) -> Unit,
    onOpenLocalFolder: (() -> Unit)?,
    onOpenSources: (() -> Unit)?,
    ready: Boolean,
    canSearch: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    feeds: List<app.amphora.plugin.CatalogFeed>,
    selectedFeedId: String?,
    onSelectFeed: (String?) -> Unit,
    filter: CatalogFilter,
    onSelectFilter: (CatalogFilter) -> Unit,
    isRemoteSearch: Boolean,
    countText: String?,
) {
    val colors = Amphora.colors
    var menuOpen by remember { mutableStateOf(false) }
    var searchExpanded by rememberSaveable(activePluginId) { mutableStateOf(false) }
    val enabledPlugins = remember(allPlugins) { allPlugins.filter { it.trust == TrustStatus.Enabled } }
    val pendingPlugins = remember(allPlugins) { allPlugins.filter { it.trust == TrustStatus.Available } }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Row 1: Source switcher + Search + Refresh
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val inlineSearch = maxWidth >= 420.dp
            if (!inlineSearch && searchExpanded && ready) {
                Row(
                    Modifier.fillMaxWidth().height(44.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconAction(
                        Icons.AutoMirrored.Outlined.ArrowBack,
                        stringResource(R.string.nav_back),
                        onClick = {
                            searchExpanded = false
                            if (query.isNotEmpty()) onQuery("")
                        },
                    )
                    CatalogSearchField(
                        query = query,
                        placeholder = stringResource(
                            if (canSearch) {
                                R.string.catalog_search_remote_hint
                            } else {
                                R.string.catalog_search_local_hint
                            },
                            sourceName,
                        ),
                        onQuery = onQuery,
                        onSubmit = onSubmitSearch,
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().height(44.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (onBack != null) {
                        IconAction(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.nav_back), onBack)
                    }
                    Box {
                        val pillShape = RoundedCornerShape(10.dp)
                        Row(
                            modifier = Modifier
                                .clip(pillShape)
                                .background(colors.surface)
                                .border(1.dp, colors.hairlineStrong, pillShape)
                                .clickable { menuOpen = true }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                sourceName,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.text,
                                maxLines = 1,
                            )
                            Icon(
                                Icons.Outlined.KeyboardArrowDown,
                                contentDescription = null,
                                tint = colors.textMuted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                            containerColor = colors.surfaceRaised,
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            if (enabledPlugins.isNotEmpty() && onSelectPlugin != null) {
                                enabledPlugins.forEach { p ->
                                    val isActive = p.pluginId == activePluginId
                                    val label = p.displayName.ifBlank { p.pluginId }
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(
                                                    label,
                                                    color = if (isActive) colors.accent else colors.text,
                                                    fontWeight = if (isActive) {
                                                        FontWeight.SemiBold
                                                    } else {
                                                        FontWeight.Normal
                                                    },
                                                )
                                                if (isActive && !accountName.isNullOrBlank()) {
                                                    Text(
                                                        accountName,
                                                        style = Amphora.type.monoSmall,
                                                        color = colors.textMuted,
                                                    )
                                                }
                                            }
                                        },
                                        leadingIcon = {
                                            if (isActive) {
                                                Icon(
                                                    Icons.Outlined.Check,
                                                    contentDescription = null,
                                                    tint = colors.accent,
                                                )
                                            } else {
                                                Spacer(Modifier.size(20.dp))
                                            }
                                        },
                                        onClick = {
                                            menuOpen = false
                                            onSelectPlugin(p.pluginId)
                                        },
                                    )
                                }
                            } else if (!accountName.isNullOrBlank()) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(R.string.catalog_account, accountName),
                                            style = Amphora.type.monoSmall,
                                            color = colors.textMuted,
                                        )
                                    },
                                    onClick = { menuOpen = false },
                                )
                            }
                            if (setupIntent != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.sources_menu_account), color = colors.text) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Outlined.Settings,
                                            contentDescription = null,
                                            tint = colors.textMuted,
                                        )
                                    },
                                    onClick = {
                                        menuOpen = false
                                        onOpenSetup(setupIntent)
                                    },
                                )
                            }
                            if (pendingPlugins.isNotEmpty() && onOpenSources != null) {
                                HorizontalDivider(color = colors.hairline)
                                pendingPlugins.forEach { p ->
                                    DropdownMenuItem(
                                        text = {
                                            val name = p.displayName.ifBlank { p.pluginId }
                                            Text(
                                                "$name · ${stringResource(R.string.pill_available)}",
                                                color = colors.textMuted,
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Outlined.Extension,
                                                contentDescription = null,
                                                tint = colors.textFaint,
                                            )
                                        },
                                        onClick = {
                                            menuOpen = false
                                            onOpenSources()
                                        },
                                    )
                                }
                            }
                            if (onOpenLocalFolder != null || onOpenSources != null) {
                                HorizontalDivider(color = colors.hairline)
                            }
                            if (onOpenLocalFolder != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.sources_local_folder), color = colors.text) },
                                    leadingIcon = {
                                        Icon(Icons.Outlined.Folder, contentDescription = null, tint = colors.textMuted)
                                    },
                                    onClick = {
                                        menuOpen = false
                                        onOpenLocalFolder()
                                    },
                                )
                            }
                            if (onOpenSources != null) {
                                DropdownMenuItem(
                                    text = {
                                        Text(stringResource(R.string.catalog_manage_sources), color = colors.text)
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Outlined.Extension,
                                            contentDescription = null,
                                            tint = colors.textMuted,
                                        )
                                    },
                                    onClick = {
                                        menuOpen = false
                                        onOpenSources()
                                    },
                                )
                            }
                        }
                    }

                    if (ready && inlineSearch) {
                        CatalogSearchField(
                            query = query,
                            placeholder = stringResource(
                                if (canSearch) {
                                    R.string.catalog_search_remote_hint
                                } else {
                                    R.string.catalog_search_local_hint
                                },
                                sourceName,
                            ),
                            onQuery = onQuery,
                            onSubmit = onSubmitSearch,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                        if (ready) {
                            IconAction(
                                Icons.Outlined.Search,
                                stringResource(R.string.catalog_section_search_results),
                                onClick = { searchExpanded = true },
                            )
                        }
                    }

                    IconAction(
                        Icons.Outlined.Refresh,
                        stringResource(R.string.btn_refresh),
                        onClick = { if (!refreshing) onRefresh() },
                    )
                }
            }
        }

        // Row 2: Feeds + Filter chips + Live count
        if (ready) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (!isRemoteSearch && feeds.isNotEmpty()) {
                        Chip(
                            label = stringResource(R.string.sources_feed_library),
                            selected = selectedFeedId == null && filter != CatalogFilter.Installed,
                            onClick = {
                                if (filter == CatalogFilter.Installed) onSelectFilter(CatalogFilter.All)
                                onSelectFeed(null)
                            },
                        )
                        feeds.forEach { feed ->
                            Chip(
                                label = feed.label?.ifBlank { null } ?: feed.id,
                                selected = selectedFeedId == feed.id && filter != CatalogFilter.Installed,
                                onClick = {
                                    if (filter == CatalogFilter.Installed) onSelectFilter(CatalogFilter.All)
                                    onSelectFeed(feed.id)
                                },
                            )
                        }
                        Box(
                            Modifier
                                .padding(horizontal = 2.dp)
                                .width(1.dp)
                                .height(18.dp)
                                .background(colors.hairlineStrong),
                        )
                    }
                    Chip(
                        label = stringResource(R.string.sources_filter_all),
                        selected = filter == CatalogFilter.All,
                        onClick = { onSelectFilter(CatalogFilter.All) },
                    )
                    Chip(
                        label = stringResource(R.string.sources_filter_installable),
                        selected = filter == CatalogFilter.Installable,
                        onClick = { onSelectFilter(CatalogFilter.Installable) },
                    )
                    Chip(
                        label = stringResource(R.string.sources_filter_installed),
                        selected = filter == CatalogFilter.Installed,
                        onClick = { onSelectFilter(CatalogFilter.Installed) },
                    )
                }
                if (countText != null) {
                    Text(
                        countText,
                        style = Amphora.type.monoSmall,
                        color = colors.textFaint,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun CatalogSearchField(
    query: String,
    placeholder: String,
    onQuery: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.small
    Row(
        modifier = modifier
            .height(38.dp)
            .clip(shape)
            .background(colors.surfaceSunken)
            .border(1.dp, if (query.isNotEmpty()) colors.accent.copy(alpha = 0.45f) else colors.hairline, shape)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            Icons.Outlined.Search,
            contentDescription = null,
            tint = if (query.isNotEmpty()) colors.accent else colors.textFaint,
            modifier = Modifier.size(16.dp),
        )
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    placeholder,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(color = colors.text),
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                Icons.Outlined.Close,
                contentDescription = stringResource(R.string.btn_close),
                tint = colors.textMuted,
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .clickable { onQuery("") },
            )
        }
    }
}

@Composable
private fun CollapsibleInstallsPanel(
    installs: List<ActiveInstall>,
    expanded: Boolean,
    onToggle: () -> Unit,
    titleOf: (ActiveInstall) -> String,
    source: String,
    onControl: (ActiveInstall, Int) -> Unit,
    onRetry: (ActiveInstall) -> Unit,
    onOpenGame: (String) -> Unit,
) {
    val colors = Amphora.colors
    val running = installs.firstOrNull { !it.isTerminal } ?: installs.first()
    val activeCount = installs.count { !it.isTerminal }
    val percent = running.fraction?.let { "${(it * 100).toInt()}%" }
    val speed = running.speedBps.takeIf { it > 0 }?.let(Formats::rate)
    Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(if (expanded) 8.dp else 0.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clickable(onClick = onToggle)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatusDot(
                tone = if (activeCount > 0) Tone.Accent else Tone.Ok,
                pulse = activeCount > 0,
                size = 7.dp,
            )
            Text(
                titleOf(running),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val meta = listOfNotNull(
                if (activeCount > 1) {
                    pluralStringResource(R.plurals.catalog_installs_active, activeCount, activeCount)
                } else {
                    null
                },
                percent,
                speed,
            ).joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(meta, style = Amphora.type.monoSmall, color = colors.textMuted, maxLines = 1)
            }
            Icon(
                if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier.size(18.dp),
            )
        }
        if (expanded) {
            Hairline()
            installs.forEachIndexed { index, install ->
                if (index > 0) Hairline()
                InstallRow(
                    install = install,
                    title = titleOf(install),
                    source = source,
                    onControl = { onControl(install, it) },
                    onRetry = { onRetry(install) },
                    onOpenGame = onOpenGame,
                )
            }
        }
    }
}

@SuppressLint("WrongConstant")
private fun setupOptions(): ActivityOptionsCompat {
    val options = ActivityOptionsCompat.makeBasic()
    when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA ->
            options.setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE,
            )
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
            @Suppress("DEPRECATION")
            options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
    }
    return options
}

@Composable
private fun Problem(title: String, detail: String, onRetry: () -> Unit) {
    Panel(Modifier.fillMaxWidth()) {
        EmptyState(
            Icons.Outlined.CloudOff,
            title,
            detail = detail,
            action = {
                AmphoraButton(
                    stringResource(R.string.btn_retry),
                    onRetry,
                    kind = ButtonKind.Secondary,
                    icon = Icons.Outlined.Refresh,
                )
            },
        )
    }
}

@Composable
private fun NeedsSetup(handshake: HandshakeResult, onSetup: (PendingIntent) -> Unit) {
    val colors = Amphora.colors
    val intent = handshake.info.setupIntent
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.catalog_setup_title), tag = "Setup") {
            StatusPill(stringResource(R.string.pill_needs_setup), Tone.Warn)
        }
        Text(
            handshake.info.setupHint?.takeIf { it.isNotBlank() } ?: stringResource(R.string.catalog_setup_default_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textMuted,
        )
        if (handshake.setupIntentRejected) {
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.catalog_setup_rejected),
                style = MaterialTheme.typography.bodySmall,
                color = colors.danger,
            )
        }
        if (intent != null) {
            Spacer(Modifier.height(14.dp))
            AmphoraButton(
                stringResource(R.string.btn_open_setup),
                { onSetup(intent) },
                kind = ButtonKind.Primary,
                icon = Icons.Outlined.Settings,
            )
        }
    }
}

private fun LazyListScope.catalogGrid(
    layout: ScreenLayout,
    ui: CatalogUi,
    games: List<SourceGame>,
    installs: CatalogInstalls,
    canInstall: Boolean,
    model: CatalogViewModel,
) {
    val isSearch = ui.isRemoteSearch
    val isBusy = if (isSearch) ui.searching else ui.loading
    val isLoaded = if (isSearch) ui.searchLoaded else ui.loaded
    val nextToken = if (isSearch) ui.searchNextPageToken else ui.nextPageToken
    val err = if (isSearch) ui.searchError else ui.pageError

    if (isLoaded && games.isEmpty() && err == null && !isBusy) {
        item(key = "catalog-empty") {
            Panel(Modifier.fillMaxWidth()) {
                EmptyState(
                    Icons.Outlined.SportsEsports,
                    stringResource(
                        if (ui.trimmedQuery.isNotEmpty() || ui.filter != CatalogFilter.All) {
                            R.string.catalog_search_empty
                        } else {
                            R.string.catalog_empty_title
                        },
                    ),
                )
            }
        }
    }
    if (games.isNotEmpty()) {
        val spacing = if (layout.wide) 16.dp else 12.dp
        val columns = layout.columns(if (layout.wide) 196.dp else 148.dp, spacing)
        gridItems(
            items = games,
            columns = columns,
            spacing = spacing,
            key = { it.sourceGameId },
            contentType = "store-card",
        ) { game ->
            StoreGameCard(
                game = game,
                installed = installs.managed.containsKey(game.sourceGameId),
                activeInstall = installs.activeFor(game.sourceGameId),
                cachedCover = model::cachedCover,
                loadCover = model::cover,
                onClick = { model.openGame(game) },
            )
        }
    }
    item(key = "catalog-footer") {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            when {
                isBusy -> ProgressTrack(null, ticks = false, height = 4.dp)
                err != null -> {
                    Text(
                        "✗ $err",
                        style = Amphora.type.mono,
                        color = Amphora.colors.danger,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    AmphoraButton(
                        stringResource(R.string.btn_retry),
                        model::retryPage,
                        kind = ButtonKind.Secondary,
                        icon = Icons.Outlined.Refresh,
                    )
                }
                nextToken != null && ui.filter != CatalogFilter.Installed ->
                    AmphoraButton(stringResource(R.string.btn_load_more), model::loadMore, kind = ButtonKind.Ghost)
            }
            if (!canInstall && isLoaded) {
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.catalog_no_install),
                    style = MaterialTheme.typography.bodySmall,
                    color = Amphora.colors.textMuted,
                )
            }
        }
    }
}

@Composable
private fun StoreGameCard(
    game: SourceGame,
    installed: Boolean,
    activeInstall: ActiveInstall?,
    cachedCover: (String) -> ImageBitmap?,
    loadCover: suspend (String) -> ImageBitmap?,
    onClick: () -> Unit,
) {
    val colors = Amphora.colors
    val cardShape = RoundedCornerShape(12.dp)
    val title = game.title.orEmpty().ifBlank { game.sourceGameId }
    val unsupported = game.unsupportedReason != null
    val cover by produceState(initialValue = cachedCover(game.sourceGameId), game.sourceGameId) {
        if (value == null) value = loadCover(game.sourceGameId)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .alpha(if (unsupported) 0.72f else 1f)
            .clip(cardShape)
            .background(colors.surface)
            .border(
                1.dp,
                when {
                    activeInstall != null -> colors.accent.copy(alpha = 0.50f)
                    installed -> colors.ok.copy(alpha = 0.35f)
                    else -> colors.hairline
                },
                cardShape,
            )
            .clickable(onClick = onClick),
    ) {
        Box {
            StoreCover(
                seed = game.sourceGameId,
                title = title,
                cover = cover,
                shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp),
                bordered = false,
                modifier = Modifier.fillMaxWidth(),
            )
            when {
                activeInstall != null -> StatusPill(
                    stringResource(R.string.pill_installing),
                    Tone.Accent,
                    pulse = true,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .background(colors.canvas.copy(alpha = 0.72f), CircleShape),
                )
                installed -> StatusPill(
                    stringResource(R.string.pill_installed),
                    Tone.Ok,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .background(colors.canvas.copy(alpha = 0.72f), CircleShape),
                )
                unsupported -> StatusPill(
                    stringResource(R.string.pill_unsupported),
                    Tone.Neutral,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .background(colors.canvas.copy(alpha = 0.72f), CircleShape),
                )
            }
            if (activeInstall != null) {
                ProgressTrack(
                    activeInstall.fraction,
                    ticks = false,
                    height = 3.dp,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                )
            }
        }
        val devOrVer = game.developer?.takeIf { it.isNotBlank() } ?: game.version?.takeIf { it.isNotBlank() }
        val hasMeta = devOrVer != null || game.sizeBytes > 0
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = if (hasMeta) Arrangement.SpaceBetween else Arrangement.Center,
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = colors.text,
                maxLines = if (hasMeta) 1 else 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (hasMeta) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        devOrVer.orEmpty(),
                        style = Amphora.type.monoSmall.copy(fontSize = 11.sp),
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (game.sizeBytes > 0) {
                        Text(
                            Formats.bytes(game.sizeBytes),
                            style = Amphora.type.monoSmall.copy(fontSize = 11.sp),
                            color = colors.textFaint,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StoreCover(
    seed: String,
    title: String,
    cover: ImageBitmap?,
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.medium,
    bordered: Boolean = true,
) {
    val colors = Amphora.colors
    if (cover != null) {
        Box(
            modifier = modifier
                .aspectRatio(4f / 3f)
                .clip(shape)
                .background(colors.surfaceRaised)
                .then(if (bordered) Modifier.border(1.dp, colors.hairline, shape) else Modifier),
        ) {
            Image(
                bitmap = cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.High,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color.Transparent,
                                0.65f to Color.Transparent,
                                1.0f to Color.Black.copy(alpha = 0.35f),
                            ),
                        ),
                    ),
            )
        }
    } else {
        Box(
            modifier = modifier
                .aspectRatio(4f / 3f)
                .clip(shape)
                .background(colors.surfaceRaised)
                .then(if (bordered) Modifier.border(1.dp, colors.hairline, shape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            GameCover(
                seed = seed,
                title = title,
                cover = null,
                shape = shape,
                bordered = false,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun GameDetailSheetContent(
    detail: GameDetail,
    installs: CatalogInstalls,
    sourceName: String,
    canInstall: Boolean,
    cachedCover: (String) -> ImageBitmap?,
    loadCover: suspend (String) -> ImageBitmap?,
    gate: LaunchGate,
    onInstall: (SourceGame, String, Boolean) -> Unit,
    onControl: (ActiveInstall, Int) -> Unit,
    onRetryInstall: (ActiveInstall) -> Unit,
    onOpenGame: (String) -> Unit,
    onOpenBrowser: (String) -> Unit,
    onRetryDetail: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = Amphora.colors
    val ready = (detail as? GameDetail.Ready)?.game
    val shown = ready ?: detail.preview
    val title = shown?.title?.ifBlank { null } ?: detail.sourceGameId
    val managed = installs.managed[detail.sourceGameId]
    val sdkGame = installs.sdkGameFor(detail.sourceGameId)
    val active = installs.activeFor(detail.sourceGameId)
    val variants = ready?.variants.orEmpty().filterNotNull()
    var picked by rememberSaveable(detail.sourceGameId) { mutableStateOf<String?>(null) }
    val variant = variants.firstOrNull { it.id == picked } ?: ready?.let { preferredVariant(it, managed) }
    val action = variant?.let { variantAction(managed, it) }
    val cover by produceState(initialValue = cachedCover(detail.sourceGameId), detail.sourceGameId) {
        if (value == null) value = loadCover(detail.sourceGameId)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                shown?.developer?.takeIf { it.isNotBlank() }?.let { dev ->
                    Text(
                        dev.uppercase(),
                        style = Amphora.type.monoSmall,
                        color = colors.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconAction(Icons.Outlined.Close, stringResource(R.string.btn_close), onClick = onDismiss)
        }

        Spacer(Modifier.height(14.dp))

        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                StoreCover(
                    seed = detail.sourceGameId,
                    title = title,
                    cover = cover,
                    modifier = Modifier.width(148.dp),
                )
                FlowRow(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val bytes = variant?.sizeBytes?.takeIf { it > 0 } ?: shown?.sizeBytes ?: 0L
                    if (bytes > 0) {
                        Readout(stringResource(R.string.game_readout_size), Formats.bytes(bytes))
                    }
                    shown?.version?.takeIf { it.isNotBlank() }?.let {
                        Readout(stringResource(R.string.catalog_readout_version), it)
                    }
                    if ((shown?.steamAppId ?: 0L) > 0L) {
                        Readout("Steam AppID", shown!!.steamAppId.toString())
                    }
                }
            }

            shown?.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                Text(
                    summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textMuted,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            when (detail) {
                is GameDetail.Loading -> ProgressTrack(null, ticks = false, height = 4.dp)
                is GameDetail.Failed -> {
                    Text("✗ ${detail.message}", style = Amphora.type.mono, color = colors.danger)
                    AmphoraButton(
                        stringResource(R.string.btn_retry),
                        onRetryDetail,
                        kind = ButtonKind.Secondary,
                        size = ButtonSize.Compact,
                        icon = Icons.Outlined.Refresh,
                    )
                }
                is GameDetail.Ready -> {
                    detail.game.unsupportedReason?.let { reason ->
                        Text(
                            stringResource(R.string.catalog_unsupported, reason),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.warn,
                        )
                    }
                    if (variants.size > 1) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionLabel(stringResource(R.string.catalog_variants))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                variants.forEach { v ->
                                    Chip(
                                        label = listOfNotNull(
                                            v.label?.ifBlank { null } ?: v.id,
                                            v.sizeBytes.takeIf { it > 0 }?.let(Formats::bytes),
                                        ).joinToString(" · "),
                                        selected = v.id == variant?.id,
                                        onClick = { picked = v.id },
                                    )
                                }
                            }
                        }
                    } else if (variants.isEmpty() && detail.game.unsupportedReason == null) {
                        Text(
                            stringResource(R.string.catalog_no_variants),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted,
                        )
                    }
                    if (action == VariantAction.Update) {
                        Text(
                            stringResource(R.string.catalog_status_update),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.accent,
                        )
                    } else if (action == VariantAction.Verify && active == null) {
                        Text(
                            stringResource(R.string.catalog_status_current),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Hairline()
        Spacer(Modifier.height(12.dp))

        val storeUrl = shown?.storeUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        when {
            active != null -> {
                InstallRow(
                    install = active,
                    title = title,
                    source = sourceName,
                    onControl = { onControl(active, it) },
                    onRetry = { onRetryInstall(active) },
                    onOpenGame = onOpenGame,
                )
            }
            sdkGame != null -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        if (action == VariantAction.Update && ready != null && variant != null && canInstall) {
                            AmphoraButton(
                                stringResource(R.string.btn_update),
                                { onInstall(ready, variant.id, false) },
                                kind = ButtonKind.Primary,
                                icon = Icons.Outlined.Download,
                                modifier = Modifier.weight(1f),
                            )
                            AmphoraButton(
                                stringResource(R.string.catalog_play),
                                {
                                    onDismiss()
                                    gate.request(LaunchTarget.Play(sdkGame))
                                },
                                kind = ButtonKind.Secondary,
                                icon = Icons.Outlined.PlayArrow,
                            )
                        } else {
                            AmphoraButton(
                                stringResource(R.string.catalog_play),
                                {
                                    onDismiss()
                                    gate.request(LaunchTarget.Play(sdkGame))
                                },
                                kind = ButtonKind.Primary,
                                icon = Icons.Outlined.PlayArrow,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (ready != null && variant != null && canInstall) {
                            AmphoraButton(
                                stringResource(R.string.btn_verify_files),
                                { onInstall(ready, variant.id, true) },
                                kind = ButtonKind.Ghost,
                                size = ButtonSize.Compact,
                            )
                        }
                        AmphoraButton(
                            stringResource(R.string.catalog_game_page),
                            { onOpenGame(sdkGame.id) },
                            kind = ButtonKind.Ghost,
                            size = ButtonSize.Compact,
                            icon = Icons.Outlined.SportsEsports,
                        )
                        if (storeUrl != null) {
                            AmphoraButton(
                                stringResource(R.string.catalog_open_store_page),
                                { onOpenBrowser(storeUrl) },
                                kind = ButtonKind.Ghost,
                                size = ButtonSize.Compact,
                                icon = Icons.AutoMirrored.Outlined.OpenInNew,
                            )
                        }
                    }
                }
            }
            ready != null && variant != null && canInstall && ready.unsupportedReason == null -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    AmphoraButton(
                        stringResource(R.string.btn_install),
                        { onInstall(ready, variant.id, false) },
                        kind = ButtonKind.Primary,
                        icon = Icons.Outlined.Download,
                        modifier = Modifier.weight(1f),
                    )
                    if (storeUrl != null) {
                        AmphoraButton(
                            stringResource(R.string.catalog_open_store_page),
                            { onOpenBrowser(storeUrl) },
                            kind = ButtonKind.Ghost,
                            icon = Icons.AutoMirrored.Outlined.OpenInNew,
                        )
                    }
                }
            }
            storeUrl != null -> {
                AmphoraButton(
                    stringResource(R.string.catalog_open_store_page),
                    { onOpenBrowser(storeUrl) },
                    kind = ButtonKind.Primary,
                    icon = Icons.AutoMirrored.Outlined.OpenInNew,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
