package build.amphora.discovery

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import build.amphora.LocalAppGraph
import build.amphora.Message
import build.amphora.R
import build.amphora.files.StorageRoots
import build.amphora.game.ExeRole
import build.amphora.sdk.library.AddResult
import build.amphora.shell.PageTabsShortcut
import build.amphora.shell.Screen
import build.amphora.shell.quickActionTarget
import build.amphora.shell.rememberNow
import build.amphora.shell.stepFrom
import build.amphora.system.StorageAccess
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraMenu
import build.amphora.ui.components.AmphoraMenuDivider
import build.amphora.ui.components.AmphoraMenuItem
import build.amphora.ui.components.AmphoraSwitch
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.Callout
import build.amphora.ui.components.EmptyState
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.IconAction
import build.amphora.ui.components.IconTile
import build.amphora.ui.components.InlineDisclosure
import build.amphora.ui.components.ListRow
import build.amphora.ui.components.Panel
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.Segmented
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.components.focusableClick
import build.amphora.ui.components.keyActivatable
import build.amphora.ui.components.panelSlice
import build.amphora.ui.format.Formats
import build.amphora.ui.format.formatAgo
import build.amphora.ui.theme.Amphora
import java.io.File
import kotlinx.coroutines.launch

private enum class ImportTab { Discover, Folders }

private data class AddedSessionItem(val group: DiscoveredGroup, val gameId: String)

/**
 * Unified local game import screen:
 * - **Discover**: instant MediaStore index + pinned folder supplemental scan, grouped by game root
 *   with inline primary-exe switcher and collapsed "Other programs".
 * - **Folders**: transparent control over whole-device indexing, pinned folders, and manual browsing.
 */
