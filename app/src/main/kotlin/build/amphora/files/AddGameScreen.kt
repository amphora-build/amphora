package build.amphora.files

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Adb
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SdCard
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import build.amphora.LocalAppGraph
import build.amphora.R
import build.amphora.game.ExeRole
import build.amphora.game.GameExeScanner
import build.amphora.sdk.engine.Component
import build.amphora.sdk.library.PeArch
import build.amphora.shell.FixedScreen
import build.amphora.shell.adbPath
import build.amphora.shell.rememberCopier
import build.amphora.shell.screenBottomInset
import build.amphora.system.StorageAccess
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.Callout
import build.amphora.ui.components.Chip
import build.amphora.ui.components.CodeWell
import build.amphora.ui.components.EmptyState
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.IconAction
import build.amphora.ui.components.IconTile
import build.amphora.ui.components.ListRow
import build.amphora.ui.components.Panel
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.components.focusableClick
import build.amphora.ui.components.panelSlice
import build.amphora.ui.components.verticalScrollEdgeFade
import build.amphora.ui.format.Formats
import build.amphora.ui.theme.Amphora
import build.amphora.ui.theme.MonoFamily
import java.io.File

/**
 * Single-level folder browser with two modes:
 * - Default (`pickFolder = false`): browse and add `.exe` files directly (no rename popup).
 * - Picker (`pickFolder = true`): choose a folder to pin in `ImportScreen`'s Folders tab.
 */
@Composable
fun AddGameScreen(
    onBack: () -> Unit,
    onAdded: (String) -> Unit,
    initialDir: String? = null,
    pickFolder: Boolean = false,
    onPickFolder: ((File) -> Unit)? = null,
) {
    val graph = LocalAppGraph.current
    val model =
        viewModel(key = "browse:${initialDir.orEmpty()}:$pickFolder") {
            AddGameViewModel(graph, initialDirPath = initialDir)
        }
    val dir by model.dir.collectAsStateWithLifecycle()
    val roots by model.roots.collectAsStateWithLifecycle()
    val browse by model.browse.collectAsStateWithLifecycle()
    val inLibrary by model.inLibrary.collectAsStateWithLifecycle()
    val adding by model.adding.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val canRunX86 = remember(graph) { Component.Fex in graph.sdk.recipe.components }

    val root = StorageRoot.of(roots, dir)
    val canGoUp = root != null && dir.path != root.dir.path
    BackHandler(enabled = canGoUp) { model.up() }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }

    // The list runs to the screen's bottom edge and fades under the gesture handle, never sliced above it.
    FixedScreen(
        title = stringResource(if (pickFolder) R.string.browse_pick_folder_title else R.string.browse_files_title),
        onBack = onBack,
        edgeToEdgeBottom = true,
        actions = {
            if (pickFolder && onPickFolder != null) {
                AmphoraButton(
                    stringResource(R.string.browse_btn_select_folder),
                    onClick = { onPickFolder(dir) },
                    kind = ButtonKind.Primary,
                    size = ButtonSize.Compact,
                    enabled = browse is Browse.Ready && root != null && dir.path != root.dir.path,
                )
            }
            IconAction(Icons.Outlined.Refresh, stringResource(R.string.btn_refresh), model::refresh)
        },
    ) {
        val rootChips: @Composable () -> Unit = {
            roots.forEach { option ->
                Chip(
                    label = option.label,
                    selected = option == root,
                    onClick = { model.open(option.dir) },
                    icon =
                    when (option.kind) {
                        StorageRoot.Kind.Internal -> Icons.Outlined.PhoneAndroid
                        StorageRoot.Kind.Removable -> Icons.Outlined.SdCard
                        StorageRoot.Kind.Sideload -> Icons.Outlined.Adb
                    },
                )
            }
        }
        // One location bar: where (storage root) and the path within it, side by side when there is room.
        val itemCount = (browse as? Browse.Ready)?.listing?.takeIf { it.dir == dir }?.let {
            it.folders.size +
                it.exes.size
        }
        val count = itemCount?.let { pluralStringResource(R.plurals.browse_item_count, it, it) }
        if (Amphora.compact) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) { rootChips() }
            Breadcrumb(crumbs(root, dir), onOpen = model::open, count = count)
        } else {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rootChips()
                Spacer(Modifier.width(4.dp))
                Breadcrumb(crumbs(root, dir), onOpen = model::open, count = count, modifier = Modifier.weight(1f))
            }
        }

        Box(Modifier.fillMaxWidth().weight(1f)) {
            when (val state = browse) {
                Browse.Loading -> ProgressTrack(null, ticks = false, height = 3.dp)
                is Browse.NeedsAccess ->
                    AccessPanel(
                        sideload = roots.firstOrNull { it.kind == StorageRoot.Kind.Sideload },
                        onGrant = { StorageAccess.request(context) },
                        onOpen = model::open,
                    )
                is Browse.Unreadable ->
                    Panel(Modifier.fillMaxWidth()) {
                        EmptyState(
                            Icons.Outlined.FolderOff,
                            stringResource(R.string.dir_unreadable),
                            detail = state.dir.path,
                        ) {
                            if (root != null) {
                                AmphoraButton(stringResource(R.string.dir_back_to, root.label), {
                                    model.open(root.dir)
                                })
                            }
                        }
                    }
                is Browse.Ready ->
                    Entries(
                        state = state,
                        stale = state.listing.dir != dir,
                        parent = if (canGoUp) dir.parentFile else null,
                        parentLabel = dir.parentFile?.let { up -> root?.takeIf { it.dir == up }?.label },
                        inLibrary = inLibrary,
                        adding = adding,
                        canRunX86 = canRunX86,
                        pickFolder = pickFolder,
                        onOpen = model::open,
                        onAdd = { exe -> model.add(exe, onOpenGame = onAdded) },
                        onShow = onAdded,
                    )
            }
        }
    }
}

