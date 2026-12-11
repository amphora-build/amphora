package build.amphora.discovery

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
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
import build.amphora.nav.HiddenTab
import build.amphora.sdk.library.AddResult
import build.amphora.shell.Screen
import build.amphora.shell.quickActionTarget
import build.amphora.shell.rememberNow
import build.amphora.system.StorageAccess
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraMenu
import build.amphora.ui.components.AmphoraMenuDivider
import build.amphora.ui.components.AmphoraMenuItem
import build.amphora.ui.components.AmphoraSideSheet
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
import build.amphora.ui.components.SectionHeader
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.components.focusableClick
import build.amphora.ui.components.keyActivatable
import build.amphora.ui.components.panelSlice
import build.amphora.ui.components.verticalScrollEdgeFade
import build.amphora.ui.format.Formats
import build.amphora.ui.format.formatAgo
import build.amphora.ui.theme.Amphora
import java.io.File
import kotlinx.coroutines.launch

private data class AddedSessionItem(val group: DiscoveredGroup, val gameId: String)

/**
 * Local game import: one list of discoveries (instant MediaStore index + pinned-folder
 * supplemental scan, grouped by game root, with an inline primary-exe switcher and collapsed
 * "Other programs"). The scan-scope bar states where discovery looks; [ScanFoldersSheet] edits it.
 */
