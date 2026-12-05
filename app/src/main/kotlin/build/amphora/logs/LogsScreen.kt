package build.amphora.logs

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import build.amphora.LocalAppGraph
import build.amphora.R
import build.amphora.shell.ConfirmDialog
import build.amphora.shell.Screen
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.EmptyState
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.IconTile
import build.amphora.ui.components.ListRow
import build.amphora.ui.components.Panel
import build.amphora.ui.components.StatusPill
import build.amphora.ui.components.Tone
import build.amphora.ui.format.Formats
import build.amphora.ui.theme.Amphora
import java.time.format.DateTimeFormatter

private val stamp = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

@Composable
fun LogsScreen(onBack: () -> Unit, onOpen: (String) -> Unit) {
    val graph = LocalAppGraph.current
    val model = viewModel { LogsViewModel(graph) }
    val logs by model.logs.collectAsStateWithLifecycle()
    val games by model.games.collectAsStateWithLifecycle()
    val liveId by model.liveId.collectAsStateWithLifecycle()
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }

    Screen(
        title = stringResource(R.string.logs_title),
        overline = "Logs",
        subtitle = stringResource(R.string.logs_subtitle),
        onBack = onBack,
        actions = {
            AmphoraButton(
                stringResource(R.string.btn_clear),
                { confirmClear = true },
                kind = ButtonKind.Danger,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.DeleteSweep,
                enabled = !logs.isNullOrEmpty(),
            )
        },
    ) {
        val list = logs ?: return@Screen
        item(key = "list") {
            Panel(Modifier.fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp)) {
                if (list.isEmpty()) {
                    EmptyState(
                        Icons.AutoMirrored.Outlined.Article,
                        stringResource(R.string.logs_empty_title),
                        detail = stringResource(R.string.logs_empty_detail),
                    )
                }
                list.forEachIndexed { index, log ->
                    if (index > 0) Hairline()
                    val name = SessionName.parse(log.id)
                    ListRow(
                        title = name.displayTitle(games),
                        detail = listOfNotNull(
                            name.startedAt?.format(stamp),
                            Formats.bytes(log.bytes),
                        ).joinToString("  ·  "),
                        detailMono = true,
                        leading = { IconTile(Icons.AutoMirrored.Outlined.Article) },
                        trailing = {
                            if (log.id == liveId) StatusPill(stringResource(R.string.pill_live), Tone.Ok, pulse = true)
                            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = Amphora.colors.textFaint)
                        },
                        onClick = { onOpen(log.id) },
                    )
                }
            }
        }
        item(key = "note") {
            Column {
                Spacer(Modifier.height(2.dp))
                Text(
                    stringResource(R.string.logs_privacy_note),
                    style = Amphora.type.monoSmall,
                    color = Amphora.colors.textFaint,
                )
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.logs_clear_dialog_title),
            message = stringResource(R.string.logs_clear_dialog_body),
            confirmLabel = stringResource(R.string.btn_clear),
            danger = true,
            onConfirm = model::clear,
            onDismiss = { confirmClear = false },
        )
    }
}
