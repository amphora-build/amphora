package build.amphora.game

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.amphora.LocalAppGraph
import build.amphora.Message
import build.amphora.R
import build.amphora.files.DirListing
import build.amphora.files.StorageRoots
import build.amphora.library.icon
import build.amphora.plugin.host.ManagedGameRecord
import build.amphora.plugin.host.StoredLaunchTarget
import build.amphora.sdk.library.BuiltinTool
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchExtras
import build.amphora.sdk.session.LaunchTarget
import build.amphora.shell.rememberLaunchGate
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraSideSheet
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.Chip
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.IconAction
import build.amphora.ui.components.IconTile
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.SectionLabel
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.components.focusableClick
import build.amphora.ui.format.Formats
import build.amphora.ui.theme.Amphora
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Formats display labels for plugin-declared launch targets, disambiguating duplicate names. */
internal fun formatLaunchTargetLabels(targets: List<StoredLaunchTarget>): List<String> {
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
            val detail = t.args.joinToString(" ").trim().ifEmpty { t.exeRelPath.substringAfterLast('/') }
            "$base ($detail)"
        }
    }
}

/**
 * Unified "Launch options" side sheet shared by local and plugin games, openable
 * from Game Detail, the Home Game Menu, and the quick-exit recovery banner.
 *
 * - Upper section switches the persistent primary executable (local games via
 *   [build.amphora.sdk.library.GameLibrary.setExecutable] with instant Undo toast;
 *   plugin games with multiple declared targets via `selectLaunchTarget`).
 * - Lower section launches secondary executables (e.g. `Config.exe`) one-shot
 *   inside the same Wine prefix via [LaunchExtras.executableOverride].
 * - Inline folder browser lets players pick any `.exe` deeper or one level up
 *   without leaving the sheet.
 */
@Composable
internal fun LaunchOptionsSheet(
    visible: Boolean,
    game: Game?,
    managed: ManagedGameRecord?,
    running: Boolean,
    canLaunch: Boolean,
    onDismiss: () -> Unit,
    onPrimaryChanged: () -> Unit = {},
) {
    var shownGame by remember { mutableStateOf(game) }
    var shownManaged by remember { mutableStateOf(managed) }
    if (visible && game != null) {
        shownGame = game
        shownManaged = managed
    }
    val compact = Amphora.compact
    AmphoraSideSheet(visible = visible, onDismiss = onDismiss, width = if (compact) null else 436.dp) {
        val current = shownGame ?: return@AmphoraSideSheet
        LaunchOptionsContent(
            game = current,
            managed = shownManaged,
            running = running,
            canLaunch = canLaunch,
            onDismiss = onDismiss,
            onPrimaryChanged = onPrimaryChanged,
        )
    }
}

