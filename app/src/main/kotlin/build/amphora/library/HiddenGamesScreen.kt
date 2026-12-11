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
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import build.amphora.LocalAppGraph
import build.amphora.Message
import build.amphora.R
import build.amphora.sdk.library.Game
import build.amphora.shell.Screen
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.EmptyState
import build.amphora.ui.components.GameCover
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.Panel
import build.amphora.ui.components.focusableClick
import build.amphora.ui.theme.Amphora
import kotlinx.coroutines.launch

/**
 * Single recovery center for everything hidden from the primary library view.
 * In P0 it holds hidden games; P1 extends it with discovered executables and folders.
 */
@Composable
fun HiddenGamesScreen(onBack: () -> Unit, onOpenGame: (String) -> Unit) {
    val graph = LocalAppGraph.current
    val scope = rememberCoroutineScope()
    val allGames by graph.sdk.library.games.collectAsStateWithLifecycle()
    val managedGames by graph.plugins.managedGames.collectAsStateWithLifecycle()
    val plugins by graph.plugins.plugins.collectAsStateWithLifecycle()
    val pluginNames = remember(plugins) { plugins.associate { it.pluginId to it.displayName.ifBlank { it.pluginId } } }
    val hiddenGames = remember(allGames) { allGames.orEmpty().filter { it.hidden } }

    Screen(
        title = stringResource(R.string.hidden_title),
        subtitle = stringResource(R.string.hidden_subtitle),
        maxWidth = 760.dp,
        onBack = onBack,
        actions = {
            if (hiddenGames.size >= 2) {
                AmphoraButton(
                    stringResource(R.string.hidden_btn_restore_all),
                    onClick = {
                        scope.launch {
                            hiddenGames.forEach { graph.sdk.library.setHidden(it.id, false) }
                            graph.messages.show(graph.string(R.string.msg_hidden_restored_all), Message.Tone.Ok)
                        }
                    },
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.Restore,
                )
            }
        },
    ) {
        if (hiddenGames.isEmpty()) {
            item(key = "hidden-empty") {
                Panel(Modifier.fillMaxWidth()) {
                    EmptyState(
                        icon = Icons.Outlined.VisibilityOff,
                        title = stringResource(R.string.hidden_empty_title),
                        detail = stringResource(R.string.hidden_empty_detail),
                    )
                }
            }
        } else {
            item(key = "hidden-list") {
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
                                    graph.sdk.library.setHidden(game.id, false)
                                    graph.messages.show(
                                        graph.string(R.string.msg_game_unhidden, game.title),
                                        Message.Tone.Ok,
                                    )
                                }
                            },
                        )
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
