package build.amphora.plugins

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import build.amphora.LocalAppGraph
import build.amphora.Message
import build.amphora.R
import build.amphora.game.SourceAction
import build.amphora.library.GameArtwork
import build.amphora.library.ShowcaseStage
import build.amphora.library.SpotlightBackdrop
import build.amphora.library.rememberStageArtwork
import build.amphora.library.rememberStageScroll
import build.amphora.plugin.CompatTier
import build.amphora.plugin.ControllerSupport
import build.amphora.plugin.SourceGame
import build.amphora.plugin.host.ActiveInstall
import build.amphora.plugin.host.HandshakeResult
import build.amphora.sdk.session.LaunchTarget
import build.amphora.shell.LaunchGate
import build.amphora.shell.Screen
import build.amphora.shell.ScreenLayout
import build.amphora.shell.SearchShortcut
import build.amphora.shell.gridItems
import build.amphora.shell.rememberLaunchGate
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraSideSheet
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.Callout
import build.amphora.ui.components.Chip
import build.amphora.ui.components.CoverCard
import build.amphora.ui.components.CoverCardSkeleton
import build.amphora.ui.components.EmptyState
import build.amphora.ui.components.GameCover
import build.amphora.ui.components.IconAction
import build.amphora.ui.components.Panel
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.Readout
import build.amphora.ui.components.SearchField
import build.amphora.ui.components.SearchFieldController
import build.amphora.ui.components.SectionHeader
import build.amphora.ui.components.SectionLabel
import build.amphora.ui.components.SourceMark
import build.amphora.ui.components.StatusDot
import build.amphora.ui.components.StatusPill
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.components.extractCoverPalette
import build.amphora.ui.components.rememberSearchFieldController
import build.amphora.ui.components.verticalScrollEdgeFade
import build.amphora.ui.format.Formats
import build.amphora.ui.theme.Amphora
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Full-page browse/install destination for one enabled game source plugin (peer to AddGameScreen).
 * Adapts cleanly to the superset Plugin API: renders channel feeds when `Capability.FEEDS` is set,
 * live remote search when `Capability.SEARCH` is set, and falls back to local library filtering
 * when a plugin only exposes `Capability.CATALOG`.
 */