@Composable
private fun LaunchOptionsContent(
    game: Game,
    managed: ManagedGameRecord?,
    running: Boolean,
    canLaunch: Boolean,
    onDismiss: () -> Unit,
    onPrimaryChanged: () -> Unit,
) {
    val graph = LocalAppGraph.current
    val colors = Amphora.colors
    val scope = rememberCoroutineScope()
    val gate = rememberLaunchGate()
    var browsingDir by remember(game.id) { mutableStateOf<File?>(null) }
    var busy by remember { mutableStateOf(false) }

    val candidates by produceState<List<ExeCandidate>?>(initialValue = null, game.id, game.exePath) {
        value = withContext(Dispatchers.IO) {
            GameExeScanner.scan(game, inspect = { file -> graph.sdk.library.inspect(file) })
        }
    }

    val switchLocalPrimary: (File) -> Unit = { targetFile ->
        if (!busy && !running) {
            busy = true
            val previousExe = File(game.exePath)
            val previousRoot = game.rootPath?.let(::File)
            scope.launch {
                val error = graph.sdk.library.setExecutable(game.id, targetFile)
                busy = false
                if (error != null) {
                    graph.messages.show(
                        graph.string(R.string.launch_options_msg_switch_failed, error),
                        Message.Tone.Error,
                    )
                } else {
                    GameExeScanner.invalidate(game.directory)
                    onPrimaryChanged()
                    onDismiss()
                    graph.messages.show(
                        text = graph.string(R.string.launch_options_msg_switched, targetFile.name),
                        tone = Message.Tone.Ok,
                        actionLabel = graph.string(R.string.btn_undo),
                        onAction = {
                            graph.scope.launch {
                                val undoErr = graph.sdk.library.setExecutable(game.id, previousExe, previousRoot)
                                if (undoErr == null) {
                                    GameExeScanner.invalidate(game.directory)
                                    onPrimaryChanged()
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    val runOneShot: (File) -> Unit = { targetFile ->
        if (canLaunch && !running) {
            val exeFile = runCatching { targetFile.canonicalFile }.getOrElse { targetFile.absoluteFile }
            val workDir = exeFile.parentFile
            onDismiss()
            // Config tools and external patches/installers outside the game folder are auxiliary:
            // no play time, no cloud sync, no "wrong exe?" offers.
            val gameDirCanon = runCatching { game.directory.canonicalPath }.getOrElse { game.directory.absolutePath }
            val insideGameDir =
                exeFile.path == gameDirCanon || exeFile.path.startsWith("$gameDirCanon${File.separator}")
            val auxiliary =
                !insideGameDir || GameExeScanner.classifyRole(exeFile.nameWithoutExtension) == ExeRole.Utility
            gate.request(
                target = LaunchTarget.Play(game),
                extras = LaunchExtras(
                    executableOverride = exeFile,
                    workingDirOverride = workDir,
                    auxiliary = auxiliary,
                ),
            )
        }
    }

    val runPrefixTool: (BuiltinTool) -> Unit = { tool ->
        if (canLaunch && !running) {
            onDismiss()
            gate.request(target = LaunchTarget.Tool(tool, game), accentMorph = false)
        }
    }

    val switchPluginTarget: (Int, String) -> Unit = { index, label ->
        if (!busy && !running) {
            busy = true
            scope.launch {
                graph.plugins.selectLaunchTarget(game.id, index)
                busy = false
                onPrimaryChanged()
                onDismiss()
                graph.messages.show(
                    graph.string(R.string.launch_options_msg_target_switched, label),
                    Message.Tone.Ok,
                )
            }
        }
    }

    // Back leaves folder browsing first; only then does it close the sheet.
    BackHandler(enabled = browsingDir != null) { browsingDir = null }
    // Each view (options / folder) starts with focus on its first row, so a controller never
    // lands outside the sheet after the switch removed the focused element.
    val contentFocus = remember { FocusRequester() }
    LaunchedEffect(browsingDir) {
        withFrameNanos {}
        runCatching { contentFocus.requestFocus() }
    }

    val context = LocalContext.current
    val rootGameLabel = stringResource(R.string.launch_options_root_game)
    val rootDriveCLabel = stringResource(R.string.launch_options_root_drive_c)
    val prefixDriveC = remember(graph.sdk.dataDir, game.prefixId) {
        File(graph.sdk.dataDir, "prefixes/${game.prefixId}/drive_c")
    }
    val quickRoots = remember(context, game.directory, prefixDriveC, rootGameLabel, rootDriveCLabel) {
        buildList {
            add(rootGameLabel to game.directory)
            if (prefixDriveC.isDirectory && prefixDriveC.canRead()) {
                add(rootDriveCLabel to prefixDriveC)
            }
            StorageRoots.list(context, graph.sdk.sideloadDir).forEach { root ->
                if (root.dir.canRead()) add(root.label to root.dir)
            }
        }.distinctBy { (_, dir) -> runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath } }
    }

    val currentBrowse = browsingDir
    if (currentBrowse != null) {
        FolderBrowseContent(
            dir = currentBrowse,
            quickRoots = quickRoots,
            currentExePath = game.exePath,
            allowSetPrimary = managed == null && !running && !busy,
            canLaunch = canLaunch && !running,
            onBack = { browsingDir = null },
            onNavigate = { browsingDir = it },
            onSetPrimary = switchLocalPrimary,
            onRunOnce = runOneShot,
            onDismiss = onDismiss,
            modifier = Modifier.focusRequester(contentFocus).focusGroup(),
        )
        return
    }

    Column(
        Modifier
            .fillMaxWidth()
            .focusRequester(contentFocus)
            .focusGroup()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            IconTile(Icons.Outlined.SwapHoriz, tint = colors.accent)
            Column(Modifier.weight(1f)) {
                SectionLabel(stringResource(R.string.launch_options_title))
                Text(
                    game.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // Touch-only: B already closes, so the controller's first stop is the first option.
            IconAction(
                Icons.Outlined.Close,
                stringResource(R.string.btn_close),
                onDismiss,
                modifier = Modifier.focusProperties { canFocus = false },
            )
        }

        Hairline()

        val items = candidates
        if (managed != null && managed.launchTargets.size > 1) {
            val targets = managed.launchTargets
            val activeIdx =
                managed.selectedLaunchIndex.takeIf { it in targets.indices }
                    ?: targets.indexOfFirst { it.primary }.takeIf { it >= 0 }
                    ?: 0
            val labels = remember(targets) { formatLaunchTargetLabels(targets) }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionLabel(stringResource(R.string.launch_options_primary_section))
                Text(
                    stringResource(R.string.launch_options_primary_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
                targets.forEachIndexed { idx, target ->
                    val selected = idx == activeIdx
                    CandidateRow(
                        title = labels[idx],
                        detail = target.exeRelPath,
                        selected = selected,
                        enabled = !running && !busy,
                        badge = if (selected) stringResource(R.string.launch_options_current_tag) else null,
                        onClick = { if (!selected) switchPluginTarget(idx, labels[idx]) },
                    )
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionLabel(stringResource(R.string.launch_options_primary_section))
                Text(
                    stringResource(R.string.launch_options_primary_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
                if (items == null) {
                    Text(
                        stringResource(R.string.launch_options_scanning),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                    )
                    ProgressTrack(null, ticks = false, height = 4.dp)
                } else {
                    val primaryList = items.filter { it.isCurrent || it.role == ExeRole.Primary }
                    primaryList.forEach { candidate ->
                        val metaParts = buildList {
                            candidate.arch?.let { add(it.label) }
                            add(Formats.bytes(candidate.sizeBytes))
                            when (candidate.languageTag) {
                                "CHS" -> add(stringResource(R.string.launch_options_lang_chs))
                                "CHT" -> add(stringResource(R.string.launch_options_lang_cht))
                            }
                        }
                        CandidateRow(
                            title = candidate.relativePath,
                            detail = metaParts.joinToString(" · "),
                            selected = candidate.isCurrent,
                            enabled = managed == null && !running && !busy,
                            badge = if (candidate.isCurrent) {
                                stringResource(
                                    R.string.launch_options_current_tag,
                                )
                            } else {
                                null
                            },
                            onClick = {
                                if (!candidate.isCurrent &&
                                    managed == null
                                ) {
                                    switchLocalPrimary(candidate.file)
                                }
                            },
                            trailingAction =
                            if (!candidate.isCurrent) {
                                {
                                    AmphoraButton(
                                        stringResource(R.string.launch_options_btn_run),
                                        { runOneShot(candidate.file) },
                                        kind = ButtonKind.Secondary,
                                        size = ButtonSize.Compact,
                                        icon = Icons.Outlined.PlayArrow,
                                        enabled = canLaunch && !running,
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        }

        val oneShotCandidates =
            if (items == null) {
                emptyList()
            } else if (managed != null && managed.launchTargets.size > 1) {
                items.filter { !it.isCurrent }
            } else {
                items.filter { !it.isCurrent && it.role == ExeRole.Utility }
            }

        if (oneShotCandidates.isNotEmpty()) {
            Hairline()
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionLabel(stringResource(R.string.launch_options_oneshot_section))
                Text(
                    stringResource(R.string.launch_options_oneshot_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
                oneShotCandidates.forEach { candidate ->
                    val detail = listOfNotNull(
                        if (candidate.role ==
                            ExeRole.Utility
                        ) {
                            stringResource(R.string.launch_options_role_utility)
                        } else {
                            null
                        },
                        candidate.arch?.label,
                        Formats.bytes(candidate.sizeBytes),
                    ).joinToString(" · ")
                    OneShotRow(
                        title = candidate.relativePath,
                        detail = detail,
                        enabled = canLaunch && !running,
                        onRun = { runOneShot(candidate.file) },
                    )
                }
            }
        }

        Hairline()
        PrefixToolsSection(
            enabled = canLaunch && !running,
            onRunTool = runPrefixTool,
        )

        Hairline()
        AmphoraButton(
            stringResource(R.string.launch_options_browse_folder),
            onClick = { browsingDir = game.directory },
            kind = ButtonKind.Secondary,
            icon = Icons.Outlined.FolderOpen,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            stringResource(R.string.launch_options_preserve_note),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textFaint,
        )
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun CandidateRow(
    title: String,
    detail: String,
    selected: Boolean,
    enabled: Boolean,
    badge: String?,
    onClick: () -> Unit,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.medium
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) colors.accentSoft else colors.surfaceSunken)
            .border(1.dp, if (selected) colors.accent.copy(alpha = 0.55f) else colors.hairline, shape)
            .focusableClick(shape, enabled = enabled && !selected, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = if (selected) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (selected) colors.accent else colors.textFaint,
            modifier = Modifier.size(18.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    title,
                    style = Amphora.type.monoSmall,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (badge != null) {
                    Tag(badge, tone = Tone.Accent)
                }
            }
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailingAction?.invoke()
    }
}

@Composable
private fun OneShotRow(title: String, detail: String, enabled: Boolean, onRun: () -> Unit) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.medium
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceSunken)
            .border(1.dp, colors.hairline, shape)
            .focusableClick(shape, enabled = enabled, onClick = onRun)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.Terminal,
            contentDescription = null,
            tint = colors.textMuted,
            modifier = Modifier.size(18.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = Amphora.type.monoSmall,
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
        AmphoraButton(
            stringResource(R.string.launch_options_btn_run),
            onRun,
            kind = ButtonKind.Secondary,
            size = ButtonSize.Compact,
            icon = Icons.Outlined.PlayArrow,
            enabled = enabled,
        )
    }
}

private val PREFIX_TOOLS = listOf(
    BuiltinTool.Console,
    BuiltinTool.Winecfg,
    BuiltinTool.Regedit,
    BuiltinTool.Explorer,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrefixToolsSection(enabled: Boolean, onRunTool: (BuiltinTool) -> Unit) {
    val colors = Amphora.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel(stringResource(R.string.launch_options_tools_section))
        Text(
            stringResource(R.string.launch_options_tools_desc),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PREFIX_TOOLS.forEach { tool ->
                AmphoraButton(
                    text = stringResource(tool.titleRes),
                    onClick = { onRunTool(tool) },
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.Compact,
                    icon = tool.icon,
                    enabled = enabled,
                )
            }
        }
    }
}

@Composable
private fun FolderBrowseContent(
    dir: File,
    quickRoots: List<Pair<String, File>>,
    currentExePath: String,
    allowSetPrimary: Boolean,
    canLaunch: Boolean,
    onBack: () -> Unit,
    onNavigate: (File) -> Unit,
    onSetPrimary: (File) -> Unit,
    onRunOnce: (File) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    var listing by remember(dir) { mutableStateOf<DirListing?>(null) }
    var loading by remember(dir) { mutableStateOf(true) }
    LaunchedEffect(dir) {
        loading = true
        listing = withContext(Dispatchers.IO) { DirListing.read(dir) }
        loading = false
    }
    val parent = dir.parentFile
    val upDir = parent?.takeIf { it.canRead() }
    val dirCanon = remember(dir) { runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath } }
    val currentCanon = remember(currentExePath) {
        runCatching { File(currentExePath).canonicalPath }.getOrElse { currentExePath }
    }

    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Touch-only header actions: B goes back, and the first controller stop is a row.
            val touchOnly = Modifier.focusProperties { canFocus = false }
            IconAction(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.nav_back), onBack, touchOnly)
            Column(Modifier.weight(1f)) {
                SectionLabel(stringResource(R.string.launch_options_browse_title))
                Text(
                    dir.path,
                    style = Amphora.type.monoSmall,
                    color = colors.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconAction(Icons.Outlined.Close, stringResource(R.string.btn_close), onDismiss, touchOnly)
        }
        if (quickRoots.size > 1) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                quickRoots.forEach { (label, targetDir) ->
                    val targetCanon = runCatching { targetDir.canonicalPath }.getOrElse { targetDir.absolutePath }
                    Chip(
                        label = label,
                        selected = dirCanon == targetCanon,
                        onClick = { onNavigate(targetDir) },
                    )
                }
            }
        }
        Hairline()
        if (upDir != null) {
            val shape = MaterialTheme.shapes.medium
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(colors.surfaceSunken)
                    .focusableClick(shape) { onNavigate(upDir) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Outlined.ArrowUpward, null, tint = colors.textMuted, modifier = Modifier.size(18.dp))
                Text(
                    stringResource(R.string.launch_options_browse_up),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.text,
                )
            }
        }
        if (loading) {
            ProgressTrack(null, ticks = false, height = 4.dp)
        } else {
            val current = listing
            if (current == null || current.isEmpty) {
                Text(
                    stringResource(R.string.launch_options_browse_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                current.folders.forEach { folder ->
                    val shape = MaterialTheme.shapes.medium
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(colors.surfaceSunken)
                            .focusableClick(shape) { onNavigate(folder.file) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Outlined.Folder, null, tint = colors.accent, modifier = Modifier.size(18.dp))
                        Text(
                            folder.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                current.exes.forEach { exe ->
                    val canon = runCatching { exe.file.canonicalPath }.getOrElse { exe.file.absolutePath }
                    val isCurrent = canon == currentCanon
                    val shape = MaterialTheme.shapes.medium
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(if (isCurrent) colors.accentSoft else colors.surfaceSunken)
                            .border(
                                1.dp,
                                if (isCurrent) colors.accent.copy(alpha = 0.55f) else colors.hairline,
                                shape,
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                exe.name,
                                style = Amphora.type.monoSmall,
                                color = colors.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(Formats.bytes(exe.bytes), style = Amphora.type.monoSmall, color = colors.textFaint)
                            if (isCurrent) Tag(stringResource(R.string.launch_options_current_tag), tone = Tone.Accent)
                        }
                        if (!isCurrent) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (allowSetPrimary) {
                                    AmphoraButton(
                                        stringResource(R.string.launch_options_btn_set_primary),
                                        { onSetPrimary(exe.file) },
                                        kind = ButtonKind.Primary,
                                        size = ButtonSize.Compact,
                                    )
                                }
                                AmphoraButton(
                                    stringResource(R.string.launch_options_btn_run),
                                    { onRunOnce(exe.file) },
                                    kind = ButtonKind.Secondary,
                                    size = ButtonSize.Compact,
                                    icon = Icons.Outlined.PlayArrow,
                                    enabled = canLaunch,
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}
