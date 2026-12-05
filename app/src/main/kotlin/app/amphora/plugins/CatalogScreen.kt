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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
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
import app.amphora.ui.components.Panel
import app.amphora.ui.components.ProgressTrack
import app.amphora.ui.components.Readout
import app.amphora.ui.components.SectionHeader
import app.amphora.ui.components.SectionLabel
import app.amphora.ui.components.StatusDot
import app.amphora.ui.components.StatusPill
import app.amphora.ui.components.Tag
import app.amphora.ui.components.Tone
import app.amphora.ui.format.Formats
import app.amphora.ui.theme.Amphora

/**
 * First-class Store tab: shown in the Rail / BottomBar whenever at least one game source plugin is
 * enabled. With one enabled plugin it opens that catalog directly; with multiple it offers a clean
 * source switcher chip strip at the top.
 */
@Composable
fun StoreScreen(onOpenGame: (String) -> Unit, onOpenSources: () -> Unit) {
    val graph = LocalAppGraph.current
    val plugins by graph.plugins.plugins.collectAsStateWithLifecycle()
    val enabled = remember(plugins) { plugins.filter { it.trust == TrustStatus.Enabled } }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }

    val activeId = enabled.firstOrNull { it.pluginId == selectedId }?.pluginId ?: enabled.firstOrNull()?.pluginId
    LaunchedEffect(activeId) {
        if (activeId != null && selectedId != activeId) selectedId = activeId
    }

    if (activeId == null) {
        Screen(title = stringResource(R.string.tab_store), overline = "Store") {
            item(key = "empty") {
                Panel(Modifier.fillMaxWidth()) {
                    EmptyState(
                        Icons.Outlined.Extension,
                        stringResource(R.string.plugins_empty_title),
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
        return
    }

    CatalogScreen(
        pluginId = activeId,
        onBack = null,
        onOpenGame = onOpenGame,
        onOpenSources = onOpenSources,
        sourceSwitcher = if (enabled.size > 1) {
            {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    enabled.forEach { p ->
                        Chip(
                            label = p.displayName.ifBlank { p.pluginId },
                            selected = p.pluginId == activeId,
                            onClick = { selectedId = p.pluginId },
                        )
                    }
                }
            }
        } else {
            null
        },
    )
}

/**
 * One enabled game source plugin: unified remote/local search, 3:4 cover grid, collapsible active
 * download bar, and a swipeable [AmphoraSideSheet] detail drawer with Play / Install / Browser CTA.
 */
@Composable
fun CatalogScreen(
    pluginId: String,
    onBack: (() -> Unit)?,
    onOpenGame: (String) -> Unit,
    onOpenSources: (() -> Unit)? = null,
    sourceSwitcher: (@Composable () -> Unit)? = null,
) {
    val graph = LocalAppGraph.current
    val context = LocalContext.current
    val gate = rememberLaunchGate()
    val model = viewModel(key = "catalog:$pluginId") { CatalogViewModel(graph, pluginId) }
    val ui by model.ui.collectAsStateWithLifecycle()
    val plugin by model.plugin.collectAsStateWithLifecycle()
    val installs by model.installs.collectAsStateWithLifecycle()
    val detail by model.detail.collectAsStateWithLifecycle()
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

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wideScreen = maxWidth >= 600.dp

        Screen(
            title = name,
            overline = "Store",
            subtitle = info?.accountName?.let { stringResource(R.string.catalog_account, it) } ?: plugin?.packageName,
            onBack = onBack,
            actions = {
                val intent = info?.setupIntent
                if (intent != null && ready) {
                    AmphoraButton(
                        stringResource(R.string.btn_setup),
                        { openSetup(intent) },
                        kind = ButtonKind.Secondary,
                        size = ButtonSize.Compact,
                        icon = Icons.Outlined.Settings,
                    )
                }
                if (onOpenSources != null) {
                    AmphoraButton(
                        stringResource(R.string.catalog_manage_sources),
                        onOpenSources,
                        kind = ButtonKind.Secondary,
                        size = ButtonSize.Compact,
                        icon = Icons.Outlined.Extension,
                    )
                }
                AmphoraButton(
                    stringResource(R.string.btn_refresh),
                    { if (ready) model.reload() else model.connect() },
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.Refresh,
                    enabled = !ui.loading && !ui.searching && ui.connection != CatalogConnection.Connecting,
                )
            },
        ) { layout ->
            if (sourceSwitcher != null) {
                item(key = "sources-switcher") { sourceSwitcher() }
            }
            if (ready) {
                item(key = "search-bar") {
                    CatalogSearchField(
                        query = ui.query,
                        placeholder = stringResource(
                            if (connected.canSearch) {
                                R.string.catalog_search_remote_hint
                            } else {
                                R.string.catalog_search_local_hint
                            },
                            name,
                        ),
                        onQuery = model::setQuery,
                        onSubmit = model::submitSearch,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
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
                        catalogGrid(layout, ui, installs, connection.canInstall, model)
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
            .height(36.dp)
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
    installs: CatalogInstalls,
    canInstall: Boolean,
    model: CatalogViewModel,
) {
    val games = ui.displayedGames
    val isSearch = ui.isRemoteSearch
    val isBusy = if (isSearch) ui.searching else ui.loading
    val isLoaded = if (isSearch) ui.searchLoaded else ui.loaded
    val nextToken = if (isSearch) ui.searchNextPageToken else ui.nextPageToken
    val err = if (isSearch) ui.searchError else ui.pageError

    item(key = "catalog-header") {
        SectionHeader(
            stringResource(if (isSearch) R.string.catalog_section_search_results else R.string.catalog_section_games),
            tag = if (isSearch) "Search" else "Catalog",
        ) {
            if (isLoaded) Tag(games.size.toString() + if (nextToken != null) "+" else "")
        }
    }
    if (isLoaded && games.isEmpty() && err == null && !isBusy) {
        item(key = "catalog-empty") {
            Panel(Modifier.fillMaxWidth()) {
                EmptyState(
                    Icons.Outlined.SportsEsports,
                    stringResource(
                        if (ui.trimmedQuery.isNotEmpty()) {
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
                nextToken != null ->
                    AmphoraButton(stringResource(R.string.btn_load_more), model::loadMore, kind = ButtonKind.Secondary)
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

/**
 * Landscape-friendly 4:3 store cover (matching itch.io 630x500 and desktop store art without
 * slicing edge-to-edge logos), falling back to [GameCover]'s matte monogram when artwork is absent.
 */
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
        // Header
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

        // Scrollable body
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

        // Fixed bottom CTA bar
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