/**
 * "Internal Storage / Games / Foo · 12 items": a path readout, not an input (so no sunken well);
 * every segment but the last is a shortcut back up. At a storage root, where the chip already
 * names the place, it shows the real mount path instead.
 */
@Composable
private fun Breadcrumb(crumbs: List<Crumb>, onOpen: (File) -> Unit, count: String?, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    val scroll = rememberScrollState()
    // Keep the deepest segment in view as the path grows.
    LaunchedEffect(scroll) { snapshotFlow { scroll.maxValue }.collect { scroll.animateScrollTo(it) } }
    val shape = MaterialTheme.shapes.small
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 36.dp)
            .clip(shape)
            .border(1.dp, colors.hairline, shape)
            .padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.weight(1f).horizontalScroll(scroll),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (crumbs.size == 1) {
                Text(
                    crumbs.single().dir.path,
                    style = Amphora.type.mono,
                    color = colors.textMuted,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            } else {
                CrumbTrail(crumbs, onOpen)
            }
        }
        if (count != null) {
            Text(count, style = Amphora.type.monoSmall, color = colors.textFaint, maxLines = 1)
        }
    }
}

@Composable
private fun CrumbTrail(crumbs: List<Crumb>, onOpen: (File) -> Unit) {
    val colors = Amphora.colors
    crumbs.forEachIndexed { index, crumb ->
        val last = index == crumbs.lastIndex
        val crumbModifier =
            Modifier
                .focusableClick(MaterialTheme.shapes.extraSmall, enabled = !last) { onOpen(crumb.dir) }
                .padding(horizontal = 4.dp, vertical = 3.dp)
        if (index > 0) Text("/", style = Amphora.type.mono, color = colors.textFaint)
        if (index == 0 && crumbs.size > 1) {
            Icon(
                Icons.Outlined.FolderOpen,
                contentDescription = crumb.label,
                tint = colors.textMuted,
                modifier = crumbModifier.size(18.dp),
            )
        } else {
            Text(
                crumb.label,
                style = Amphora.type.mono,
                color = if (last) colors.text else colors.textMuted,
                maxLines = 1,
                modifier = crumbModifier,
            )
        }
    }
}

