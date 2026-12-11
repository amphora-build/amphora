package build.amphora.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.SettingsApplications
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.amphora.LocalAppGraph
import build.amphora.R
import build.amphora.sdk.library.BuiltinTool
import build.amphora.sdk.session.LaunchTarget
import build.amphora.shell.LaunchGate
import build.amphora.shell.launchAnchor
import build.amphora.ui.components.DisclosurePanel
import build.amphora.ui.components.IconTile
import build.amphora.ui.components.Panel
import build.amphora.ui.components.Tag
import build.amphora.ui.theme.Amphora

/** The Wine utilities, folded away until asked for: the library is for games. */
@Composable
internal fun UtilitiesPanel(
    expanded: Boolean,
    ready: Boolean,
    canLaunch: Boolean,
    columns: Int,
    gate: LaunchGate,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val count = BuiltinTool.entries.size
    DisclosurePanel(
        title = stringResource(R.string.library_section_tools),
        expanded = expanded,
        onToggle = onToggle,
        modifier = modifier,
        icon = Icons.Outlined.Terminal,
        summary = stringResource(if (ready) R.string.library_tools_ready else R.string.library_tools_need_runtime),
        toggleLabel =
        if (expanded) {
            stringResource(R.string.library_utilities_toggle_collapse)
        } else {
            pluralStringResource(R.plurals.library_utilities_toggle_expand, count, count)
        },
        headerTrailing = { Tag("$count") },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BuiltinTool.entries.chunked(columns.coerceAtLeast(1)).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { tool ->
                        Box(Modifier.weight(1f)) { ToolTile(tool, enabled = canLaunch, gate = gate, inset = true) }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
internal fun ToolTile(tool: BuiltinTool, enabled: Boolean, gate: LaunchGate, inset: Boolean = false) {
    val colors = Amphora.colors
    var tileBounds by remember { mutableStateOf<Rect?>(null) }
    Panel(
        modifier =
        Modifier
            .fillMaxWidth()
            .launchAnchor(LocalAppGraph.current.launcher.anchors, LaunchTarget.Tool(tool)) { tileBounds = it }
            .alpha(if (enabled) 1f else 0.5f),
        color = if (inset) colors.surfaceRaised else colors.surface,
        shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(12.dp),
        onClick = if (enabled) ({ gate.request(LaunchTarget.Tool(tool), tileBounds, accentMorph = false) }) else null,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(tool.icon, tint = colors.accent)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(tool.titleRes),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.text,
                        maxLines = 1,
                    )
                    Text(tool.command.first(), style = Amphora.type.monoSmall, color = colors.textFaint, maxLines = 1)
                }
                Text(
                    stringResource(tool.detailRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal val BuiltinTool.icon: ImageVector
    get() =
        when (this) {
            BuiltinTool.Console -> Icons.Outlined.Terminal
            BuiltinTool.Notepad -> Icons.Outlined.EditNote
            BuiltinTool.Explorer -> Icons.Outlined.FolderOpen
            BuiltinTool.Regedit -> Icons.Outlined.AccountTree
            BuiltinTool.Winecfg -> Icons.Outlined.Tune
            BuiltinTool.TaskManager -> Icons.Outlined.QueryStats
            BuiltinTool.Control -> Icons.Outlined.SettingsApplications
            BuiltinTool.Minesweeper -> Icons.Outlined.GridOn
        }
