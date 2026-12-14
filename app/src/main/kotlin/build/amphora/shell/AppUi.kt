package build.amphora.shell

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import build.amphora.ExternalLaunch
import build.amphora.LocalAppGraph
import build.amphora.Message
import build.amphora.R
import build.amphora.discovery.ImportScreen
import build.amphora.files.AddGameScreen
import build.amphora.game.GameScreen
import build.amphora.library.HiddenGamesScreen
import build.amphora.library.LibraryScreen
import build.amphora.logs.LogScreen
import build.amphora.logs.LogsScreen
import build.amphora.nav.AddGameRoute
import build.amphora.nav.BrowseRoute
import build.amphora.nav.GameRoute
import build.amphora.nav.GameSettingsRoute
import build.amphora.nav.HiddenRoute
import build.amphora.nav.LibraryGraph
import build.amphora.nav.LibraryRoute
import build.amphora.nav.LicensesRoute
import build.amphora.nav.LogRoute
import build.amphora.nav.LogsRoute
import build.amphora.nav.PluginCatalogRoute
import build.amphora.nav.PluginsRoute
import build.amphora.nav.SettingsGraph
import build.amphora.nav.SettingsRoute
import build.amphora.nav.StoreGraph
import build.amphora.nav.SystemRoute
import build.amphora.plugins.CatalogScreen
import build.amphora.plugins.GlobalDownloadsSheet
import build.amphora.plugins.PluginsScreen
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.session.SessionState
import build.amphora.settings.SettingsScreen
import build.amphora.system.LicensesScreen
import build.amphora.system.SystemScreen
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraHaptics
import build.amphora.ui.components.AmphoraMark
import build.amphora.ui.components.Backdrop
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.FocusReturnScope
import build.amphora.ui.components.LocalModalLayers
import build.amphora.ui.components.StatusDot
import build.amphora.ui.components.Tone
import build.amphora.ui.components.focusableClick
import build.amphora.ui.components.of
import build.amphora.ui.theme.Amphora
import build.amphora.ui.theme.AmphoraLayout
import build.amphora.ui.theme.AmphoraTheme
import build.amphora.ui.theme.LocalAmphoraLayout
import build.amphora.ui.theme.NavPlacement
import build.amphora.ui.theme.NavRailWidth
import build.amphora.ui.theme.amphoraLayoutFor
import build.amphora.ui.theme.overlineCase
import build.amphora.ui.theme.widthClassFor
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private enum class Tab(@get:StringRes val labelRes: Int, val icon: ImageVector, val graph: Any, val root: Any) {
    Library(R.string.tab_library, Icons.Outlined.SportsEsports, LibraryGraph, LibraryRoute),
    Store(R.string.tab_store, Icons.Outlined.Storefront, StoreGraph, PluginsRoute),
    Settings(R.string.tab_settings, Icons.Outlined.Tune, SettingsGraph, SystemRoute),
}

/** +1 when navigation moves to a later tab, -1 to an earlier one, 0 within a tab or outside them. */
private fun tabDirection(from: NavDestination, to: NavDestination): Int {
    val a = from.tab() ?: return 0
    val b = to.tab() ?: return 0
    return b.ordinal.compareTo(a.ordinal)
}

private const val TAB_IN_MS = 300
private const val TAB_OUT_MS = 140

