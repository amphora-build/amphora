package build.amphora.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import build.amphora.LocalAppGraph
import build.amphora.Message
import build.amphora.R
import build.amphora.discovery.ExcludedFolderEntry
import build.amphora.discovery.HideReason
import build.amphora.files.StorageRoots
import build.amphora.sdk.library.Game
import build.amphora.shell.PageTabsShortcut
import build.amphora.shell.Screen
import build.amphora.shell.rememberNow
import build.amphora.shell.stepFrom
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.EmptyState
import build.amphora.ui.components.GameCover
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.IconTile
import build.amphora.ui.components.Panel
import build.amphora.ui.components.Segmented
import build.amphora.ui.components.focusableClick
import build.amphora.ui.components.keyActivatable
import build.amphora.ui.format.formatAgo
import build.amphora.ui.theme.Amphora
import java.io.File
import kotlinx.coroutines.launch

private enum class HiddenTab { Games, Exes, Folders }

/**
 * Single recovery center for everything hidden from Amphora:
 * hidden library games, hidden/removed executables, and excluded discovery folders.
 */
@Composable
fun HiddenGamesScreen(onBack: () -> Unit, onOpenGame: (String) -> Unit, initialTab: Int = 0) {
    val graph = LocalAppGraph.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allGames by graph.sdk.library.games.collectAsStateWithLifecycle()
    val managedGames by graph.plugins.managedGames.collectAsStateWithLifecycle()
    val plugins by graph.plugins.plugins.collectAsStateWithLifecycle()
    val discoveryConfig by graph.discovery.config.collectAsStateWithLifecycle()
    val now by rememberNow(periodMillis = 60_000)

    val pluginNames = remember(plugins) { plugins.associate { it.pluginId to it.displayName.ifBlank { it.pluginId } } }
    val storageRoots = remember(context) { StorageRoots.list(context, graph.sdk.sideloadDir) }
    val hiddenGames = remember(allGames) { allGames.orEmpty().filter { it.hidden } }
    // Hidden discoveries: whole game folders and loose executables, newest first.
    val hiddenExes =
        remember(discoveryConfig.hiddenRoots, discoveryConfig.hiddenExes) {
            (
                discoveryConfig.hiddenRoots.map {
                    HiddenDiscovery(it.path, it.displayName, it.reason, it.hiddenAt, isFolder = true)
                } +
                    discoveryConfig.hiddenExes.map {
                        HiddenDiscovery(it.path, it.displayName, it.reason, it.hiddenAt, isFolder = false)
                    }
                ).sortedByDescending { it.hiddenAt }
        }
    val excludedFolders = discoveryConfig.excludedFolders

    var tab by rememberSaveable {
        mutableStateOf(
            when (initialTab) {
                1 -> HiddenTab.Exes
                2 -> HiddenTab.Folders
                else -> HiddenTab.Games
            },
        )
    }
    var autoPicked by rememberSaveable { mutableStateOf(initialTab != 0) }
    PageTabsShortcut { delta -> tab = HiddenTab.entries.stepFrom(tab, delta) }
    LaunchedEffect(allGames, hiddenGames.size, hiddenExes.size, excludedFolders.size) {
        if (!autoPicked && allGames != null) {
            autoPicked = true
            if (hiddenGames.isEmpty()) {
                when {
                    hiddenExes.isNotEmpty() -> tab = HiddenTab.Exes
                    excludedFolders.isNotEmpty() -> tab = HiddenTab.Folders
                }
            }
        }
    }

    val activeCount =
        when (tab) {
            HiddenTab.Games -> hiddenGames.size
            HiddenTab.Exes -> hiddenExes.size
            HiddenTab.Folders -> excludedFolders.size
        }

    Screen(
        title = stringResource(R.string.hidden_title),
        subtitle = stringResource(R.string.hidden_subtitle),
        maxWidth = 880.dp,
        onBack = onBack,
        actions = {
            if (activeCount >= 2) {
                AmphoraButton(
                    stringResource(R.string.hidden_btn_restore_all),
                    onClick = {
                        when (tab) {
                            HiddenTab.Games ->
                                scope.launch {
                                    hiddenGames.forEach { graph.sdk.library.setHidden(it.id, false) }
                                    graph.messages.show(
                                        graph.string(R.string.msg_hidden_restored_all),
                                        Message.Tone.Ok,
                                    )
                                }
                            HiddenTab.Exes -> {
                                graph.discovery.restoreAllHidden()
                                graph.messages.show(
                                    graph.string(R.string.msg_hidden_exes_restored_all),
                                    Message.Tone.Ok,
                                )
                            }
                            HiddenTab.Folders -> {
                                graph.discovery.restoreAllFolders()
                                graph.messages.show(
                                    graph.string(R.string.msg_hidden_folders_restored_all),
                                    Message.Tone.Ok,
                                )
                            }
                        }
                    },
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.Restore,
                )
            }
        },
    ) {
        item(key = "hidden-tabs") {
            val gamesLabel =
                if (hiddenGames.isNotEmpty()) {
                    stringResource(R.string.hidden_tab_games_count, hiddenGames.size)
                } else {
                    stringResource(R.string.hidden_tab_games)
                }
            val exesLabel =
                if (hiddenExes.isNotEmpty()) {
                    stringResource(R.string.hidden_tab_exes_count, hiddenExes.size)
                } else {
                    stringResource(R.string.hidden_tab_exes)
                }
            val foldersLabel =
                if (excludedFolders.isNotEmpty()) {
                    stringResource(R.string.hidden_tab_folders_count, excludedFolders.size)
                } else {
                    stringResource(R.string.hidden_tab_folders)
                }
            Segmented(
                options = HiddenTab.entries,
                selected = tab,
                onSelect = { tab = it },
                label = { item ->
                    when (item) {
                        HiddenTab.Games -> gamesLabel
                        HiddenTab.Exes -> exesLabel
                        HiddenTab.Folders -> foldersLabel
                    }
                },
            )
        }

        when (tab) {
            HiddenTab.Games -> {
                if (hiddenGames.isEmpty()) {
                    item(key = "hidden-games-empty") {
                        Panel(Modifier.fillMaxWidth()) {
                            EmptyState(
                                icon = Icons.Outlined.VisibilityOff,
                                title = stringResource(R.string.hidden_empty_title),
                                detail = stringResource(R.string.hidden_empty_detail),
                            )
                        }
                    }
                } else {
                    item(key = "hidden-games-list") {
                        Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(6.dp)) {
                            hiddenGames.forEachIndexed { index, game ->
                                if (index > 0) Hairline()
                                val record = managedGames[game.id]
                                val sourceLabel = record?.let { pluginNames[it.pluginId] ?: it.pluginId }
                                val coverRef = record?.let { StoreCoverRef(it.pluginId, it.sourceGameId) }
                                HiddenGameRow(
                                    game = game,
                                    sourceLabel = sourceLabel,
                                    storeRef = coverRef,
                                    onOpen = { onOpenGame(game.id) },
                                    onRestore = {
                                        scope.launch {
                                            val error = graph.sdk.library.setHidden(game.id, false)
                                            graph.messages.show(
                                                error ?: graph.string(R.string.msg_game_unhidden, game.title),
                                                if (error == null) Message.Tone.Ok else Message.Tone.Warn,
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
            HiddenTab.Exes -> {
                if (hiddenExes.isEmpty()) {
                    item(key = "hidden-exes-empty") {
                        Panel(Modifier.fillMaxWidth()) {
                            EmptyState(
                                icon = Icons.Outlined.Description,
                                title = stringResource(R.string.hidden_exes_empty_title),
                                detail = stringResource(R.string.hidden_exes_empty_detail),
                            )
                        }
                    }
                } else {
                    item(key = "hidden-exes-list") {
                        Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(6.dp)) {
                            hiddenExes.forEachIndexed { index, entry ->
                                if (index > 0) Hairline()
                                val parent = if (entry.isFolder) entry.path else File(entry.path).parent.orEmpty()
                                val friendlyParent =
                                    if (parent.isNotEmpty()) {
                                        graph.discovery.friendlyPath(parent, storageRoots)
                                    } else {
                                        entry.path
                                    }
                                HiddenExeRow(
                                    entry = entry,
                                    friendlyParent = friendlyParent,
                                    now = now,
                                    onRestore = {
                                        if (entry.isFolder) {
                                            graph.discovery.restoreRoot(entry.path)
                                        } else {
                                            graph.discovery.restoreExe(entry.path)
                                        }
                                        graph.messages.show(
                                            graph.string(R.string.msg_hidden_exe_restored, entry.displayName),
                                            Message.Tone.Ok,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
            HiddenTab.Folders -> {
                if (excludedFolders.isEmpty()) {
                    item(key = "hidden-folders-empty") {
                        Panel(Modifier.fillMaxWidth()) {
                            EmptyState(
                                icon = Icons.Outlined.FolderOff,
                                title = stringResource(R.string.hidden_folders_empty_title),
                                detail = stringResource(R.string.hidden_folders_empty_detail),
                            )
                        }
                    }
                } else {
                    item(key = "hidden-folders-list") {
                        Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(6.dp)) {
                            excludedFolders.forEachIndexed { index, entry ->
                                if (index > 0) Hairline()
                                val friendly = graph.discovery.friendlyPath(entry.path, storageRoots)
                                ExcludedFolderRow(
                                    entry = entry,
                                    friendlyPath = friendly,
                                    now = now,
                                    onRestore = {
                                        graph.discovery.restoreFolder(entry.path)
                                        graph.messages.show(
                                            graph.string(R.string.msg_hidden_folder_restored, File(entry.path).name),
                                            Message.Tone.Ok,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HiddenGameRow(
    game: Game,
    sourceLabel: String?,
    storeRef: StoreCoverRef?,
    onOpen: () -> Unit,
    onRestore: () -> Unit,
) {
    val colors = Amphora.colors
    val artwork = rememberGameArtwork(game, storeRef)
    val shape = MaterialTheme.shapes.medium
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .focusableClick(shape, onClick = onOpen)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        GameCover(
            seed = game.id,
            title = game.title,
            icon = artwork.icon,
            cover = artwork.cover,
            palette = artwork.palette,
            blurredFill = artwork.fill,
            shape = MaterialTheme.shapes.small,
            aspectRatio = HEADER_RATIO,
            modifier = Modifier.width(88.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                game.title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                sourceLabel ?: stringResource(R.string.hidden_meta_local),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(4.dp))
        AmphoraButton(
            stringResource(R.string.hidden_btn_restore),
            onClick = onRestore,
            kind = ButtonKind.Secondary,
            size = ButtonSize.Compact,
            icon = Icons.Outlined.Restore,
        )
    }
}

/** A hidden discovery: a whole game folder or a loose executable. */
private data class HiddenDiscovery(
    val path: String,
    val displayName: String,
    val reason: HideReason,
    val hiddenAt: Long,
    val isFolder: Boolean,
)

@Composable
private fun HiddenExeRow(entry: HiddenDiscovery, friendlyParent: String, now: Long, onRestore: () -> Unit) {
    val colors = Amphora.colors
    val exeName = if (entry.isFolder) "" else File(entry.path).name
    val meta =
        buildList {
            if (!exeName.equals(entry.displayName, ignoreCase = true) && exeName.isNotEmpty()) {
                add(exeName)
            }
            add(friendlyParent)
            if (entry.hiddenAt > 0L) add(formatAgo(entry.hiddenAt, now))
        }.joinToString(" · ")
    // A removed game's saves went with it: say so before it is restored to discoveries.
    val reason =
        stringResource(
            when (entry.reason) {
                HideReason.RemovedGame -> R.string.hidden_reason_removed
                HideReason.Ignored -> R.string.hidden_reason_ignored
            },
        )
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .keyActivatable(MaterialTheme.shapes.small, onActivate = onRestore)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconTile(if (entry.isFolder) Icons.Outlined.Folder else Icons.Outlined.Description)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                entry.displayName,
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
            Text(
                reason,
                style = MaterialTheme.typography.bodySmall,
                color = if (entry.reason == HideReason.RemovedGame) colors.warn else colors.textFaint,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(4.dp))
        AmphoraButton(
            stringResource(R.string.hidden_btn_restore),
            onClick = onRestore,
            modifier = Modifier.focusProperties { canFocus = false },
            kind = ButtonKind.Secondary,
            size = ButtonSize.Compact,
            icon = Icons.Outlined.Restore,
        )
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
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp),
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
        Spacer(Modifier.width(4.dp))
        AmphoraButton(
            stringResource(R.string.hidden_btn_restore),
            onClick = onRestore,
            kind = ButtonKind.Secondary,
            size = ButtonSize.Compact,
            icon = Icons.Outlined.Restore,
        )
    }
}