@Composable
private fun Entries(
    state: Browse.Ready,
    stale: Boolean,
    parent: File?,
    parentLabel: String?,
    inLibrary: Map<String, String>,
    adding: File?,
    canRunX86: Boolean,
    pickFolder: Boolean,
    onOpen: (File) -> Unit,
    onAdd: (File) -> Unit,
    onShow: (String) -> Unit,
) {
    val listing = state.listing
    val colors = Amphora.colors
    val summary = footnote(listing)
    val hint = stringResource(if (pickFolder) R.string.browse_pick_folder_hint else R.string.add_game_subtitle)
    val recommendedExe =
        remember(listing.exes, state.archs) {
            val valid =
                listing.exes.filter { entry ->
                    state.archs[entry.file] != null &&
                        !GameExeScanner.isNoiseExe(entry.file.nameWithoutExtension) &&
                        GameExeScanner.classifyRole(entry.file.nameWithoutExtension) == ExeRole.Primary
                }
            if (listing.exes.size >= 2) {
                valid.maxWithOrNull(
                    compareBy<DirEntry> { GameExeScanner.detectLanguageTag(it.file.nameWithoutExtension) != null }
                        .thenBy { it.bytes },
                )?.file
            } else {
                null
            }
        }
    if (listing.isEmpty && parent == null) {
        Panel(Modifier.fillMaxWidth()) {
            EmptyState(Icons.Outlined.FolderOff, stringResource(R.string.dir_empty), detail = summary)
        }
        return
    }
    // A fresh scroll position per folder: opening a subfolder starts at its top.
    val listState = remember(listing.dir) { LazyListState() }
    val bottomInset = screenBottomInset()
    LazyColumn(
        Modifier.fillMaxSize().verticalScrollEdgeFade(listState, 14.dp, bottomFadeHeight = bottomInset + 24.dp),
        state = listState,
        contentPadding = PaddingValues(bottom = bottomInset + 20.dp),
    ) {
        val rows = (if (parent != null) 1 else 0) + listing.folders.size + listing.exes.size + 1
        var index = 0

        fun LazyListScope.slice(key: Any, content: @Composable () -> Unit) {
            val at = index++
            item(key = key) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .panelSlice(
                            first = at == 0,
                            last = at == rows - 1,
                            fill = colors.surface,
                            edge = colors.hairline,
                        )
                        .padding(horizontal = 6.dp)
                        .padding(top = if (at == 0) 6.dp else 0.dp, bottom = if (at == rows - 1) 6.dp else 0.dp),
                ) {
                    if (at > 0) Hairline()
                    content()
                }
            }
        }

        if (parent != null) {
            slice("..") {
                ListRow(
                    title = "..",
                    dense = true,
                    detail = stringResource(R.string.dir_parent, parentLabel ?: parent.name.ifEmpty { parent.path }),
                    detailMono = true,
                    leading = { IconTile(Icons.Outlined.ArrowUpward) },
                    onClick = { onOpen(parent) },
                )
            }
        }
        val renderFolders: () -> Unit = {
            listing.folders.forEach { folder ->
                slice(folder.file.path) {
                    ListRow(
                        title = folder.name,
                        dense = true,
                        leading = { IconTile(Icons.Outlined.Folder) },
                        trailing = {
                            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = colors.textFaint)
                        },
                        onClick = { onOpen(folder.file) },
                    )
                }
            }
        }
        val renderExes: () -> Unit = {
            listing.exes.forEach { exe ->
                slice(exe.file.path) {
                    val known = inLibrary[exe.file.path]
                    val inspected = exe.file in state.archs
                    val role = GameExeScanner.classifyRole(exe.file.nameWithoutExtension)
                    ExeRow(
                        exe = exe,
                        arch = state.archs[exe.file],
                        inspected = inspected,
                        known = known != null,
                        recommended = !pickFolder && recommendedExe == exe.file,
                        utility = !pickFolder && role == ExeRole.Utility,
                        pickFolder = pickFolder,
                        busy = adding == exe.file,
                        enabled = !pickFolder && adding == null,
                        canRunX86 = canRunX86,
                        onClick = { if (known != null) onShow(known) else onAdd(exe.file) },
                    )
                }
            }
        }
        if (pickFolder) {
            renderFolders()
            renderExes()
        } else {
            renderExes()
            renderFolders()
        }
        slice("footer") {
            Text(
                "$summary  ·  $hint",
                style = Amphora.type.monoSmall,
                color = colors.textFaint,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            )
        }
    }
    if (stale) ProgressTrack(null, ticks = false, height = 3.dp)
}