/** The tab a destination belongs to; null for screens outside the tabs (logs). */
private fun NavDestination.tab(): Tab? = hierarchy.firstNotNullOfOrNull { destination ->
    when {
        destination.hasRoute<LibraryGraph>() -> Tab.Library
        destination.hasRoute<StoreGraph>() -> Tab.Store
        destination.hasRoute<SettingsGraph>() -> Tab.Settings
        else -> null
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AmphoraAppUi() {
    val graph = LocalAppGraph.current
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(graph) {
        launch { graph.openGameRequests.collect { nav.navigate(GameRoute(it)) } }
        launch {
            graph.messages.dismissals.collect {
                snackbar.currentSnackbarData?.dismiss()
            }
        }
        graph.messages.events.collect { message ->
            snackbar.currentSnackbarData?.dismiss()
            launch {
                // View / Select performs the toast's action while it shows (see ControllerInput).
                val held =
                    message.actionLabel?.let { label ->
                        ControllerInput.HeldAction(label) { snackbar.currentSnackbarData?.performAction() }
                    }
                if (held != null) ControllerInput.messageAction.value = held
                try {
                    val result = snackbar.showSnackbar(ToneVisuals(message))
                    if (result == SnackbarResult.ActionPerformed) {
                        message.onAction?.invoke()
                    }
                } finally {
                    if (held != null) ControllerInput.messageAction.compareAndSet(held, null)
                }
            }
        }
    }

    val entry by nav.currentBackStackEntryAsState()
    val current = entry?.destination?.tab()
    // Screens outside the tabs keep the tab they were opened from highlighted.
    var lastTab by rememberSaveable { mutableStateOf(Tab.Library) }
    LaunchedEffect(current) { if (current != null) lastTab = current }
    val selected = current ?: lastTab
    val selectedTab = rememberUpdatedState(selected)
    val visibleTabs = Tab.entries
    // Re-selecting the current tab returns to its root, as on every platform tab bar.
    val onTab: (Tab) -> Unit = { tab ->
        if (tab ==
            current
        ) {
            nav.popBackStack(tab.root, inclusive = false)
        } else {
            nav.openTab(tab)
        }
    }

    val messages: @Composable (Modifier) -> Unit = { modifier ->
        SnackbarHost(snackbar, modifier) { data ->
            val visuals = data.visuals as? ToneVisuals
            MessageBar(
                text = data.visuals.message,
                tone = visuals?.tone ?: Message.Tone.Info,
                actionLabel = data.visuals.actionLabel,
                onAction = { data.performAction() },
            )
        }
    }
    var floodProgress by remember { mutableFloatStateOf(0f) }
    val focusManager = LocalFocusManager.current
    val controllerActive by ControllerInput.active.collectAsStateWithLifecycle()
    val quickAvailable by ControllerInput.quickAvailable.collectAsStateWithLifecycle()
    val heldAction by ControllerInput.messageAction.collectAsStateWithLifecycle()
    val searchAvailable by ControllerInput.searchAvailable.collectAsStateWithLifecycle()
    val modalLayers = ControllerInput.modalLayers
    // The legend is a function of the router's own state: it lists what the keys do here and now.
    val hints =
        hintsFor(
            ShortcutState(
                modal = modalLayers.active,
                quick = quickAvailable,
                held = heldAction != null,
                search = searchAvailable,
            ),
        )
    val currentOnTab = rememberUpdatedState(onTab)
    val tabFocus = remember { Tab.entries.associateWith { FocusRequester() } }
    LaunchedEffect(nav) {
        ControllerInput.tabSteps.collect { delta ->
            val tab = visibleTabs.stepFrom(selectedTab.value, delta)
            currentOnTab.value(tab)
            // Focus follows the switch onto the new tab's item (rail or bottom bar), as on a
            // console: leaving it on the old item would contradict the selection.
            runCatching { tabFocus.getValue(tab).requestFocus() }
        }
    }
    Backdrop(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { focusManager.clearFocus() } },
    ) {
        // Sheets, dialogs and menus anywhere in the window stand the shell's shortcuts down.
        CompositionLocalProvider(LocalModalLayers provides modalLayers) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                // Bars and cutout only: the keyboard is not a screen inset. Including it (safeDrawing)
                // recomposed the root and re-padded every list on each frame of the IME animation;
                // screens with text inputs pad for the keyboard locally (imePadding).
                val system = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues()
                // The window's layout contract, from the width a cutout or side bar leaves usable:
                // where navigation sits, and whether the window is short.
                val direction = LocalLayoutDirection.current
                val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal).asPaddingValues()
                val usableWidth =
                    maxWidth - sides.calculateStartPadding(direction) - sides.calculateEndPadding(direction)
                val window = amphoraLayoutFor(usableWidth, maxHeight)
                val showHints = controllerActive && !WindowInsets.isImeVisible
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val s = launchSinkScale(floodProgress)
                            scaleX = s
                            scaleY = s
                        },
                ) {
                    if (window.nav == NavPlacement.Rail) {
                        Row(
                            Modifier.fillMaxSize().windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
                            ),
                        ) {
                            Rail(visibleTabs, selected, tabFocus, short = window.short, onSelect = onTab)
                            Column(Modifier.weight(1f).fillMaxHeight()) {
                                ContentSlot(window, Modifier.weight(1f).fillMaxWidth()) {
                                    ScreenInsets(
                                        PaddingValues(
                                            top = system.calculateTopPadding(),
                                            bottom = if (showHints) 0.dp else system.calculateBottomPadding(),
                                        ),
                                    ) {
                                        AppNavHost(nav = nav, sidewaysTabs = false)
                                    }
                                    // Toasts sit in the bottom-right corner aligned to the screen's content
                                    // gutter, clear of centered content and flush with page controls.
                                    Box(
                                        Modifier
                                            .align(Alignment.BottomCenter)
                                            .widthIn(max = ContentMaxWidth)
                                            .fillMaxWidth(),
                                    ) {
                                        messages(
                                            Modifier
                                                .align(Alignment.BottomEnd)
                                                .padding(end = 12.dp)
                                                .then(
                                                    if (showHints) {
                                                        Modifier
                                                    } else {
                                                        Modifier.windowInsetsPadding(
                                                            WindowInsets.safeDrawing
                                                                .union(WindowInsets.mandatorySystemGestures)
                                                                .only(WindowInsetsSides.Bottom),
                                                        )
                                                    },
                                                )
                                                .padding(bottom = 20.dp),
                                        )
                                    }
                                }
                                ControllerHints(
                                    visible = showHints,
                                    hints = hints,
                                    heldLabel = heldAction?.label,
                                    dense = window.short,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            ContentSlot(
                                window,
                                Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                            ) {
                                // The bottom bar takes the navigation bar inset.
                                ScreenInsets(PaddingValues(top = system.calculateTopPadding())) {
                                    AppNavHost(nav = nav, sidewaysTabs = true)
                                }
                                messages(Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
                            }
                            ControllerHints(
                                visible = showHints,
                                hints = hints,
                                heldLabel = heldAction?.label,
                                // The bar below takes the navigation bar inset.
                                bottomInset = false,
                                dense = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            BottomBar(visibleTabs, selected, tabFocus, onTab)
                        }
                    }
                }
                GlobalDownloadsSheet(onOpenGame = { nav.navigate(GameRoute(it)) })
                LaunchRevealOverlay(onProgress = { floodProgress = it })
                val pendingCloudConflict by graph.launcher.pendingCloudConflict.collectAsStateWithLifecycle()
                pendingCloudConflict?.let { conflict ->
                    CloudSyncConflictDialog(conflict = conflict)
                }
                val pendingExternalAdd by graph.pendingExternalAdd.collectAsStateWithLifecycle()
                pendingExternalAdd?.let { pending ->
                    val hostContext = LocalContext.current
                    ConfirmDialog(
                        overline = stringResource(R.string.external_add_confirm_overline),
                        title = stringResource(R.string.external_add_confirm_title, pending.displayName),
                        message = stringResource(R.string.external_add_confirm_body, pending.displayPath),
                        confirmLabel = stringResource(R.string.btn_add_and_launch),
                        filterTouchesWhenObscured = true,
                        onConfirm = { ExternalLaunch.confirmAndLaunch(pending, graph, hostContext) },
                        onDismiss = graph::clearExternalAddConfirmation,
                    )
                }
            }
        }
    }
}