@Composable
fun CatalogScreen(pluginId: String, onBack: () -> Unit, onOpenGame: (String) -> Unit) {
    val graph = LocalAppGraph.current
    val context = LocalContext.current
    val gate = rememberLaunchGate()
    val model = viewModel(key = "catalog:$pluginId") { CatalogViewModel(graph, pluginId) }
    val ui by model.ui.collectAsStateWithLifecycle()
    val plugin by model.plugin.collectAsStateWithLifecycle()
    val installs by model.installs.collectAsStateWithLifecycle()
    val detail by model.detail.collectAsStateWithLifecycle()
    val startingInstalls by model.starting.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val searchController = rememberSearchFieldController()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var downloadsSheetOpen by rememberSaveable(pluginId) { mutableStateOf(false) }

    // Only a user drag ends a search edit; the field's own bring-into-view scroll must not.
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) focusManager.clearFocus() }
    }

    val setup = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        model.onSetupReturned()
    }
    var notifPrompted by rememberSaveable { mutableStateOf(false) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val requestNotifIfNeeded = {
        if (!notifPrompted &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifPrompted = true
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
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
    val feeds = connected?.feeds.orEmpty()
    val visibleGames = ui.visibleGames
    val unsupportedCount = ui.unsupportedCount
    val hasNextPage = if (ui.isRemoteSearch) ui.searchNextPageToken != null else ui.nextPageToken != null
    val isBusy = if (ui.isRemoteSearch) ui.searching else ui.loading
    val isLoaded = if (ui.isRemoteSearch) ui.searchLoaded else ui.loaded
    var searchExpanded by rememberSaveable(pluginId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // Gamepad Y searches this store, once it is connected and set up.
    SearchShortcut(enabled = ready) {
        searchExpanded = true
        scope.launch {
            listState.scrollToItem(0)
            searchController.activate()
        }
    }

    // True infinite scroll: prefetch the next page automatically when within 3 items of the bottom.
    LaunchedEffect(listState, ui.isRemoteSearch, ui.selectedFeedId, hasNextPage) {
        if (!hasNextPage) return@LaunchedEffect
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

    val countText = if (isLoaded && ready) {
        val n = visibleGames.size
        pluralStringResource(
            if (hasNextPage) R.plurals.catalog_count_more else R.plurals.catalog_count,
            n,
            n,
        )
    } else {
        null
    }

    // The store front's stage: a discovery feed's first playable game, full-bleed behind the header
    // like the library spotlight, until the player searches. The player's own list (the default
    // feed of a store that also has discovery feeds) is not "featured": it gets no stage.
    val discoveryFeed = ui.selectedFeedId != null || feeds.isEmpty()
    val featured = visibleGames.firstOrNull { it.unsupportedReason == null }
        ?.takeIf {
            discoveryFeed && visibleGames.size > 1 && ready && isLoaded && !ui.isRemoteSearch &&
                ui.trimmedQuery.isEmpty()
        }
    // The stage already shows it: the grid starts with the next game, never the same one twice.
    val gridGames = remember(visibleGames, featured) {
        if (featured == null) visibleGames else visibleGames.filterNot { it.sourceGameId == featured.sourceGameId }
    }
    val featuredCover by produceState(featured?.let { model.cachedCover(it.sourceGameId) }, featured?.sourceGameId) {
        val id = featured?.sourceGameId
        // Never keep the previous feed's art while the new featured cover loads.
        value = id?.let(model::cachedCover)
        if (id != null && value == null) value = model.cover(id)
    }
    val featuredArtwork = rememberStageArtwork(featuredCover)
    val density = LocalDensity.current

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wideScreen = maxWidth >= 600.dp
        // Back on a phone's expanded search closes the search first, as its arrow does.
        BackHandler(enabled = !wideScreen && searchExpanded) {
            searchExpanded = false
            if (ui.query.isNotEmpty()) model.setQuery("")
        }
        val headerBand = if (wideScreen) FEATURED_HEADER_BAND else FEATURED_HEADER_BAND_COMPACT
        val artBand = maxWidth * 0.40f - 30.dp
        val stage = rememberStageScroll(listState, "featured", with(density) { headerBand.toPx() })
        if (featured != null) {
            SpotlightBackdrop(
                seed = featured.sourceGameId,
                title = featured.title.orEmpty(),
                artwork = featuredArtwork,
                height = headerBand + (if (wideScreen) FEATURED_STAGE else artBand + 120.dp) + 96.dp,
                headerBand = headerBand,
                stage = stage,
            )
        }

        Screen(
            title = name,
            onBack = onBack,
            state = listState,
            header = {
                CompactCatalogHeader(
                    sourceName = name,
                    sourcePackage = plugin?.packageName,
                    accountName = info?.accountName,
                    onBack = onBack,
                    inlineSearch = wideScreen,
                    setupIntent = if (ready) info?.setupIntent else null,
                    onOpenSetup = openSetup,
                    ready = ready,
                    needsSetup = connected?.handshake?.needsSetup == true,
                    canSearch = connected?.canSearch == true,
                    query = ui.query,
                    onQuery = model::setQuery,
                    onSubmitSearch = model::submitSearch,
                    searchExpanded = searchExpanded,
                    onSearchExpanded = {
                        searchExpanded = it
                        if (it) searchController.activate()
                    },
                    searchController = searchController,
                    refreshing = isBusy || ui.connection == CatalogConnection.Connecting,
                    onRefresh = { if (ready) model.reload() else model.connect() },
                    feeds = feeds,
                    selectedFeedId = ui.selectedFeedId,
                    onSelectFeed = {
                        focusManager.clearFocus()
                        model.selectFeed(it)
                    },
                    isRemoteSearch = ui.isRemoteSearch,
                    trimmedQuery = ui.trimmedQuery,
                    countText = countText,
                    unsupportedCount = unsupportedCount,
                    showUnsupported = ui.showUnsupported,
                    onToggleUnsupported = {
                        focusManager.clearFocus()
                        model.toggleShowUnsupported()
                    },
                )
            },
        ) { layout ->
            val active = installs.installs
            val summaryBar: () -> Unit = {
                if (active.isNotEmpty()) {
                    item(key = "installs") {
                        DownloadsSummaryBar(
                            installs = active,
                            titleOf = { install ->
                                install.title
                                    ?: installs.games.firstOrNull { it.id == install.gameId }?.title
                                    ?: ui.games.firstOrNull { it.sourceGameId == install.sourceGameId }?.title
                                    ?: ui.searchResults.firstOrNull { it.sourceGameId == install.sourceGameId }?.title
                                    ?: install.sourceGameId
                            },
                            onOpenSheet = { downloadsSheetOpen = true },
                            onDismissFinished = { graph.clearFinishedInstalls() },
                        )
                    }
                }
            }
            // Downloads sit under the featured stage (as on the store hub), never between it and the header.
            if (featured == null) summaryBar()

            when (val connection = ui.connection) {
                CatalogConnection.Connecting -> {
                    item(key = "state") {
                        Callout(stringResource(R.string.catalog_connecting, name), tone = Tone.Accent, pulse = true)
                    }
                    // The grid's own geometry: cards replace placeholders in place, nothing reflows.
                    catalogSkeleton(catalogGridSpec(layout))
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
                        if (featured != null) {
                            item(key = "featured") {
                                FeaturedStage(
                                    game = featured,
                                    sourceName = name,
                                    wide = wideScreen,
                                    artBand = artBand,
                                    installed = installs.managed.containsKey(featured.sourceGameId),
                                    onOpen = { model.openGame(featured) },
                                )
                            }
                            summaryBar()
                        }
                        catalogGrid(
                            layout = layout,
                            sourceName = name,
                            canSearch = connection.canSearch,
                            ui = ui,
                            games = gridGames,
                            installs = installs,
                            canInstall = connection.canInstall,
                            onFocusSearch = {
                                searchExpanded = true
                                searchController.activate()
                                keyboard?.show()
                            },
                            model = model,
                        )
                    }
            }
        }

        val currentDetail = detail
        // The last detail stays drawn while the sheet slides out; recorded after composition.
        var retainedDetail by remember { mutableStateOf<GameDetail?>(null) }
        SideEffect { if (currentDetail != null) retainedDetail = currentDetail }

        AmphoraSideSheet(
            visible = currentDetail != null,
            onDismiss = model::closeGame,
            width = if (wideScreen) 420.dp else null,
            contentPadding = PaddingValues(0.dp),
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
                starting = startingInstalls[activeDetail.sourceGameId],
                onInstall = { game, variantId, verify ->
                    requestNotifIfNeeded()
                    model.install(game, variantId, verify)
                },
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

        DownloadsSideSheet(
            visible = downloadsSheetOpen && currentDetail == null,
            installs = installs.installs,
            titleOf = { install ->
                install.title
                    ?: installs.games.firstOrNull { it.id == install.gameId }?.title
                    ?: ui.games.firstOrNull { it.sourceGameId == install.sourceGameId }?.title
                    ?: ui.searchResults.firstOrNull { it.sourceGameId == install.sourceGameId }?.title
                    ?: install.sourceGameId
            },
            sourceOf = { name },
            onControl = { install, action -> model.control(install, action) },
            onRetry = { model.retry(it) },
            onOpenGame = onOpenGame,
            onDismiss = { downloadsSheetOpen = false },
            width = if (wideScreen) 440.dp else null,
            onClearFinished = { graph.clearFinishedInstalls() },
        )
    }
}

/**
 * Ultra-compact 2-row Sources header:
 * - Row 1 (48dp): permanent source switcher pill (`itch.io ▾`) + elastic search field + refresh
 * - Row 2 (36dp): horizontal feed & filter chips + right-aligned live count
 */

/**
 * Ultra-compact 2-row source header (~82dp total vs ~230dp stacked):
 * - Row 1 (40dp): Back + Source name & subtle account tag + inline search field + Account + Refresh
 * - Row 2 (34dp): Horizontal channel chips (or search label) + right-aligned count & unsupported toggle
 */
@Composable
private fun CompactCatalogHeader(
    sourceName: String,
    sourcePackage: String?,
    accountName: String?,
    onBack: () -> Unit,
    inlineSearch: Boolean,
    setupIntent: PendingIntent?,
    onOpenSetup: (PendingIntent) -> Unit,
    ready: Boolean,
    needsSetup: Boolean,
    canSearch: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    searchExpanded: Boolean,
    onSearchExpanded: (Boolean) -> Unit,
    searchController: SearchFieldController,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    feeds: List<build.amphora.plugin.CatalogFeed>,
    selectedFeedId: String?,
    onSelectFeed: (String?) -> Unit,
    isRemoteSearch: Boolean,
    trimmedQuery: String,
    countText: String?,
    unsupportedCount: Int,
    showUnsupported: Boolean,
    onToggleUnsupported: () -> Unit,
) {
    val colors = Amphora.colors
    val sourceIcon = rememberPluginIcon(sourcePackage)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!inlineSearch && searchExpanded && !needsSetup) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconAction(
                    Icons.AutoMirrored.Outlined.ArrowBack,
                    stringResource(R.string.nav_back),
                    onClick = {
                        onSearchExpanded(false)
                        if (query.isNotEmpty()) onQuery("")
                    },
                )
                SearchField(
                    query = query,
                    onQuery = onQuery,
                    placeholder = stringResource(
                        if (canSearch) R.string.catalog_search_remote_hint else R.string.catalog_search_local_hint,
                        sourceName,
                    ),
                    enabled = ready,
                    controller = searchController,
                    clearContentDescription = stringResource(R.string.btn_close),
                    onSubmit = onSubmitSearch,
                    modifier = Modifier.weight(1f),
                )
            }
        } else {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                IconAction(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.nav_back), onBack)
                // The store's own icon beside its name; a monogram here would only repeat the title.
                sourceIcon?.let { SourceMark(sourceName, it, size = 28.dp) }
                Text(
                    sourceName,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.text,
                    maxLines = 1,
                )
                if (inlineSearch && !accountName.isNullOrBlank()) {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(colors.surfaceRaised)
                            .border(1.dp, colors.hairline, RoundedCornerShape(50))
                            .padding(start = 8.dp, end = 10.dp, top = 3.dp, bottom = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        StatusDot(Tone.Ok, size = 6.dp)
                        Text(
                            accountName,
                            style = Amphora.type.monoSmall,
                            color = colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 160.dp),
                        )
                    }
                }
                if (!needsSetup && inlineSearch) {
                    SearchField(
                        query = query,
                        onQuery = onQuery,
                        placeholder = stringResource(
                            if (canSearch) {
                                R.string.catalog_search_remote_hint
                            } else {
                                R.string.catalog_search_local_hint
                            },
                            sourceName,
                        ),
                        enabled = ready,
                        controller = searchController,
                        clearContentDescription = stringResource(R.string.btn_close),
                        onSubmit = onSubmitSearch,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                    if (!needsSetup) {
                        IconAction(
                            Icons.Outlined.Search,
                            stringResource(R.string.catalog_search_action, sourceName),
                            onClick = { onSearchExpanded(true) },
                        )
                    }
                }
                if (setupIntent != null) {
                    IconAction(
                        Icons.Outlined.Settings,
                        stringResource(R.string.sources_menu_account),
                        onClick = { onOpenSetup(setupIntent) },
                    )
                }
                IconAction(
                    Icons.Outlined.Refresh,
                    stringResource(R.string.btn_refresh),
                    onClick = onRefresh,
                    enabled = !refreshing,
                )
            }
        }

        val showRow2 = ready && (feeds.isNotEmpty() || isRemoteSearch || countText != null || unsupportedCount > 0)
        if (showRow2) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isRemoteSearch) {
                    Text(
                        stringResource(R.string.catalog_section_search_query, trimmedQuery),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else if (feeds.isNotEmpty()) {
                    Row(
                        modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Chip(
                            label = stringResource(R.string.sources_feed_library),
                            selected = selectedFeedId == null,
                            onClick = { onSelectFeed(null) },
                        )
                        feeds.forEach { feed ->
                            Chip(
                                label = feed.label?.ifBlank { null } ?: feed.id,
                                selected = selectedFeedId == feed.id,
                                onClick = { onSelectFeed(feed.id) },
                            )
                        }
                    }
                } else {
                    Text(
                        stringResource(R.string.sources_feed_library),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.textMuted,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (countText != null) {
                    Text(
                        countText,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textMuted,
                        maxLines = 1,
                    )
                }
                if (unsupportedCount > 0) {
                    Chip(
                        label = stringResource(R.string.catalog_show_unsupported, unsupportedCount),
                        selected = showUnsupported,
                        onClick = onToggleUnsupported,
                    )
                }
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
        SectionHeader(stringResource(R.string.catalog_setup_title)) {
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

/** The store grid's columns and gaps: one geometry for the loading skeleton and the real cards. */
internal data class CatalogGridSpec(val columns: Int, val spacing: Dp)

internal fun catalogGridSpec(layout: ScreenLayout): CatalogGridSpec {
    val spacing = if (layout.wide) 16.dp else 12.dp
    return CatalogGridSpec(layout.columns(if (layout.wide) 236.dp else 156.dp, spacing), spacing)
}

/** Two rows of placeholder cards shaped like the real grid, while the first page loads. */
private fun LazyListScope.catalogSkeleton(grid: CatalogGridSpec) {
    gridItems(
        items = List(grid.columns * 2) { it },
        columns = grid.columns,
        spacing = grid.spacing,
        key = { "skeleton-$it" },
        contentType = "store-skeleton",
    ) {
        CoverCardSkeleton(aspectRatio = STORE_CAPSULE_RATIO)
    }
}

private fun LazyListScope.catalogGrid(
    layout: ScreenLayout,
    sourceName: String,
    canSearch: Boolean,
    ui: CatalogUi,
    games: List<SourceGame>,
    installs: CatalogInstalls,
    canInstall: Boolean,
    onFocusSearch: () -> Unit,
    model: CatalogViewModel,
) {
    val isSearch = ui.isRemoteSearch
    val isBusy = if (isSearch) ui.searching else ui.loading
    val isLoaded = if (isSearch) ui.searchLoaded else ui.loaded
    val nextToken = if (isSearch) ui.searchNextPageToken else ui.nextPageToken
    val err = if (isSearch) ui.searchError else ui.pageError

    if (isLoaded && games.isEmpty() && err == null && !isBusy) {
        item(key = "catalog-empty") {
            val searched = ui.trimmedQuery.isNotEmpty()
            val hiddenOnly = !ui.showUnsupported && ui.unsupportedCount > 0
            Panel(Modifier.fillMaxWidth()) {
                EmptyState(
                    icon = Icons.Outlined.SportsEsports,
                    title = if (searched || hiddenOnly) {
                        stringResource(R.string.catalog_search_empty)
                    } else {
                        stringResource(R.string.catalog_empty_library_title, sourceName)
                    },
                    detail = when {
                        hiddenOnly -> null
                        searched -> null
                        canSearch -> stringResource(R.string.catalog_empty_library_search_detail, sourceName)
                        else -> stringResource(R.string.catalog_empty_library_detail, sourceName)
                    },
                    action = when {
                        hiddenOnly -> {
                            {
                                AmphoraButton(
                                    stringResource(R.string.catalog_show_unsupported, ui.unsupportedCount),
                                    model::toggleShowUnsupported,
                                    kind = ButtonKind.Secondary,
                                )
                            }
                        }
                        !searched && canSearch -> {
                            {
                                AmphoraButton(
                                    stringResource(R.string.catalog_search_action, sourceName),
                                    onFocusSearch,
                                    kind = ButtonKind.Primary,
                                    icon = Icons.Outlined.Search,
                                )
                            }
                        }
                        else -> null
                    },
                )
            }
        }
    }
    val grid = catalogGridSpec(layout)
    if (games.isEmpty() && isBusy) {
        catalogSkeleton(grid)
        return
    }
    if (games.isNotEmpty()) {
        gridItems(
            items = games,
            columns = grid.columns,
            spacing = grid.spacing,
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
                nextToken != null ->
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
    val title = game.title.orEmpty().ifBlank { game.sourceGameId }
    val unsupported = game.unsupportedReason != null
    val cover by produceState(initialValue = cachedCover(game.sourceGameId), game.sourceGameId) {
        val cached = cachedCover(game.sourceGameId)
        value = cached
        if (cached == null) value = loadCover(game.sourceGameId)
    }
    val status: Pair<String, Tone>? = when {
        activeInstall != null -> stringResource(R.string.pill_installing) to Tone.Accent
        installed -> stringResource(R.string.pill_installed) to Tone.Ok
        unsupported -> stringResource(R.string.pill_unsupported) to Tone.Neutral
        !game.owned ->
            (game.priceLabel?.takeIf { it.isNotBlank() } ?: stringResource(R.string.pill_not_owned)) to Tone.Neutral
        else -> null
    }
    val byline = game.developer?.takeIf { it.isNotBlank() } ?: game.version?.takeIf { it.isNotBlank() } ?: ""
    CoverCard(
        title = title,
        onClick = onClick,
        meta = status?.first ?: byline,
        metaTone = status?.second,
        metaPulse = activeInstall != null,
        metaTrailing = game.sizeBytes.takeIf { it > 0 }?.let(Formats::bytes),
        edge = when {
            activeInstall != null -> colors.accent.copy(alpha = 0.50f)
            installed -> colors.ok.copy(alpha = 0.35f)
            else -> null
        },
        dimmed = unsupported,
    ) { coverShape ->
        GameCover(
            seed = game.sourceGameId,
            title = title,
            cover = cover,
            shape = coverShape,
            bordered = false,
            aspectRatio = STORE_CAPSULE_RATIO,
            modifier = Modifier.fillMaxWidth(),
        )
        if (!unsupported) {
            CompatCardBadge(game.compatTier, Modifier.align(Alignment.TopEnd).padding(8.dp))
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
}

/**
 * The store front's featured game on its stage: eyebrow, title, byline and one action,
 * bottom-left over the [SpotlightBackdrop] drawn behind the list.
 */
@Composable
private fun FeaturedStage(
    game: SourceGame,
    sourceName: String,
    wide: Boolean,
    artBand: Dp,
    installed: Boolean,
    onOpen: () -> Unit,
) {
    val title = game.title.orEmpty().ifBlank { game.sourceGameId }
    val byline = listOfNotNull(
        game.developer?.takeIf { it.isNotBlank() },
        game.sizeBytes.takeIf { it > 0 }?.let(Formats::bytes),
    ).joinToString(" · ")
    ShowcaseStage(
        eyebrow = stringResource(R.string.catalog_featured),
        title = title,
        byline = byline,
        wide = wide,
        height = FEATURED_STAGE,
        artBand = artBand,
        tags = {
            Tag(sourceName, tone = Tone.Accent)
            if (installed) Tag(stringResource(R.string.pill_installed), tone = Tone.Ok)
        },
    ) {
        AmphoraButton(
            stringResource(R.string.library_hero_details),
            onClick = onOpen,
            kind = ButtonKind.Primary,
            size = if (wide) ButtonSize.Large else ButtonSize.Regular,
            icon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
        )
    }
}

/** Screen top padding + the two-row store header + list spacing: where the featured stage starts. */
private val FEATURED_HEADER_BAND = 128.dp
private val FEATURED_HEADER_BAND_COMPACT = 150.dp
private val FEATURED_STAGE = 228.dp

/** Store header art is 460 × 215; framing it at its own ratio never crops the game's logo. */
private const val STORE_CAPSULE_RATIO = 460f / 215f

private fun hasSourceMetadata(game: SourceGame): Boolean =
    game.compatTier in CompatTier.UNSUPPORTED..CompatTier.VERIFIED ||
        game.controllerSupport in ControllerSupport.NONE..ControllerSupport.FULL ||
        game.preferDirectTouch ||
        !game.compatNote.isNullOrBlank()

/** "Update available" / "Up to date" for the picked variant; nothing while installing. */
@Composable
private fun VariantStatusPill(action: VariantAction?, installing: Boolean) {
    when {
        installing -> Unit
        action == VariantAction.Update -> StatusPill(stringResource(R.string.catalog_status_update), Tone.Accent)
        action == VariantAction.Verify -> StatusPill(stringResource(R.string.catalog_status_current), Tone.Ok)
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
    starting: SourceAction?,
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
        val cached = cachedCover(detail.sourceGameId)
        value = cached
        if (cached == null) value = loadCover(detail.sourceGameId)
    }

    Column(Modifier.fillMaxSize()) {
        // The store art bleeds to the sheet's edges as its header, the title set on its fade:
        // the same stage language as the library spotlight and the game page.
        Box(Modifier.fillMaxWidth().aspectRatio(STORE_CAPSULE_RATIO)) {
            GameCover(
                seed = detail.sourceGameId,
                title = title,
                cover = cover,
                shape = RectangleShape,
                bordered = false,
                aspectRatio = STORE_CAPSULE_RATIO,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(
                        0.0f to colors.surface.copy(alpha = 0.35f),
                        0.22f to Color.Transparent,
                        0.52f to Color.Transparent,
                        1.0f to colors.surface,
                    ),
                ),
            )
            IconAction(
                Icons.Outlined.Close,
                stringResource(R.string.btn_close),
                onClick = onDismiss,
                tint = colors.text,
                container = colors.canvas.copy(alpha = 0.55f),
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
            )
        }
        // The title rises onto the art's fade; the layout gives the overlap back so no gap is left below.
        Column(
            Modifier.padding(horizontal = 18.dp).layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                val rise = TITLE_RISE.roundToPx()
                layout(placeable.width, (placeable.height - rise).coerceAtLeast(0)) { placeable.place(0, -rise) }
            },
        ) {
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

        val detailScroll = rememberScrollState()
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScrollEdgeFade(detailScroll)
                .verticalScroll(detailScroll)
                .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val bytes = variant?.sizeBytes?.takeIf { it > 0 } ?: shown?.sizeBytes ?: 0L
            val version = shown?.version?.takeIf { it.isNotBlank() }
            val appId = shown?.steamAppId?.takeIf { it > 0L }
            if (bytes > 0 || version != null || appId != null) {
                val stripShape = MaterialTheme.shapes.medium
                FlowRow(
                    Modifier
                        .fillMaxWidth()
                        .clip(stripShape)
                        .background(colors.surfaceSunken)
                        .border(1.dp, colors.hairline, stripShape)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (bytes > 0) Readout(stringResource(R.string.game_readout_size), Formats.bytes(bytes))
                    version?.let { Readout(stringResource(R.string.catalog_readout_version), it) }
                    appId?.let { Readout("Steam AppID", it.toString()) }
                }
            }

            val ownedReady = (detail as? GameDetail.Ready)?.game
            when {
                ownedReady?.unsupportedReason != null ->
                    Callout(
                        stringResource(R.string.catalog_unsupported, ownedReady.unsupportedReason!!),
                        tone = Tone.Warn,
                        icon = Icons.Outlined.WarningAmber,
                    )
                shown != null && hasSourceMetadata(shown) ->
                    Callout(stringResource(R.string.catalog_section_compat), icon = Icons.Outlined.SportsEsports) {
                        SourceMetadataBadges(
                            compatTier = shown.compatTier,
                            compatNote = shown.compatNote,
                            controllerSupport = shown.controllerSupport,
                            preferDirectTouch = shown.preferDirectTouch,
                        )
                    }
            }
            if (ownedReady != null && !ownedReady.owned && ownedReady.unsupportedReason == null) {
                val price = ownedReady.priceLabel?.takeIf { it.isNotBlank() }
                Callout(
                    if (price != null) {
                        stringResource(R.string.catalog_not_owned_price, price)
                    } else {
                        stringResource(R.string.catalog_not_owned)
                    },
                )
            }

            when (detail) {
                is GameDetail.Loading -> ProgressTrack(null, ticks = false, height = 4.dp)
                is GameDetail.Failed ->
                    Callout(
                        detail.message,
                        tone = Tone.Danger,
                        icon = Icons.Outlined.ErrorOutline,
                        actions = {
                            AmphoraButton(
                                stringResource(R.string.btn_retry),
                                onRetryDetail,
                                kind = ButtonKind.Secondary,
                                size = ButtonSize.Compact,
                                icon = Icons.Outlined.Refresh,
                            )
                        },
                    )
                is GameDetail.Ready -> {
                    if (detail.game.owned && variants.size > 1) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SectionLabel(stringResource(R.string.catalog_variants), Modifier.weight(1f))
                                VariantStatusPill(action, active != null)
                            }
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
                    } else {
                        if (detail.game.owned && variants.isEmpty() && detail.game.unsupportedReason == null) {
                            Text(
                                stringResource(R.string.catalog_no_variants),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textMuted,
                            )
                        }
                        Row { VariantStatusPill(action, active != null) }
                    }
                }
            }

            val storeUrl = shown?.storeUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            when {
                // Pressed but not yet started by the plugin: say so at once instead of a dead button.
                starting != null && active == null -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProgressTrack(null, ticks = false, height = 3.dp)
                        Text(
                            stringResource(
                                if (starting == SourceAction.Verify) {
                                    R.string.game_source_starting_verify
                                } else {
                                    R.string.game_source_starting_update
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted,
                        )
                    }
                }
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
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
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
                ready != null && ready.owned && variant != null && canInstall && ready.unsupportedReason == null -> {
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

            shown?.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionLabel(stringResource(R.string.catalog_section_about))
                    Text(summary, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
                }
            }
        }
    }
}

private val TITLE_RISE = 22.dp