@Composable
fun ImportScreen(
    onBack: () -> Unit,
    onOpenGame: (String) -> Unit,
    onBrowse: (initialDir: String?, pickFolder: Boolean) -> Unit,
    onOpenHidden: (tab: Int) -> Unit,
) {
    val graph = LocalAppGraph.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snapshot by graph.discovery.snapshot.collectAsStateWithLifecycle()
    val config by graph.discovery.config.collectAsStateWithLifecycle()
    val now by rememberNow(periodMillis = 30_000)
    val colors = Amphora.colors

    var tab by rememberSaveable { mutableStateOf(ImportTab.Discover) }
    var hasStorageAccess by remember { mutableStateOf(StorageAccess.granted()) }
    var addingKey by remember { mutableStateOf<String?>(null) }
    var addingAll by remember { mutableStateOf(false) }
    var othersExpanded by rememberSaveable { mutableStateOf(false) }
    var overflowOpen by remember { mutableStateOf(false) }

    // Per-session exe overrides chosen from the inline `▾` menu before tapping Add.
    val selectedExeByRoot = remember { mutableStateMapOf<String, String>() }
    // Keep cards added during this visit in-place as "In library · Open" even after discovery prunes them.
    val addedInSession = remember { mutableStateMapOf<String, AddedSessionItem>() }
    val storageRoots = remember(context, hasStorageAccess) { StorageRoots.list(context, graph.sdk.sideloadDir) }

    LifecycleResumeEffect(graph, context) {
        hasStorageAccess = StorageAccess.granted()
        graph.discovery.refreshIfStale(minIntervalMs = 5_000L)
        onPauseOrDispose {}
    }
    PageTabsShortcut { delta -> tab = ImportTab.entries.stepFrom(tab, delta) }

    LaunchedEffect(tab, snapshot.hasScanned, snapshot.games.size) {
        if (tab == ImportTab.Discover && snapshot.hasScanned) {
            graph.discovery.markCurrentGamesSeen()
        }
    }

    val pendingGames =
        remember(snapshot.games, addedInSession.size) {
            snapshot.games.filterNot { it.rootCanonicalPath in addedInSession }
        }
    val displayGameRows =
        remember(snapshot.games, addedInSession.size) {
            val present = snapshot.games.map { it.rootCanonicalPath }.toSet()
            snapshot.games +
                addedInSession.values.filter {
                    !it.group.isLoose && it.group.rootCanonicalPath !in present
                }.map { it.group }
        }
    val displayOtherRows =
        remember(snapshot.others, addedInSession.size) {
            val present = snapshot.others.map { it.rootCanonicalPath }.toSet()
            snapshot.others +
                addedInSession.values.filter {
                    it.group.isLoose && it.group.rootCanonicalPath !in present
                }.map { it.group }
        }

    fun chosenExeOf(group: DiscoveredGroup): DiscoveredExe = selectedExeByRoot[group.rootCanonicalPath]?.let { path ->
        group.exes.firstOrNull { it.canonicalPath == path }
    } ?: group.primaryExe

    // A game folder keeps its own folder as drive D:, a loose exe gets the inferred one.
    suspend fun addToLibrary(group: DiscoveredGroup, exe: DiscoveredExe): AddResult = graph.sdk.library.add(
        exe.file,
        rootDir = if (group.isLoose) null else group.rootDir,
        title = group.title,
    )

    fun addOne(group: DiscoveredGroup, chosenExe: DiscoveredExe) {
        if (addingKey != null || addingAll) return
        addingKey = group.rootCanonicalPath
        scope.launch {
            try {
                when (val result = addToLibrary(group, chosenExe)) {
                    is AddResult.Added -> {
                        addedInSession[group.rootCanonicalPath] = AddedSessionItem(group, result.game.id)
                        graph.discovery.onExeExplicitlyAdded(chosenExe.file)
                        graph.messages.show(
                            text = graph.string(R.string.msg_game_added, result.game.title),
                            tone = Message.Tone.Ok,
                            actionLabel = graph.string(R.string.btn_undo),
                            onAction = {
                                graph.scope.launch {
                                    graph.sdk.library.remove(result.game.id)
                                    addedInSession.remove(group.rootCanonicalPath)
                                    graph.discovery.refresh()
                                }
                            },
                        )
                    }
                    is AddResult.AlreadyAdded -> {
                        addedInSession[group.rootCanonicalPath] = AddedSessionItem(group, result.game.id)
                        graph.messages.show(
                            graph.string(R.string.msg_game_already_added, result.game.title),
                            Message.Tone.Info,
                        )
                    }
                    is AddResult.Rejected -> {
                        graph.messages.show(
                            graph.string(R.string.msg_game_rejected, result.reason),
                            Message.Tone.Warn,
                        )
                    }
                }
            } finally {
                addingKey = null
            }
        }
    }

    // Only confident games (the Discover list): installers and loose programs are never bulk-added.
    fun addAllConfident() {
        val targets = pendingGames.filter { it.isConfidentGame }
        if (targets.isEmpty() || addingAll || addingKey != null) return
        addingAll = true
        scope.launch {
            val added = ArrayList<Pair<String, String>>()
            var failed = 0
            try {
                for (group in targets) {
                    val chosen = chosenExeOf(group)
                    when (val res = addToLibrary(group, chosen)) {
                        is AddResult.Added -> {
                            addedInSession[group.rootCanonicalPath] = AddedSessionItem(group, res.game.id)
                            graph.discovery.onExeExplicitlyAdded(chosen.file)
                            added += group.rootCanonicalPath to res.game.id
                        }
                        is AddResult.AlreadyAdded -> {
                            addedInSession[group.rootCanonicalPath] = AddedSessionItem(group, res.game.id)
                        }
                        is AddResult.Rejected -> failed++
                    }
                }
                val text =
                    when {
                        added.isEmpty() -> graph.plural(R.plurals.import_msg_add_all_failed, failed, failed)
                        failed > 0 -> graph.plural(R.plurals.import_msg_added_some, added.size, added.size, failed)
                        else -> graph.plural(R.plurals.import_msg_added_all, added.size, added.size)
                    }
                graph.messages.show(
                    text = text,
                    tone = if (failed > 0) Message.Tone.Warn else Message.Tone.Ok,
                    actionLabel = if (added.isEmpty()) null else graph.string(R.string.btn_undo_count, added.size),
                    onAction = {
                        graph.scope.launch {
                            for ((root, id) in added) {
                                graph.sdk.library.remove(id)
                                addedInSession.remove(root)
                            }
                            graph.discovery.refresh()
                        }
                    },
                )
            } finally {
                addingAll = false
            }
        }
    }

    fun hide(group: DiscoveredGroup) {
        graph.discovery.hideGroup(group)
        graph.messages.show(
            text =
            if (group.isLoose) {
                graph.string(R.string.import_msg_hidden_exe, group.primaryExe.name)
            } else {
                graph.string(R.string.import_msg_hidden_game, group.title)
            },
            tone = Message.Tone.Info,
            actionLabel = graph.string(R.string.btn_undo),
            onAction = { graph.discovery.restoreGroup(group) },
        )
    }

    fun exclude(canon: String) {
        graph.discovery.excludeFolder(canon)
        graph.messages.show(
            text = graph.string(R.string.import_msg_excluded_folder, File(canon).name),
            tone = Message.Tone.Info,
            actionLabel = graph.string(R.string.btn_undo),
            onAction = { graph.discovery.restoreFolder(canon) },
        )
    }

    val subtitle =
        if (tab == ImportTab.Discover) {
            val scopeText =
                if (config.scanWholeDevice && hasStorageAccess) {
                    if (config.pinnedFolders.isEmpty()) {
                        stringResource(R.string.import_scope_whole_device)
                    } else {
                        pluralStringResource(
                            R.plurals.import_scope_device_and_folders,
                            config.pinnedFolders.size,
                            config.pinnedFolders.size,
                        )
                    }
                } else {
                    pluralStringResource(
                        R.plurals.import_scope_folders_only,
                        config.pinnedFolders.size,
                        config.pinnedFolders.size,
                    )
                }
            if (snapshot.scannedAt > 0L) "$scopeText · ${formatAgo(snapshot.scannedAt, now)}" else scopeText
        } else {
            stringResource(R.string.import_folders_reassurance)
        }
    val confidentPending = pendingGames.count { it.isConfidentGame }

    Screen(
        title = stringResource(R.string.add_game_title),
        subtitle = subtitle,
        maxWidth = 880.dp,
        onBack = onBack,
        // Rows are separate lazy items drawn as panel slices; sections space themselves.
        itemSpacing = 0.dp,
        actions = {
            if (tab == ImportTab.Discover && confidentPending >= 2) {
                AmphoraButton(
                    stringResource(R.string.import_btn_add_all, confidentPending),
                    onClick = ::addAllConfident,
                    kind = ButtonKind.Primary,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.Add,
                    enabled = !addingAll && addingKey == null,
                )
            }
            IconAction(
                Icons.Outlined.Refresh,
                stringResource(R.string.btn_refresh),
                onClick = { graph.discovery.refresh() },
                enabled = !snapshot.scanning,
            )
            Box {
                IconAction(
                    Icons.Outlined.MoreHoriz,
                    stringResource(R.string.import_more_actions),
                    onClick = { overflowOpen = true },
                )
                AmphoraMenu(expanded = overflowOpen, onDismiss = { overflowOpen = false }) {
                    AmphoraMenuItem(
                        stringResource(R.string.import_menu_browse_manual),
                        onClick = {
                            overflowOpen = false
                            onBrowse(null, false)
                        },
                        icon = Icons.Outlined.FolderOpen,
                    )
                    AmphoraMenuItem(
                        stringResource(R.string.import_menu_view_hidden),
                        onClick = {
                            overflowOpen = false
                            onOpenHidden(if (tab == ImportTab.Folders) 2 else 1)
                        },
                        icon = Icons.Outlined.VisibilityOff,
                    )
                }
            }
        },
    ) {
        sectionGap("gap-header")
        item(key = "import-tabs") {
            val discoverLabel =
                if (pendingGames.isNotEmpty()) {
                    stringResource(R.string.import_tab_discover_count, pendingGames.size)
                } else {
                    stringResource(R.string.import_tab_discover)
                }
            val foldersLabel =
                if (config.pinnedFolders.isNotEmpty()) {
                    stringResource(R.string.import_tab_folders_count, config.pinnedFolders.size)
                } else {
                    stringResource(R.string.import_tab_folders)
                }
            Segmented(
                options = ImportTab.entries,
                selected = tab,
                onSelect = { tab = it },
                label = { item ->
                    when (item) {
                        ImportTab.Discover -> discoverLabel
                        ImportTab.Folders -> foldersLabel
                    }
                },
            )
        }
        sectionGap("gap-tabs")

        if (snapshot.scanning) {
            item(key = "import-progress") {
                ProgressTrack(null, ticks = false, height = 3.dp)
            }
            sectionGap("gap-progress")
        }

        if (!hasStorageAccess) {
            item(key = "import-storage-permission") {
                Callout(
                    title = stringResource(R.string.import_access_title),
                    tone = Tone.Warn,
                    icon = Icons.Outlined.Key,
                    detail = stringResource(R.string.import_access_detail),
                    actions = {
                        AmphoraButton(
                            stringResource(R.string.btn_grant_access),
                            onClick = { StorageAccess.request(context) },
                            kind = ButtonKind.Primary,
                            size = ButtonSize.Compact,
                            icon = Icons.Outlined.Key,
                        )
                        AmphoraButton(
                            stringResource(R.string.import_menu_browse_manual),
                            onClick = { onBrowse(null, false) },
                            kind = ButtonKind.Ghost,
                            size = ButtonSize.Compact,
                        )
                    },
                )
            }
            sectionGap("gap-permission")
        }

        if (tab == ImportTab.Discover) {
            if (displayGameRows.isEmpty() && !snapshot.scanning) {
                item(key = "discover-empty") {
                    Panel(Modifier.fillMaxWidth()) {
                        EmptyState(
                            icon = Icons.Outlined.SportsEsports,
                            title = stringResource(R.string.import_empty_title),
                            detail = stringResource(R.string.import_empty_detail),
                            action = {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    AmphoraButton(
                                        stringResource(R.string.import_menu_browse_manual),
                                        onClick = { onBrowse(null, false) },
                                        kind = ButtonKind.Primary,
                                        icon = Icons.Outlined.FolderOpen,
                                    )
                                    AmphoraButton(
                                        stringResource(R.string.import_btn_manage_folders),
                                        onClick = { tab = ImportTab.Folders },
                                        kind = ButtonKind.Secondary,
                                        icon = Icons.Outlined.Folder,
                                    )
                                }
                            },
                        )
                    }
                }
                sectionGap("gap-empty")
            } else if (displayGameRows.isNotEmpty()) {
                val last = displayGameRows.lastIndex
                itemsIndexed(displayGameRows, key = { _, g -> "game:${g.rootCanonicalPath}" }) { index, group ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .panelSlice(
                                first = index == 0,
                                last = index == last,
                                fill = colors.surface,
                                edge = colors.hairline,
                            )
                            .padding(horizontal = 6.dp)
                            .padding(top = if (index == 0) 6.dp else 0.dp, bottom = if (index == last) 6.dp else 0.dp),
                    ) {
                        if (index > 0) Hairline()
                        val chosenExe = chosenExeOf(group)
                        DiscoverGameRow(
                            group = group,
                            selectedExe = chosenExe,
                            friendlyFolder = graph.discovery.friendlyPath(group.rootDir.path, storageRoots),
                            addedGameId = addedInSession[group.rootCanonicalPath]?.gameId,
                            busy = addingKey == group.rootCanonicalPath || addingAll,
                            enabled = addingKey == null && !addingAll,
                            onSelectExe = { exe -> selectedExeByRoot[group.rootCanonicalPath] = exe.canonicalPath },
                            onAdd = { addOne(group, chosenExe) },
                            onOpenGame = onOpenGame,
                            onHide = { hide(group) },
                            onExcludeFolder = { exclude(group.rootCanonicalPath) },
                            onBrowseFolder = { onBrowse(group.rootDir.path, false) },
                        )
                    }
                }
                sectionGap("gap-games")
            }

            if (displayOtherRows.isNotEmpty()) {
                item(key = "discover-others") {
                    Panel(
                        Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(12.dp),
                    ) {
                        InlineDisclosure(
                            label = stringResource(R.string.import_others_title, displayOtherRows.size),
                            expanded = othersExpanded,
                            onToggle = { othersExpanded = !othersExpanded },
                        ) {
                            Text(
                                stringResource(R.string.import_others_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textMuted,
                            )
                        }
                    }
                }
                if (othersExpanded) {
                    val last = displayOtherRows.lastIndex
                    item(key = "gap-others-head") { Spacer(Modifier.height(8.dp)) }
                    itemsIndexed(displayOtherRows, key = { _, g -> "other:${g.rootCanonicalPath}" }) { index, group ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .panelSlice(
                                    first = index == 0,
                                    last = index == last,
                                    fill = colors.surface,
                                    edge = colors.hairline,
                                ).padding(horizontal = 10.dp)
                                .padding(
                                    top = if (index ==
                                        0
                                    ) {
                                        4.dp
                                    } else {
                                        0.dp
                                    },
                                    bottom = if (index == last) 4.dp else 0.dp,
                                ),
                        ) {
                            if (index > 0) Hairline()
                            OtherExeRow(
                                exe = group.primaryExe,
                                friendlyFolder = graph.discovery.friendlyPath(group.rootDir.path, storageRoots),
                                addedGameId = addedInSession[group.rootCanonicalPath]?.gameId,
                                busy = addingKey == group.rootCanonicalPath || addingAll,
                                enabled = addingKey == null && !addingAll,
                                onAdd = { addOne(group, group.primaryExe) },
                                onOpenGame = onOpenGame,
                                onHide = { hide(group) },
                            )
                        }
                    }
                }
                sectionGap("gap-others")
            }
        } else {
            item(key = "folders-panel") {
                Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(6.dp)) {
                    ListRow(
                        title = stringResource(R.string.import_whole_device_title),
                        detail = stringResource(R.string.import_whole_device_detail),
                        leading = { IconTile(Icons.Outlined.PhoneAndroid, tint = colors.accent) },
                        trailing = {
                            AmphoraSwitch(
                                checked = config.scanWholeDevice && hasStorageAccess,
                                enabled = hasStorageAccess,
                                onCheckedChange = { graph.discovery.setScanWholeDevice(it) },
                            )
                        },
                        onClick = if (hasStorageAccess) {
                            { graph.discovery.setScanWholeDevice(!config.scanWholeDevice) }
                        } else {
                            null
                        },
                    )
                    config.pinnedFolders.forEach { path ->
                        Hairline()
                        PinnedFolderRow(
                            friendlyPath = graph.discovery.friendlyPath(path, storageRoots),
                            stats = snapshot.folderStats[path],
                            onBrowse = { onBrowse(path, false) },
                            onUnpin = { graph.discovery.unpinFolder(path) },
                            onExclude = { exclude(path) },
                        )
                    }
                    Hairline()
                    ListRow(
                        title = stringResource(R.string.import_btn_add_folder),
                        detail = stringResource(R.string.import_btn_add_folder_detail),
                        leading = { IconTile(Icons.Outlined.Add, tint = colors.accent) },
                        trailing = {
                            Icon(
                                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                contentDescription = null,
                                tint = colors.textFaint,
                            )
                        },
                        onClick = { onBrowse(null, true) },
                    )
                }
            }
            sectionGap("gap-folders")

            if (config.excludedFolders.isNotEmpty()) {
                item(key = "folders-excluded-footer") {
                    Box(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
                        AmphoraButton(
                            pluralStringResource(
                                R.plurals.import_excluded_folders_footer,
                                config.excludedFolders.size,
                                config.excludedFolders.size,
                            ),
                            onClick = { onOpenHidden(2) },
                            kind = ButtonKind.Ghost,
                            size = ButtonSize.Compact,
                            icon = Icons.Outlined.VisibilityOff,
                        )
                    }
                }
            }
        }
        item(key = "import-toast-clearance") {
            Spacer(Modifier.height(44.dp))
        }
    }
}