/**
 * The region the screens get, beside the rail or above the bottom bar. Its measured width, not the
 * window's, decides the screens' density: content left compact by the rail gets compact tokens
 * ([Amphora.compact]), and [Amphora.layout] carries the width class that is really there.
 */
@Composable
private fun ContentSlot(window: AmphoraLayout, modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    BoxWithConstraints(modifier) {
        val layout = window.copy(content = widthClassFor(maxWidth))
        CompositionLocalProvider(LocalAmphoraLayout provides layout) {
            AmphoraTheme(compact = layout.compact) { content() }
        }
    }
}

private fun NavHostController.openTab(tab: Tab) {
    navigate(tab.graph) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * A destination whose focus comes back when it is shown again: Back from a screen it pushed lands
 * the controller on the card / row it left from, not on the rail or the back button.
 */
private inline fun <reified T : Any> NavGraphBuilder.screen(
    noinline content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit,
) {
    composable<T> { entry -> FocusReturnScope { content(entry) } }
}

@Composable
private fun AppNavHost(nav: NavHostController, sidewaysTabs: Boolean) {
    val sideways by rememberUpdatedState(sidewaysTabs)
    NavHost(
        navController = nav,
        startDestination = LibraryGraph,
        // Tabs move the way the control that picks them is laid out. Beside the rail they stack:
        // the next tab rises from below (the previous one settles from above). Above the bottom bar
        // they sit side by side: the next tab comes in from its side. Both with a slight scale;
        // pushes inside a tab keep the sideways drift.
        enterTransition = {
            when (val dir = tabDirection(initialState.destination, targetState.destination)) {
                0 -> fadeIn(tween(220)) + slideInHorizontally(tween(220)) { it / 28 }
                else -> {
                    val slide =
                        if (sideways) {
                            slideInHorizontally(tween(TAB_IN_MS, easing = EaseOutCubic)) { dir * it / 22 }
                        } else {
                            slideInVertically(tween(TAB_IN_MS, easing = EaseOutCubic)) { dir * it / 22 }
                        }
                    fadeIn(tween(TAB_IN_MS, delayMillis = TAB_OUT_MS / 2)) +
                        slide +
                        scaleIn(tween(TAB_IN_MS, easing = EaseOutCubic), initialScale = 0.985f)
                }
            }
        },
        exitTransition = {
            when (val dir = tabDirection(initialState.destination, targetState.destination)) {
                0 -> fadeOut(tween(160))
                else ->
                    fadeOut(tween(TAB_OUT_MS)) +
                        if (sideways) {
                            slideOutHorizontally(tween(TAB_OUT_MS)) { -dir * it / 48 }
                        } else {
                            slideOutVertically(tween(TAB_OUT_MS)) { -dir * it / 48 }
                        }
            }
        },
        popEnterTransition = { fadeIn(tween(220)) },
        popExitTransition = { fadeOut(tween(160)) + slideOutHorizontally(tween(160)) { it / 28 } },
    ) {
        navigation<LibraryGraph>(startDestination = LibraryRoute) {
            screen<LibraryRoute> {
                LibraryScreen(
                    onOpenGame = { nav.navigate(GameRoute(it)) },
                    onAddGame = { nav.navigate(AddGameRoute) },
                    onOpenStore = { nav.openTab(Tab.Store) },
                    onOpenLog = { nav.navigate(LogRoute(it)) },
                    onOpenGameSettings = { nav.navigate(GameSettingsRoute(it)) },
                    onOpenHidden = { nav.navigate(HiddenRoute()) },
                )
            }
            screen<GameRoute> { entry ->
                val id = entry.toRoute<GameRoute>().id
                GameScreen(
                    id = id,
                    onBack = nav::popBackStack,
                    onOpenSettings = { nav.navigate(GameSettingsRoute(id)) },
                    onOpenLog = { nav.navigate(LogRoute(it)) },
                    onOpenRecommendedSettings = { nav.navigate(GameSettingsRoute(id, recommendedOnly = true)) },
                )
            }
            screen<GameSettingsRoute> { entry ->
                val route = entry.toRoute<GameSettingsRoute>()
                SettingsScreen(
                    gameId = route.id,
                    onBack = nav::popBackStack,
                    initialRecommendedOnly = route.recommendedOnly,
                )
            }
            screen<AddGameRoute> {
                ImportScreen(
                    onBack = nav::popBackStack,
                    onOpenGame = { id -> nav.navigate(GameRoute(id)) },
                    onBrowse = { dir, pickFolder -> nav.navigate(BrowseRoute(dir, pickFolder)) },
                    onOpenHidden = { tab -> nav.navigate(HiddenRoute(tab, auto = false)) },
                )
            }
            screen<BrowseRoute> { entry ->
                val route = entry.toRoute<BrowseRoute>()
                val graph = LocalAppGraph.current
                AddGameScreen(
                    onBack = nav::popBackStack,
                    onAdded = { id -> nav.navigate(GameRoute(id)) },
                    initialDir = route.initialDir,
                    pickFolder = route.pickFolder,
                    onPickFolder = { dir ->
                        val added = graph.discovery.pinFolder(dir)
                        val msgRes =
                            if (added) {
                                R.string.import_msg_folder_pinned
                            } else {
                                R.string.import_msg_folder_already_pinned
                            }
                        graph.messages.show(
                            graph.string(msgRes, dir.name.ifEmpty { dir.path }),
                            if (added) Message.Tone.Ok else Message.Tone.Info,
                        )
                        nav.popBackStack()
                    },
                )
            }
        }
        navigation<StoreGraph>(startDestination = PluginsRoute) {
            screen<PluginsRoute> {
                PluginsScreen(
                    onBack = null,
                    onOpenCatalog = { pluginId -> nav.navigate(PluginCatalogRoute(pluginId)) },
                    onOpenGame = { nav.navigate(GameRoute(it)) },
                )
            }
            screen<PluginCatalogRoute> { entry ->
                CatalogScreen(
                    pluginId = entry.toRoute<PluginCatalogRoute>().pluginId,
                    onBack = nav::popBackStack,
                    onOpenGame = { nav.navigate(GameRoute(it)) },
                )
            }
        }
        navigation<SettingsGraph>(startDestination = SystemRoute) {
            screen<SystemRoute> {
                SystemScreen(
                    onOpenGameDefaults = { nav.navigate(SettingsRoute) },
                    onOpenLogs = { nav.navigate(LogsRoute) },
                    onOpenHidden = { nav.navigate(HiddenRoute()) },
                    onOpenLicenses = { nav.navigate(LicensesRoute) },
                )
            }
            screen<SettingsRoute> { SettingsScreen(gameId = null, onBack = nav::popBackStack) }
            screen<LicensesRoute> {
                LicensesScreen(onBack = nav::popBackStack)
            }
            screen<LogsRoute> {
                LogsScreen(onBack = nav::popBackStack, onOpen = { nav.navigate(LogRoute(it)) })
            }
        }
        screen<HiddenRoute> { entry ->
            val route = entry.toRoute<HiddenRoute>()
            HiddenGamesScreen(
                initialTab = route.tab,
                autoPickTab = route.auto,
                onBack = nav::popBackStack,
                onOpenGame = { nav.navigate(GameRoute(it)) },
            )
        }
        screen<LogRoute> { entry ->
            LogScreen(id = entry.toRoute<LogRoute>().id, onBack = nav::popBackStack)
        }
    }
}

/**
 * The navigation rail. [short] windows (a phone on its side) drop the mark and tighten the
 * padding, so three tabs and the status badge fit a 320dp-tall window.
 */
@Composable
private fun Rail(
    tabs: List<Tab>,
    selected: Tab,
    focus: Map<Tab, FocusRequester>,
    short: Boolean,
    onSelect: (Tab) -> Unit,
) {
    val colors = Amphora.colors
    val view = LocalView.current
    val density = LocalDensity.current
    val itemTops = remember { mutableStateMapOf<Tab, Float>() }
    val targetTop = itemTops[selected]
    val indicatorTop = remember { Animatable(0f) }
    var railPositioned by remember { mutableStateOf(false) }
    LaunchedEffect(targetTop) {
        val top = targetTop ?: return@LaunchedEffect
        if (!railPositioned) {
            indicatorTop.snapTo(top)
            railPositioned = true
        } else {
            indicatorTop.animateTo(
                top,
                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 600f),
            )
        }
    }
    Column(
        Modifier
            .fillMaxHeight()
            // The edge hairline below completes NavRailWidth.
            .width(NavRailWidth - 1.dp)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical))
            .padding(vertical = if (short) 8.dp else 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (!short) {
            AmphoraMark(Modifier.width(22.dp))
            Spacer(Modifier.height(28.dp))
        }
        Box(contentAlignment = Alignment.TopCenter) {
            if (railPositioned) {
                // Critically damped indicator pill behind the active tab icon.
                Box(
                    Modifier
                        .offset { IntOffset(0, (indicatorTop.value + with(density) { 8.dp.toPx() }).roundToInt()) }
                        .size(width = 52.dp, height = 30.dp)
                        .clip(RoundedCornerShape(50))
                        .background(colors.accentSoft)
                        .border(1.dp, colors.accent.copy(alpha = 0.30f), RoundedCornerShape(50)),
                )
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                tabs.forEach { tab ->
                    RailItem(
                        tab = tab,
                        selected = tab == selected,
                        modifier = Modifier
                            .focusRequester(focus.getValue(tab))
                            .onGloballyPositioned { coords -> itemTops[tab] = coords.positionInParent().y },
                    ) {
                        if (tab != selected) AmphoraHaptics.tick(view)
                        onSelect(tab)
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        StatusLights(onOpenSystem = { onSelect(Tab.Settings) })
    }
    Box(
        Modifier
            .fillMaxHeight()
            .width(1.dp)
            .background(colors.hairline),
    )
}

@Composable
private fun RailItem(tab: Tab, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = Amphora.colors
    val iconTint by animateColorAsState(
        targetValue = if (selected) colors.accent else colors.textMuted,
        label = "railIconTint",
    )
    val labelColor by animateColorAsState(
        targetValue = if (selected) colors.text else colors.textMuted,
        label = "railLabelColor",
    )
    Column(
        modifier
            .width(76.dp)
            .clip(MaterialTheme.shapes.medium)
            .focusableClick(MaterialTheme.shapes.medium, role = Role.Tab, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(width = 52.dp, height = 30.dp), contentAlignment = Alignment.Center) {
            Icon(
                tab.icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(tab.labelRes),
            style = MaterialTheme.typography.labelSmall,
            color = labelColor,
        )
    }
}

@Composable
private fun BottomBar(tabs: List<Tab>, selected: Tab, focus: Map<Tab, FocusRequester>, onSelect: (Tab) -> Unit) {
    val colors = Amphora.colors
    val view = LocalView.current
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.hairline))
        ReturnToGameBar()
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                )
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            tabs.forEach { tab ->
                BottomBarItem(
                    tab = tab,
                    selected = tab == selected,
                    modifier = Modifier.focusRequester(focus.getValue(tab)),
                ) {
                    if (tab != selected) AmphoraHaptics.tick(view)
                    onSelect(tab)
                }
            }
        }
    }
}