@Composable
private fun ExeRow(
    exe: DirEntry,
    arch: PeArch?,
    inspected: Boolean,
    known: Boolean,
    recommended: Boolean,
    utility: Boolean,
    pickFolder: Boolean,
    busy: Boolean,
    enabled: Boolean,
    canRunX86: Boolean,
    onClick: () -> Unit,
) {
    val colors = Amphora.colors
    val detail =
        when {
            busy -> stringResource(R.string.dir_hashing)
            !inspected -> Formats.bytes(exe.bytes)
            arch == null -> stringResource(R.string.dir_not_windows_exe, Formats.bytes(exe.bytes))
            recommended -> "${Formats.bytes(exe.bytes)} · ${stringResource(R.string.browse_tag_recommended)}"
            utility -> "${Formats.bytes(exe.bytes)} · ${stringResource(R.string.browse_tag_utility)}"
            else -> Formats.bytes(exe.bytes)
        }
    ListRow(
        title = exe.name,
        detail = detail,
        dense = true,
        detailMono = true,
        modifier = if (pickFolder) Modifier.alpha(0.42f) else Modifier,
        leading = { ExeTile(dim = pickFolder || (inspected && arch == null)) },
        trailing = {
            if (arch != null) {
                val blocked = !arch.native && !canRunX86
                Tag(
                    if (blocked) stringResource(R.string.dir_needs_fex, arch.label) else arch.label,
                    tone = when {
                        pickFolder -> Tone.Neutral
                        blocked -> Tone.Warn
                        arch.native -> Tone.Ok
                        else -> Tone.Info
                    },
                )
            }
            if (!pickFolder) {
                when {
                    busy -> CircularProgressIndicator(Modifier.size(18.dp), color = colors.accent, strokeWidth = 2.dp)
                    known -> Tag(stringResource(R.string.dir_in_library), tone = Tone.Ok)
                    else ->
                        Icon(
                            Icons.Outlined.Add,
                            stringResource(R.string.btn_add),
                            tint = if (enabled) colors.accent else colors.textFaint,
                        )
                }
            }
        },
        onClick = if (enabled && (arch != null || !inspected)) onClick else null,
    )
}

/** The leading tile of an executable: a mono "EXE" stamp instead of a generic file icon. */
@Composable
private fun ExeTile(dim: Boolean) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.small
    Box(
        Modifier
            .size(36.dp)
            .clip(shape)
            .background(if (dim) colors.surfaceRaised else colors.accentSoft)
            .border(1.dp, if (dim) colors.hairline else colors.accent.copy(alpha = 0.3f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "EXE",
            color = if (dim) colors.textFaint else colors.accent,
            fontFamily = MonoFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 10.sp,
            letterSpacing = 0.5.sp,
        )
    }
}

@Composable
private fun AccessPanel(sideload: StorageRoot?, onGrant: () -> Unit, onOpen: (File) -> Unit) {
    val colors = Amphora.colors
    Callout(
        stringResource(R.string.dir_access_title),
        tone = Tone.Warn,
        icon = Icons.Outlined.Key,
        detail = stringResource(R.string.dir_access_body),
        actions = {
            AmphoraButton(
                stringResource(R.string.btn_grant_access),
                onGrant,
                kind = ButtonKind.Primary,
                icon = Icons.Outlined.Key,
            )
            if (sideload != null) {
                AmphoraButton(
                    stringResource(R.string.dir_browse_sideload),
                    { onOpen(sideload.dir) },
                    kind = ButtonKind.Ghost,
                    icon = Icons.Outlined.Adb,
                )
            }
        },
    ) {
        if (sideload != null) {
            val copy = rememberCopier()
            val copyLabel = stringResource(R.string.adb_command_copy_label)
            val cmdLine = stringResource(R.string.dir_sideload_cmd, adbPath(sideload.dir))
            val rawCmd = cmdLine.removePrefix("$ ").trim()
            Text(
                stringResource(R.string.dir_sideload_hint),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
            )
            Spacer(Modifier.size(6.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CodeWell(listOf(cmdLine), modifier = Modifier.weight(1f))
                IconAction(
                    Icons.Outlined.ContentCopy,
                    stringResource(R.string.btn_copy),
                    { copy(copyLabel, rawCmd) },
                )
            }
        }
    }
}

@Composable
private fun footnote(listing: DirListing): String = buildList {
    add(pluralStringResource(R.plurals.dir_folders, listing.folders.size, listing.folders.size))
    add(pluralStringResource(R.plurals.dir_exes, listing.exes.size, listing.exes.size))
    if (listing.others > 0) add(pluralStringResource(R.plurals.dir_others, listing.others, listing.others))
    if (listing.hidden > 0) add(pluralStringResource(R.plurals.dir_hidden, listing.hidden, listing.hidden))
}.joinToString("  ·  ")