@Composable
fun ImportScreen(
    onBack: () -> Unit,
    onOpenGame: (String) -> Unit,
    onBrowse: (initialDir: String?, pickFolder: Boolean) -> Unit,
    onOpenHidden: (HiddenTab) -> Unit,
) {
    val graph = LocalAppGraph.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snapshot by graph.discovery.snapshot.collectAsStateWithLifecycle()
    val config by graph.discovery.config.collectAsStateWithLifecycle()
    val now by rememberNow(periodMillis = 30_000)
    val colors = Amphora.colors

    // Saveable: picking a folder navigates away, and the sheet should be there on return.
    var scanSheetOpen by rememberSaveable { mutableStateOf(false) }
    var hasStorageAccess by remember { mutableStateOf(StorageAccess.granted()) }
    var addingKey by remember { mutableStateOf<String?>(null) }
    var addingAll by remember { mutableStateOf(false) }
    var othersExpanded by rememberSaveable { mutableStateOf(false) }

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

    LaunchedEffect(snapshot.hasScanned, snapshot.games.size) {
        if (snapshot.hasScanned) {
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

    val wholeDevice = config.scanWholeDevice && hasStorageAccess
    val pinnedCount = config.pinnedFolders.size
    val scopeText =
        when {
            wholeDevice && pinnedCount == 0 -> stringResource(R.string.import_scope_whole_device)
            wholeDevice -> pluralStringResource(R.plurals.import_scope_device_and_folders, pinnedCount, pinnedCount)
            pinnedCount == 0 -> stringResource(R.string.import_scope_none)
            else -> pluralStringResource(R.plurals.import_scope_folders_only, pinnedCount, pinnedCount)
        }
    val scopeLine = if (snapshot.scannedAt > 0L) "$scopeText · ${formatAgo(snapshot.scannedAt, now)}" else scopeText
    val confidentPending = pendingGames.count { it.isConfidentGame }
    val hiddenDiscoveries = config.hiddenDiscoveryCount

    Box(Modifier.fillMaxSize()) {
        Screen(
            title = stringResource(R.string.add_game_title),
            onBack = onBack,
            // Rows are separate lazy items drawn as panel slices; sections space themselves.
            itemSpacing = 0.dp,
            actions = {
                if (confidentPending >= 2) {
                    AmphoraButton(
                        stringResource(R.string.import_btn_add_all, confidentPending),
                        onClick = ::addAllConfident,
                        kind = ButtonKind.Primary,
                        size = ButtonSize.Compact,
                        icon = Icons.Outlined.Add,
                        enabled = !addingAll && addingKey == null,
                    )
                }
                // A phone header cannot fit two labelled buttons beside the title: browse folds to its icon.
                if (Amphora.compact && confidentPending >= 2) {
                    IconAction(
                        Icons.Outlined.FolderOpen,
                        stringResource(R.string.import_btn_browse_files),
                        onClick = { onBrowse(null, false) },
                    )
                } else {
                    AmphoraButton(
                        stringResource(R.string.import_btn_browse_files),
                        onClick = { onBrowse(null, false) },
                        kind = ButtonKind.Secondary,
                        size = ButtonSize.Compact,
                        icon = Icons.Outlined.FolderOpen,
                    )
                }
                IconAction(
                    Icons.Outlined.Refresh,
                    stringResource(R.string.btn_refresh),
                    onClick = { graph.discovery.refresh() },
                    enabled = !snapshot.scanning,
                )
            },
        ) { layout ->
            sectionGap("gap-header")
            item(key = "import-scope") {
                ScanScopeBar(text = scopeLine, onManage = { scanSheetOpen = true })
            }
            if (snapshot.scanning) {
                item(key = "import-progress") {
                    ProgressTrack(null, ticks = false, height = 3.dp, modifier = Modifier.padding(top = 8.dp))
                }
            }
            sectionGap("gap-scope")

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
                        },
                    )
                }
                sectionGap("gap-permission")
            }

            if (displayGameRows.isEmpty() && !snapshot.scanning) {
                item(key = "discover-empty") {
                    Panel(Modifier.fillMaxWidth()) {
                        EmptyState(
                            icon = Icons.Outlined.SportsEsports,
                            title = stringResource(R.string.import_empty_title),
                            detail = stringResource(R.string.import_empty_detail),
                            action = {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    AmphoraButton(
                                        stringResource(R.string.import_btn_browse_files),
                                        onClick = { onBrowse(null, false) },
                                        kind = ButtonKind.Primary,
                                        icon = Icons.Outlined.FolderOpen,
                                    )
                                    AmphoraButton(
                                        stringResource(R.string.import_btn_scan_folders),
                                        onClick = { scanSheetOpen = true },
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
                            wide = layout.wide,
                            onSelectExe = { exe -> selectedExeByRoot[group.rootCanonicalPath] = exe.canonicalPath },
                            onAdd = { addOne(group, chosenExe) },
                            onOpenGame = onOpenGame,
                            onHide = { hide(group) },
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

            if (hiddenDiscoveries > 0) {
                item(key = "import-hidden-footer") {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        AmphoraButton(
                            pluralStringResource(R.plurals.import_hidden_footer, hiddenDiscoveries, hiddenDiscoveries),
                            onClick = { onOpenHidden(HiddenTab.Discoveries) },
                            kind = ButtonKind.Ghost,
                            size = ButtonSize.Compact,
                            icon = Icons.Outlined.VisibilityOff,
                        )
                    }
                }
            }
            item(key = "import-toast-clearance") {
                Spacer(Modifier.height(44.dp))
            }
        }

        ScanFoldersSheet(
            visible = scanSheetOpen,
            onDismiss = { scanSheetOpen = false },
            wholeDeviceOn = wholeDevice,
            hasStorageAccess = hasStorageAccess,
            pinnedFolders = config.pinnedFolders,
            excludedFolders = config.excludedFolders,
            folderStats = snapshot.folderStats,
            now = now,
            friendlyPath = { graph.discovery.friendlyPath(it, storageRoots) },
            onSetWholeDevice = { graph.discovery.setScanWholeDevice(it) },
            onBrowse = { onBrowse(it, false) },
            onUnpin = { graph.discovery.unpinFolder(it) },
            onExclude = ::exclude,
            onAddFolder = { onBrowse(null, true) },
            onRestoreFolder = { path ->
                graph.discovery.restoreFolder(path)
                graph.messages.show(
                    graph.string(R.string.msg_hidden_folder_restored, File(path).name),
                    Message.Tone.Ok,
                )
            },
            onRestoreAll = {
                graph.discovery.restoreAllFolders()
                graph.messages.show(graph.string(R.string.msg_hidden_folders_restored_all), Message.Tone.Ok)
            },
        )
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
    wide: Boolean,
    onSelectExe: (DiscoveredExe) -> Unit,
    onAdd: () -> Unit,
    onOpenGame: (String) -> Unit,
    onHide: () -> Unit,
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

    val exeSummary: @Composable (Modifier) -> Unit = { modifier ->
        ExeSummary(
            group = group,
            selectedExe = selectedExe,
            meta = metaParts.joinToString(" · "),
            stacked = wide,
            menuOpen = exeMenuOpen,
            onMenuOpen = { exeMenuOpen = it },
            onSelectExe = onSelectExe,
            modifier = modifier,
        )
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
        Column(Modifier.weight(if (wide) 1.15f else 1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
            // Phones stack the executable under the title; wide rows give it its own middle column.
            if (addedGameId == null && !wide) exeSummary(Modifier)
        }
        // Wide rows keep the middle column even once added, so the trailing controls never jump.
        if (wide) {
            Box(Modifier.weight(1f)) { if (addedGameId == null) exeSummary(Modifier) }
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

/** The executable a discovered game will launch: a picker chip when there is a choice, plus its facts. */
@Composable
private fun ExeSummary(
    group: DiscoveredGroup,
    selectedExe: DiscoveredExe,
    meta: String,
    stacked: Boolean,
    menuOpen: Boolean,
    onMenuOpen: (Boolean) -> Unit,
    onSelectExe: (DiscoveredExe) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    if (group.exes.size <= 1) {
        if (stacked) {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    selectedExe.relativePath,
                    style = Amphora.type.monoSmall,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    meta,
                    style = Amphora.type.monoSmall,
                    color = colors.textFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Text(
                "${selectedExe.relativePath} · $meta",
                modifier = modifier,
                style = Amphora.type.monoSmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        return
    }
    val chip: @Composable () -> Unit = {
        Box {
            val chipShape = MaterialTheme.shapes.small
            Row(
                modifier =
                Modifier
                    .clip(chipShape)
                    .background(colors.surfaceRaised)
                    .border(1.dp, colors.hairline, chipShape)
                    .focusProperties { canFocus = false }
                    .focusableClick(chipShape) { onMenuOpen(true) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    selectedExe.relativePath,
                    modifier = Modifier.weight(1f, fill = false),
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
            AmphoraMenu(expanded = menuOpen, onDismiss = { onMenuOpen(false) }) {
                group.exes.forEach { candidate ->
                    val isCurrent = candidate.canonicalPath == selectedExe.canonicalPath
                    val note =
                        buildList {
                            when (candidate.languageTag) {
                                "CHS" -> add(stringResource(R.string.launch_options_lang_chs))
                                "CHT" -> add(stringResource(R.string.launch_options_lang_cht))
                            }
                            if (candidate.isRecommended) add(stringResource(R.string.browse_tag_recommended))
                            if (candidate.role == ExeRole.Utility) add(stringResource(R.string.browse_tag_utility))
                        }.joinToString(" · ")
                    AmphoraMenuItem(
                        text = if (note.isNotEmpty()) "${candidate.relativePath}  ($note)" else candidate.relativePath,
                        onClick = {
                            onMenuOpen(false)
                            onSelectExe(candidate)
                        },
                        icon = if (isCurrent) Icons.Outlined.Check else null,
                    )
                }
            }
        }
    }
    val metaText: @Composable () -> Unit = {
        Text(
            meta,
            style = Amphora.type.monoSmall,
            color = colors.textFaint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (stacked) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            chip()
            metaText()
        }
    } else {
        Row(
            modifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            chip()
            metaText()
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
    canExclude: Boolean,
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
                // Excluding only means something while whole-device indexing would still find it.
                if (canExclude) {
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
}

/** One line stating what discovery reads, with the way into [ScanFoldersSheet]. */
@Composable
private fun ScanScopeBar(text: String, onManage: () -> Unit) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.medium
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface.copy(alpha = 0.72f))
            .border(1.dp, colors.hairline, shape)
            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Outlined.Folder, contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(18.dp))
        Text(
            text,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        AmphoraButton(
            stringResource(R.string.import_btn_scan_folders),
            onClick = onManage,
            kind = ButtonKind.Secondary,
            size = ButtonSize.Compact,
        )
    }
}

/**
 * Everything that decides where discovery looks: whole-device indexing, pinned folders, and
 * folders the user stopped scanning. Hidden discoveries live in the hidden center, not here.
 */
@Composable
private fun ScanFoldersSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    wholeDeviceOn: Boolean,
    hasStorageAccess: Boolean,
    pinnedFolders: List<String>,
    excludedFolders: List<ExcludedFolderEntry>,
    folderStats: Map<String, FolderScanStat>,
    now: Long,
    friendlyPath: (String) -> String,
    onSetWholeDevice: (Boolean) -> Unit,
    onBrowse: (String) -> Unit,
    onUnpin: (String) -> Unit,
    onExclude: (String) -> Unit,
    onAddFolder: () -> Unit,
    onRestoreFolder: (String) -> Unit,
    onRestoreAll: () -> Unit,
) {
    AmphoraSideSheet(visible = visible, onDismiss = onDismiss, width = if (Amphora.compact) null else 440.dp) {
        val colors = Amphora.colors
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    stringResource(R.string.import_btn_scan_folders),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.text,
                )
                Text(
                    stringResource(R.string.import_folders_reassurance),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
            }
            IconAction(Icons.Outlined.Close, stringResource(R.string.btn_close), onClick = onDismiss)
        }
        Spacer(Modifier.height(12.dp))
        Hairline()
        Spacer(Modifier.height(12.dp))

        val scroll = rememberScrollState()
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScrollEdgeFade(scroll)
                .verticalScroll(scroll)
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(4.dp)) {
                // The row is the single focus/click target; the switch only mirrors the state.
                ListRow(
                    title = stringResource(R.string.import_whole_device_title),
                    detail = stringResource(R.string.import_whole_device_detail),
                    leading = { IconTile(Icons.Outlined.PhoneAndroid, tint = colors.accent) },
                    trailing = {
                        AmphoraSwitch(
                            checked = wholeDeviceOn,
                            onCheckedChange = null,
                            enabled = hasStorageAccess,
                            modifier = Modifier.focusProperties { canFocus = false },
                        )
                    },
                    onClick = if (hasStorageAccess) {
                        { onSetWholeDevice(!wholeDeviceOn) }
                    } else {
                        null
                    },
                )
            }

            SectionHeader(
                if (pinnedFolders.isNotEmpty()) {
                    "${stringResource(R.string.import_pinned_section)} · ${pinnedFolders.size}"
                } else {
                    stringResource(R.string.import_pinned_section)
                },
            )
            Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(4.dp)) {
                pinnedFolders.forEach { path ->
                    PinnedFolderRow(
                        friendlyPath = friendlyPath(path),
                        stats = folderStats[path],
                        canExclude = wholeDeviceOn,
                        onBrowse = { onBrowse(path) },
                        onUnpin = { onUnpin(path) },
                        onExclude = { onExclude(path) },
                    )
                    Hairline()
                }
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
                    onClick = onAddFolder,
                )
            }

            if (excludedFolders.isNotEmpty()) {
                SectionHeader(
                    "${stringResource(R.string.import_excluded_section)} · ${excludedFolders.size}",
                ) {
                    if (excludedFolders.size >= 2) {
                        AmphoraButton(
                            stringResource(R.string.import_btn_resume_all),
                            onClick = onRestoreAll,
                            kind = ButtonKind.Ghost,
                            size = ButtonSize.Compact,
                        )
                    }
                }
                Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(4.dp)) {
                    excludedFolders.forEachIndexed { index, entry ->
                        if (index > 0) Hairline()
                        ExcludedFolderRow(
                            entry = entry,
                            friendlyPath = friendlyPath(entry.path),
                            now = now,
                            onRestore = { onRestoreFolder(entry.path) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExcludedFolderRow(entry: ExcludedFolderEntry, friendlyPath: String, now: Long, onRestore: () -> Unit) {
    val colors = Amphora.colors
    val meta =
        buildList {
            add(stringResource(R.string.hidden_reason_excluded_folder))
            if (entry.excludedAt > 0L) add(formatAgo(entry.excludedAt, now))
        }.joinToString(" · ")
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .keyActivatable(MaterialTheme.shapes.small, onActivate = onRestore)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconTile(Icons.Outlined.FolderOff)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                friendlyPath,
                style = MaterialTheme.typography.titleSmall,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                meta,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        AmphoraButton(
            stringResource(R.string.import_btn_resume_scan),
            onClick = onRestore,
            modifier = Modifier.focusProperties { canFocus = false },
            kind = ButtonKind.Secondary,
            size = ButtonSize.Compact,
            icon = Icons.Outlined.Restore,
        )
    }
}