/**
 * The bottom bar's way back into a running game: one tap from any tab, the phone layout's
 * counterpart of the rail's status badge. It slides in only while a session is live.
 */
@Composable
private fun ReturnToGameBar() {
    val graph = LocalAppGraph.current
    val session by graph.sdk.sessions.state.collectAsStateWithLifecycle()
    val live = (session as? SessionState.Live)?.session
    // Keeps the title while the bar animates out after the session ended.
    var lastLive by remember { mutableStateOf(live) }
    SideEffect { if (live != null) lastLive = live }
    val shown = live ?: lastLive
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.medium
    AnimatedVisibility(
        visible = live != null,
        enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 2.dp)
                .heightIn(min = 48.dp)
                .clip(shape)
                .background(colors.ok.copy(alpha = 0.08f))
                .border(1.dp, colors.ok.copy(alpha = 0.28f), shape)
                .focusableClick(shape, onClickLabel = stringResource(R.string.status_resume_session)) {
                    graph.launcher.resume()
                }
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatusDot(Tone.Ok, pulse = true, size = 7.dp)
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.pill_running).overlineCase(),
                    style = Amphora.type.overline,
                    color = colors.ok,
                    maxLines = 1,
                )
                Text(
                    shown?.title.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                stringResource(R.string.game_btn_resume),
                style = MaterialTheme.typography.labelLarge,
                color = colors.ok,
                maxLines = 1,
            )
            Icon(Icons.Outlined.PlayArrow, contentDescription = null, tint = colors.ok, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun BottomBarItem(tab: Tab, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = Amphora.colors
    val pillBg by animateColorAsState(
        targetValue = if (selected) colors.accentSoft else colors.canvas.copy(alpha = 0f),
        label = "bottomPillBg",
    )
    val iconTint by animateColorAsState(
        targetValue = if (selected) colors.accent else colors.textMuted,
        label = "bottomIconTint",
    )
    val labelColor by animateColorAsState(
        targetValue = if (selected) colors.text else colors.textMuted,
        label = "bottomLabelColor",
    )
    Column(
        modifier
            .width(72.dp)
            .clip(MaterialTheme.shapes.medium)
            .focusableClick(MaterialTheme.shapes.medium, role = Role.Tab, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(width = 48.dp, height = 26.dp)
                .clip(RoundedCornerShape(50))
                .background(pillBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                tab.icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(19.dp),
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            stringResource(tab.labelRes),
            style = MaterialTheme.typography.labelSmall,
            color = labelColor,
            maxLines = 1,
        )
    }
}

/**
 * Runtime or session at a glance, at the foot of the rail: one single-line badge. A live session
 * replaces the runtime light (it can only run on a ready runtime), so two green dots never compete.
 */
@Composable
private fun StatusLights(onOpenSystem: () -> Unit) {
    val graph = LocalAppGraph.current
    val runtime by graph.sdk.runtime.state.collectAsStateWithLifecycle()
    val session by graph.sdk.sessions.state.collectAsStateWithLifecycle()
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.small
    val live = session as? SessionState.Live
    if (live != null || session is SessionState.Launching) {
        val resumeDesc = stringResource(R.string.status_resume_session)
        RailBadge(
            label = stringResource(R.string.pill_running),
            tone = Tone.Ok,
            pulse = true,
            labelColor = colors.ok,
            modifier = Modifier
                .clip(shape)
                .background(colors.ok.copy(alpha = 0.08f))
                .border(1.dp, colors.ok.copy(alpha = 0.28f), shape)
                .focusableClick(shape, enabled = live != null, onClickLabel = resumeDesc) {
                    graph.launcher.resume()
                },
        )
        return
    }
    val (tone, label) =
        when (runtime) {
            is RuntimeState.Ready -> Tone.Ok to stringResource(R.string.status_runtime_ready)
            is RuntimeState.Working -> Tone.Accent to stringResource(R.string.status_runtime_installing)
            is RuntimeState.Failed -> Tone.Danger to stringResource(R.string.status_runtime_error)
            is RuntimeState.Missing -> Tone.Warn to stringResource(R.string.status_runtime_missing)
            RuntimeState.Checking -> Tone.Neutral to "…"
        }
    val description = stringResource(R.string.status_runtime) + " · " + label
    RailBadge(
        label = label,
        tone = tone,
        pulse = runtime is RuntimeState.Working,
        labelColor = if (tone == Tone.Ok || tone == Tone.Neutral) colors.textMuted else colors.of(tone),
        modifier = Modifier
            .clip(shape)
            .focusableClick(shape, onClickLabel = stringResource(R.string.tab_settings), onClick = onOpenSystem)
            .semantics(mergeDescendants = true) { contentDescription = description },
    )
}

@Composable
private fun RailBadge(label: String, tone: Tone, pulse: Boolean, labelColor: Color, modifier: Modifier) {
    Row(
        modifier.widthIn(min = 56.dp, max = 72.dp).padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        StatusDot(tone, pulse = pulse, size = 6.dp)
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = labelColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private class ToneVisuals(message: Message) : SnackbarVisuals {
    val tone: Message.Tone = message.tone
    override val message: String = message.text
    override val actionLabel: String? = message.actionLabel
    override val withDismissAction: Boolean = false
    override val duration: SnackbarDuration =
        when {
            message.tone == Message.Tone.Error -> SnackbarDuration.Long
            message.actionLabel != null -> SnackbarDuration.Long
            else -> SnackbarDuration.Short
        }
}

@Composable
private fun MessageBar(text: String, tone: Message.Tone, actionLabel: String? = null, onAction: () -> Unit = {}) {
    val colors = Amphora.colors
    val accent =
        when (tone) {
            Message.Tone.Info -> colors.info
            Message.Tone.Ok -> colors.ok
            Message.Tone.Warn -> colors.warn
            Message.Tone.Error -> colors.danger
        }
    Row(
        Modifier
            .padding(horizontal = 16.dp)
            .widthIn(max = 580.dp)
            .shadow(24.dp, MaterialTheme.shapes.medium, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(MaterialTheme.shapes.medium)
            .background(colors.surfaceRaised)
            .border(1.dp, Color.White.copy(alpha = 0.14f), MaterialTheme.shapes.medium)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(width = 3.dp, height = 18.dp).clip(RoundedCornerShape(2.dp)).background(accent))
        Spacer(Modifier.width(12.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.text,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (actionLabel != null) {
            Spacer(Modifier.width(12.dp))
            AmphoraButton(actionLabel, onAction, kind = ButtonKind.Secondary, size = ButtonSize.Compact)
        }
    }
}