private fun LazyListScope.sectionGap(key: String) {
    item(key = key, contentType = "gap") { Spacer(Modifier.height(16.dp)) }
}

@Composable
private fun DiscoverGameRow(
    group: DiscoveredGroup,
    selectedExe: DiscoveredExe,
    friendlyFolder: String,
    addedGameId: String?,
    busy: Boolean,
    enabled: Boolean,
    onSelectExe: (DiscoveredExe) -> Unit,
    onAdd: () -> Unit,
    onOpenGame: (String) -> Unit,
    onHide: () -> Unit,
    onExcludeFolder: () -> Unit,
    onBrowseFolder: () -> Unit,
) {
    val colors = Amphora.colors
    var exeMenuOpen by remember { mutableStateOf(false) }
    var rowMenuOpen by remember { mutableStateOf(false) }
    val otherCount = (group.exes.size - 1).coerceAtLeast(0)
    val metaParts =
        buildList {
            when (selectedExe.languageTag) {
                "CHS" -> add(stringResource(R.string.launch_options_lang_chs))
                "CHT" -> add(stringResource(R.string.launch_options_lang_cht))
            }
            add(selectedExe.arch.label)
            add(Formats.bytes(selectedExe.sizeBytes))
            if (otherCount > 0) {
                add(pluralStringResource(R.plurals.import_other_exes_count, otherCount, otherCount))
            }
        }

    // One controller stop per row: A adds (or opens), X opens the row menu. Touch keeps the
    // row's own buttons, which are therefore not separate focus stops.
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .quickActionTarget { if (addedGameId == null) rowMenuOpen = true }
            .keyActivatable(MaterialTheme.shapes.small, enabled = addedGameId != null || (enabled && !busy)) {
                if (addedGameId != null) onOpenGame(addedGameId) else onAdd()
            }.padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconTile(
            Icons.Outlined.SportsEsports,
            tint = if (addedGameId != null) colors.ok else colors.accent,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                group.title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                friendlyFolder,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (addedGameId == null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (group.exes.size > 1) {
                        Box {
                            val chipShape = MaterialTheme.shapes.small
                            Row(
                                modifier =
                                Modifier
                                    .clip(chipShape)
                                    .background(colors.surfaceRaised)
                                    .border(1.dp, colors.hairline, chipShape)
                                    .focusProperties { canFocus = false }
                                    .focusableClick(chipShape) { exeMenuOpen = true }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    selectedExe.relativePath,
                                    style = Amphora.type.monoSmall,
                                    color = colors.text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Icon(
                                    Icons.Outlined.KeyboardArrowDown,
                                    contentDescription = stringResource(R.string.import_pick_exe),
                                    tint = colors.textMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            AmphoraMenu(expanded = exeMenuOpen, onDismiss = { exeMenuOpen = false }) {
                                group.exes.forEach { candidate ->
                                    val isCurrent = candidate.canonicalPath == selectedExe.canonicalPath
                                    val note =
                                        buildList {
                                            when (candidate.languageTag) {
                                                "CHS" -> add(stringResource(R.string.launch_options_lang_chs))
                                                "CHT" -> add(stringResource(R.string.launch_options_lang_cht))
                                            }
                                            if (candidate.isRecommended) {
                                                add(stringResource(R.string.browse_tag_recommended))
                                            }
                                            if (candidate.role == ExeRole.Utility) {
                                                add(stringResource(R.string.browse_tag_utility))
                                            }
                                        }.joinToString(" · ")
                                    val label =
                                        if (note.isNotEmpty()) {
                                            "${candidate.relativePath}  ($note)"
                                        } else {
                                            candidate.relativePath
                                        }
                                    AmphoraMenuItem(
                                        text = label,
                                        onClick = {
                                            exeMenuOpen = false
                                            onSelectExe(candidate)
                                        },
                                        icon = if (isCurrent) Icons.Outlined.Check else null,
                                    )
                                }
                            }
                        }
                        Text(
                            metaParts.joinToString(" · "),
                            style = Amphora.type.monoSmall,
                            color = colors.textFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Text(
                            (listOf(selectedExe.relativePath) + metaParts).joinToString(" · "),
                            style = Amphora.type.monoSmall,
                            color = colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        if (addedGameId != null) {
            Tag(stringResource(R.string.dir_in_library), tone = Tone.Ok)
            AmphoraButton(
                stringResource(R.string.btn_open),
                onClick = { onOpenGame(addedGameId) },
                modifier = Modifier.focusProperties { canFocus = false },
                kind = ButtonKind.Ghost,
                size = ButtonSize.Compact,
                icon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            )
        } else {
            if (busy) {
                CircularProgressIndicator(Modifier.size(20.dp), color = colors.accent, strokeWidth = 2.dp)
            } else {
                AmphoraButton(
                    stringResource(R.string.btn_add),
                    onClick = onAdd,
                    modifier = Modifier.focusProperties { canFocus = false },
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.Add,
                    enabled = enabled,
                )
            }
            Box {
                IconAction(
                    Icons.Outlined.MoreHoriz,
                    stringResource(R.string.library_more_actions, group.title),
                    onClick = { rowMenuOpen = true },
                    modifier = Modifier.focusProperties { canFocus = false },
                )
                AmphoraMenu(expanded = rowMenuOpen, onDismiss = { rowMenuOpen = false }) {
                    if (group.exes.size > 1) {
                        AmphoraMenuItem(
                            stringResource(R.string.import_pick_exe),
                            onClick = {
                                rowMenuOpen = false
                                exeMenuOpen = true
                            },
                            icon = Icons.Outlined.KeyboardArrowDown,
                        )
                        AmphoraMenuDivider()
                    }
                    AmphoraMenuItem(
                        stringResource(R.string.import_action_hide_game),
                        onClick = {
                            rowMenuOpen = false
                            onHide()
                        },
                        icon = Icons.Outlined.VisibilityOff,
                    )
                    AmphoraMenuItem(
                        stringResource(R.string.import_action_exclude_folder),
                        onClick = {
                            rowMenuOpen = false
                            onExcludeFolder()
                        },
                        icon = Icons.Outlined.Block,
                    )
                    AmphoraMenuDivider()
                    AmphoraMenuItem(
                        stringResource(R.string.import_action_browse_folder),
                        onClick = {
                            rowMenuOpen = false
                            onBrowseFolder()
                        },
                        icon = Icons.Outlined.FolderOpen,
                    )
                }
            }
        }
    }
}

@Composable
private fun OtherExeRow(
    exe: DiscoveredExe,
    friendlyFolder: String,
    addedGameId: String?,
    busy: Boolean,
    enabled: Boolean,
    onAdd: () -> Unit,
    onOpenGame: (String) -> Unit,
    onHide: () -> Unit,
) {
    val colors = Amphora.colors
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .quickActionTarget { if (addedGameId == null) menuOpen = true }
            .keyActivatable(MaterialTheme.shapes.small, enabled = addedGameId != null || (enabled && !busy)) {
                if (addedGameId != null) onOpenGame(addedGameId) else onAdd()
            }.padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                exe.name,
                style = Amphora.type.mono,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "$friendlyFolder · ${exe.arch.label} · ${Formats.bytes(exe.sizeBytes)}",
                style = Amphora.type.monoSmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val noFocus = Modifier.focusProperties { canFocus = false }
        if (addedGameId != null) {
            AmphoraButton(
                stringResource(R.string.btn_open),
                onClick = { onOpenGame(addedGameId) },
                modifier = noFocus,
                kind = ButtonKind.Ghost,
                size = ButtonSize.Compact,
            )
        } else {
            AmphoraButton(
                stringResource(R.string.btn_add),
                onClick = onAdd,
                modifier = noFocus,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.Add,
                enabled = enabled && !busy,
            )
            Box {
                IconAction(
                    Icons.Outlined.VisibilityOff,
                    stringResource(R.string.game_action_hide),
                    onClick = onHide,
                    modifier = noFocus,
                )
                AmphoraMenu(expanded = menuOpen, onDismiss = { menuOpen = false }) {
                    AmphoraMenuItem(
                        stringResource(R.string.game_action_hide),
                        onClick = {
                            menuOpen = false
                            onHide()
                        },
                        icon = Icons.Outlined.VisibilityOff,
                    )
                }
            }
        }
    }
}

@Composable
private fun PinnedFolderRow(
    friendlyPath: String,
    stats: FolderScanStat?,
    onBrowse: () -> Unit,
    onUnpin: () -> Unit,
    onExclude: () -> Unit,
) {
    val colors = Amphora.colors
    var menuOpen by remember { mutableStateOf(false) }
    val detail =
        buildList {
            val g = stats?.gameCount ?: 0
            val o = stats?.otherCount ?: 0
            if (g > 0) add(pluralStringResource(R.plurals.import_folder_games_count, g, g))
            if (o > 0) add(pluralStringResource(R.plurals.import_folder_others_count, o, o))
            add(stringResource(R.string.import_folder_supplemental_tag))
        }.joinToString(" · ")

    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .quickActionTarget { menuOpen = true }
            .keyActivatable(MaterialTheme.shapes.small, onActivate = onBrowse)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconTile(Icons.Outlined.Folder, tint = colors.accent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                friendlyPath,
                style = MaterialTheme.typography.titleSmall,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(4.dp))
        AmphoraButton(
            stringResource(R.string.import_btn_browse),
            onClick = onBrowse,
            modifier = Modifier.focusProperties { canFocus = false },
            kind = ButtonKind.Secondary,
            size = ButtonSize.Compact,
        )
        Box {
            IconAction(
                Icons.Outlined.MoreHoriz,
                stringResource(R.string.import_more_actions),
                onClick = { menuOpen = true },
                modifier = Modifier.focusProperties { canFocus = false },
            )
            AmphoraMenu(expanded = menuOpen, onDismiss = { menuOpen = false }) {
                AmphoraMenuItem(
                    stringResource(R.string.import_action_unpin_folder),
                    onClick = {
                        menuOpen = false
                        onUnpin()
                    },
                    icon = Icons.Outlined.FolderOpen,
                )
                AmphoraMenuItem(
                    stringResource(R.string.import_action_exclude_folder),
                    onClick = {
                        menuOpen = false
                        onExclude()
                    },
                    icon = Icons.Outlined.Block,
                )
            }
        }
    }
}
