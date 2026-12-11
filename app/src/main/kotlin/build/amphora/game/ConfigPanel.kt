package build.amphora.game

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import build.amphora.R
import build.amphora.sdk.session.LaunchPreview
import build.amphora.sdk.settings.Availability
import build.amphora.sdk.settings.ConfigEntry
import build.amphora.sdk.settings.SettingsCatalog
import build.amphora.shell.shellQuote
import build.amphora.ui.components.CodeWell
import build.amphora.ui.components.IconAction
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.SectionLabel
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.theme.Amphora

/**
 * What a launch will run, exactly: the command line, every environment
 * variable with the setting it came from, DLL overrides, `DXVK_CONFIG` keys, and
 * what the user changed that has no effect yet. Collapsed by default.
 */
@Composable
internal fun configSection(title: String, state: PreviewState, onCopy: (String) -> Unit): DetailSection {
    val label = stringResource(R.string.config_title)
    return when (state) {
        is PreviewState.Ready -> readyConfigSection(title, state.preview, onCopy)
        PreviewState.Computing ->
            DetailSection("config", label, "…", Icons.Outlined.Code) {
                ProgressTrack(null, ticks = false, height = 4.dp)
            }
        PreviewState.NoRuntime -> {
            val detail = stringResource(R.string.config_no_runtime)
            DetailSection("config", label, detail, Icons.Outlined.Code) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = Amphora.colors.textMuted)
            }
        }
        is PreviewState.Failed -> {
            val detail = stringResource(R.string.config_failed, state.message)
            DetailSection("config", label, detail, Icons.Outlined.ErrorOutline, iconTint = Amphora.colors.danger) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = Amphora.colors.danger)
            }
        }
    }
}

@Composable
private fun readyConfigSection(title: String, preview: LaunchPreview, onCopy: (String) -> Unit): DetailSection {
    val colors = Amphora.colors
    val config = preview.config
    val envSummary = pluralStringResource(R.plurals.config_summary_env, config.env.size, config.env.size)
    val summary = if (config.dxvkConfig.isNotEmpty()) {
        "$envSummary · ${stringResource(R.string.config_summary_dxvk, config.dxvkConfig.size)}"
    } else {
        envSummary
    }
    val copyDesc = stringResource(R.string.config_copy_desc)
    return DetailSection(
        key = "config",
        title = stringResource(R.string.config_title),
        summary = summary,
        icon = Icons.Outlined.Code,
        trailing = {
            IconAction(Icons.Outlined.ContentCopy, copyDesc, { onCopy(describe(title, preview)) })
        },
    ) {
        Text(
            stringResource(R.string.config_intro),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
        )

        Spacer(Modifier.height(14.dp))
        SectionLabel(stringResource(R.string.config_label_cmdline))
        Spacer(Modifier.height(8.dp))
        ArgvWell(preview.argv, preview.workingDir)

        Spacer(Modifier.height(14.dp))
        SectionLabel(stringResource(R.string.config_label_desktop))
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Tag(if (config.resolution == "custom") config.customResolution else config.resolution)
            Tag("scale=${config.scale}")
            Tag("dpi=${config.dpi}")
            Tag("win=${config.windowsVersion}")
            config.steamAppId?.let { Tag("appid=$it", tone = Tone.Info) }
        }

        Spacer(Modifier.height(14.dp))
        SectionLabel(stringResource(R.string.config_label_env, config.env.size))
        Spacer(Modifier.height(4.dp))
        config.env.forEach { EntryRow(it) }

        if (config.dxvkConfig.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            SectionLabel(stringResource(R.string.config_label_dxvk, config.dxvkConfig.size))
            Spacer(Modifier.height(4.dp))
            config.dxvkConfig.forEach { EntryRow(it, separator = " = ") }
        }

        if (config.dllOverrides.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            SectionLabel(stringResource(R.string.config_label_dll, config.dllOverrides.size))
            Spacer(Modifier.height(4.dp))
            config.dllOverrides.forEach { EntryRow(it, separator = "=") }
        }

        if (config.rejectedEnv.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            SectionLabel(stringResource(R.string.config_label_rejected), color = colors.warn)
            Spacer(Modifier.height(4.dp))
            config.rejectedEnv.forEach { EntryRow(it, struck = true) }
        }

        if (config.inactive.isNotEmpty()) {
            val androidContext = LocalContext.current
            Spacer(Modifier.height(14.dp))
            SectionLabel(stringResource(R.string.config_label_inactive, config.inactive.size), color = colors.warn)
            Spacer(Modifier.height(6.dp))
            config.inactive.forEach { item ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.spec.doc.title(androidContext),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.text,
                        modifier = Modifier.weight(1f),
                    )
                    Tag(
                        when (val a = item.availability) {
                            is Availability.NeedsComponent ->
                                stringResource(
                                    R.string.tag_needs_component,
                                    stringResource(a.component.labelRes),
                                    a.component.milestone,
                                )
                            is Availability.Planned -> stringResource(R.string.tag_planned)
                            Availability.Available -> stringResource(R.string.tag_available)
                        },
                        tone = Tone.Warn,
                    )
                }
            }
        }
    }
}

/** The command as a shell would show it: working directory, then `$ exe` and its arguments. */
@Composable
private fun ArgvWell(argv: List<String>, workingDir: String) {
    val lines = remember(argv, workingDir) {
        listOf("cwd $workingDir") + argv.mapIndexed { index, arg -> if (index == 0) "$ $arg" else "    $arg" }
    }
    CodeWell(lines, colorize = false, wrap = true)
}

@Composable
private fun EntryRow(entry: ConfigEntry, separator: String = "=", struck: Boolean = false) {
    val colors = Amphora.colors
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                entry.name + separator,
                style = Amphora.type.monoSmall,
                color = if (struck) colors.textFaint else colors.text,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Tag(
                entry.origin,
                tone =
                when {
                    entry.fromEngine -> Tone.Neutral
                    entry.origin == SettingsCatalog.ENV -> Tone.Accent
                    else -> Tone.Info
                },
            )
        }
        SelectionContainer {
            Text(
                entry.value.ifEmpty { stringResource(R.string.value_empty) },
                style = Amphora.type.monoSmall,
                color = if (struck) colors.textFaint else colors.textMuted,
            )
        }
    }
}

/** The copyable form: a header, the command as a shell line, then the SDK's own description. */
internal fun describe(title: String, preview: LaunchPreview): String = buildString {
    appendLine("# amphora launch preview: $title")
    appendLine("$ cd ${shellQuote(preview.workingDir)}")
    appendLine("$ " + preview.argv.joinToString(" ") { shellQuote(it) })
    preview.warnings.forEach { appendLine("# warning: $it") }
    append(preview.config.describe())
}
