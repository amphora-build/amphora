package build.amphora.plugins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import build.amphora.LocalAppGraph
import build.amphora.R
import build.amphora.plugin.host.DiscoveredPlugin
import build.amphora.plugin.host.TrustStatus
import build.amphora.shell.AmphoraDialog
import build.amphora.shell.Screen
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.CodeWell
import build.amphora.ui.components.EmptyState
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.IconTile
import build.amphora.ui.components.KeyValueRow
import build.amphora.ui.components.ListRow
import build.amphora.ui.components.Panel
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.SectionHeader
import build.amphora.ui.components.SectionLabel
import build.amphora.ui.components.StatusPill
import build.amphora.ui.components.Tone
import build.amphora.ui.theme.Amphora

/**
 * Game sources: the plugin apps found on the device, whether Amphora trusts each one, and every
 * install they are running. Nothing is bound until the user enabled a plugin here after
 * comparing its package and signing certificate (17 §5.3).
 */
@Composable
fun PluginsScreen(onBack: () -> Unit, onOpenCatalog: (String) -> Unit, onOpenGame: (String) -> Unit) {
    val graph = LocalAppGraph.current
    val model = viewModel { PluginsViewModel(graph) }
    val ui by model.ui.collectAsStateWithLifecycle()
    var trusting by rememberSaveable { mutableStateOf<String?>(null) }
    var disabling by rememberSaveable { mutableStateOf<String?>(null) }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }

    Screen(
        title = stringResource(R.string.plugins_title),
        overline = "Sources",
        subtitle = stringResource(R.string.plugins_subtitle),
        onBack = onBack,
        actions = {
            AmphoraButton(
                stringResource(R.string.btn_refresh),
                model::refresh,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.Refresh,
                enabled = !ui.refreshing,
            )
        },
    ) {
        if (ui.installs.isNotEmpty()) {
            item(key = "installs") {
                Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(8.dp)) {
                    SectionHeader(
                        stringResource(R.string.plugins_section_installs),
                        RowInset,
                        tag = "Installs",
                    )
                    ui.installs.forEachIndexed { index, install ->
                        if (index > 0) Hairline()
                        InstallRow(
                            install = install,
                            title = ui.games.firstOrNull { it.id == install.gameId }?.title ?: install.sourceGameId,
                            source = ui.pluginName(install.pluginId),
                            onControl = { model.control(install, it) },
                            onRetry = { model.retry(install) },
                            onOpenGame = onOpenGame,
                        )
                    }
                }
            }
        }
        item(key = "plugins") {
            Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(8.dp)) {
                SectionHeader(stringResource(R.string.plugins_section_installed), RowInset, tag = "Plugins")
                when {
                    ui.plugins.isEmpty() && ui.refreshing -> ProgressTrack(null, ticks = false, height = 4.dp)
                    ui.plugins.isEmpty() ->
                        EmptyState(
                            Icons.Outlined.Extension,
                            stringResource(R.string.plugins_empty_title),
                            detail = stringResource(R.string.plugins_empty_detail),
                        )
                }
                ui.plugins.forEachIndexed { index, plugin ->
                    if (index > 0) Hairline()
                    PluginRow(
                        plugin = plugin,
                        games = ui.managedBy(plugin),
                        onEnable = {
                            if (plugin.trust == TrustStatus.SignatureChanged) {
                                trusting = plugin.packageName
                            } else {
                                plugin.certSha256.firstOrNull()?.let { cert -> model.enable(plugin, cert) }
                            }
                        },
                        onDisable = {
                            if (ui.managedBy(plugin) > 0) {
                                disabling = plugin.packageName
                            } else {
                                model.disable(plugin, removeInstalledFiles = false)
                            }
                        },
                        onBrowse = { onOpenCatalog(plugin.pluginId) },
                    )
                }
            }
        }
        item(key = "note") {
            Text(
                stringResource(R.string.plugins_security_note),
                style = Amphora.type.monoSmall,
                color = Amphora.colors.textFaint,
            )
        }
    }

    ui.plugins.firstOrNull { it.packageName == trusting }?.let { plugin ->
        TrustDialog(plugin, onConfirm = { model.enable(plugin, it) }, onDismiss = { trusting = null })
    }
    ui.plugins.firstOrNull { it.packageName == disabling }?.let { plugin ->
        DisableDialog(
            plugin,
            games = ui.managedBy(plugin),
            onConfirm = { model.disable(plugin, it) },
            onDismiss = { disabling = null },
        )
    }
}

// Headers and details inside a tightly padded list panel line up with the rows' own padding.
private val RowInset = Modifier.padding(horizontal = 10.dp)

@Composable
private fun PluginRow(
    plugin: DiscoveredPlugin,
    games: Int,
    onEnable: () -> Unit,
    onDisable: () -> Unit,
    onBrowse: () -> Unit,
) {
    val colors = Amphora.colors
    val enabled = plugin.trust == TrustStatus.Enabled
    Column(Modifier.fillMaxWidth()) {
        ListRow(
            plugin.displayName.ifBlank { plugin.packageName },
            detail = plugin.packageName,
            detailMono = true,
            leading = {
                IconTile(
                    if (enabled) Icons.Outlined.VerifiedUser else Icons.Outlined.Extension,
                    tint = if (enabled) colors.ok else colors.textMuted,
                )
            },
            trailing = {
                TrustPill(plugin.trust)
                if (enabled) {
                    Icon(
                        Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        null,
                        tint = colors.textFaint,
                    )
                }
            },
            onClick = if (enabled) onBrowse else null,
        )
        Column(RowInset) {
            KeyValueRow(stringResource(R.string.kv_plugin_id), plugin.pluginId.ifEmpty { "—" })
            plugin.certSha256.forEach { cert -> KeyValueRow("SHA-256", certFingerprint(cert)) }
            if (games > 0) {
                KeyValueRow(
                    stringResource(R.string.kv_plugin_games),
                    pluralStringResource(R.plurals.plugins_games_installed, games, games),
                    mono = false,
                )
            }
            trustDetail(plugin.trust)?.let {
                Spacer(Modifier.height(4.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (plugin.trust == TrustStatus.SignatureChanged) colors.danger else colors.warn,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (plugin.trust) {
                    TrustStatus.Enabled -> {
                        AmphoraButton(
                            stringResource(R.string.btn_browse),
                            onBrowse,
                            kind = ButtonKind.Primary,
                            size = ButtonSize.Compact,
                        )
                        AmphoraButton(
                            stringResource(R.string.btn_disable),
                            onDisable,
                            kind = ButtonKind.Danger,
                            size = ButtonSize.Compact,
                            icon = Icons.Outlined.Block,
                        )
                    }
                    TrustStatus.Available, TrustStatus.SignatureChanged ->
                        AmphoraButton(
                            stringResource(R.string.btn_enable),
                            onEnable,
                            kind = ButtonKind.Primary,
                            size = ButtonSize.Compact,
                            icon = Icons.Outlined.VerifiedUser,
                        )
                    else -> Unit
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

/** Shows exactly what is being trusted: the package and its full signing certificate digest. */
@Composable
private fun TrustDialog(plugin: DiscoveredPlugin, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    val colors = Amphora.colors
    val cert = plugin.certSha256.firstOrNull() ?: return
    val changed = plugin.trust == TrustStatus.SignatureChanged
    AmphoraDialog(
        title = stringResource(R.string.plugins_trust_title, plugin.displayName.ifBlank { plugin.packageName }),
        overline = "Trust",
        onDismiss = onDismiss,
        actions = {
            AmphoraButton(stringResource(R.string.btn_cancel), onDismiss, kind = ButtonKind.Ghost)
            AmphoraButton(
                stringResource(R.string.btn_trust_enable),
                onClick = {
                    onDismiss()
                    onConfirm(cert)
                },
                kind = if (changed) ButtonKind.Danger else ButtonKind.Primary,
            )
        },
    ) {
        Column {
            Text(
                stringResource(R.string.plugins_trust_body),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textMuted,
            )
            Spacer(Modifier.height(8.dp))
            KeyValueRow(stringResource(R.string.kv_package), plugin.packageName)
            KeyValueRow(stringResource(R.string.kv_plugin_id), plugin.pluginId)
            plugin.homepage?.let { KeyValueRow(stringResource(R.string.kv_homepage), it) }
            Spacer(Modifier.height(8.dp))
            SectionLabel(stringResource(R.string.plugins_trust_cert))
            Spacer(Modifier.height(6.dp))
            CodeWell(certFingerprintLines(cert), colorize = false)
            if (plugin.certSha256.size > 1) {
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.plugins_trust_multiple_certs),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
            }
            val pinned = plugin.pinnedCertSha256
            if (changed && pinned != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.plugins_trust_changed_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.danger,
                )
                Spacer(Modifier.height(6.dp))
                SectionLabel(stringResource(R.string.plugins_trust_previous_cert))
                Spacer(Modifier.height(6.dp))
                CodeWell(certFingerprintLines(pinned), colorize = false)
            }
        }
    }
}

/** Disabling keeps installed games playable unless the user asks for their files to go too. */
@Composable
private fun DisableDialog(
    plugin: DiscoveredPlugin,
    games: Int,
    onConfirm: (removeInstalledFiles: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val decide = { remove: Boolean ->
        onDismiss()
        onConfirm(remove)
    }
    AmphoraDialog(
        title = stringResource(R.string.plugins_disable_title, plugin.displayName.ifBlank { plugin.packageName }),
        onDismiss = onDismiss,
        actions = {
            AmphoraButton(stringResource(R.string.btn_cancel), onDismiss, kind = ButtonKind.Ghost)
            if (games > 0) {
                AmphoraButton(stringResource(R.string.btn_keep_games), { decide(false) }, kind = ButtonKind.Secondary)
                AmphoraButton(stringResource(R.string.btn_delete_games), { decide(true) }, kind = ButtonKind.Danger)
            } else {
                AmphoraButton(stringResource(R.string.btn_disable), { decide(false) }, kind = ButtonKind.Danger)
            }
        },
    ) {
        Column {
            Text(
                stringResource(R.string.plugins_disable_body),
                style = MaterialTheme.typography.bodyMedium,
                color = Amphora.colors.textMuted,
            )
            if (games > 0) {
                Spacer(Modifier.height(8.dp))
                Text(
                    pluralStringResource(R.plurals.plugins_disable_games, games, games),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Amphora.colors.text,
                )
            }
        }
    }
}

/** The System screen's entry into game sources: how many there are and what they are doing. */
@Composable
fun PluginsPanel(onOpen: () -> Unit) {
    val graph = LocalAppGraph.current
    val plugins by graph.plugins.plugins.collectAsStateWithLifecycle()
    val installs by graph.plugins.installs.collectAsStateWithLifecycle()
    val enabled = plugins.count { it.trust == TrustStatus.Enabled }
    val running = installs.count { !it.isTerminal }
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.plugins_title), tag = "Sources") {
            if (running > 0) {
                StatusPill(stringResource(R.string.pill_installing), Tone.Accent, pulse = true)
            } else if (enabled > 0) {
                StatusPill(pluralStringResource(R.plurals.plugins_enabled_count, enabled, enabled), Tone.Ok)
            }
        }
        Text(
            stringResource(R.string.plugins_panel_desc),
            style = MaterialTheme.typography.bodySmall,
            color = Amphora.colors.textMuted,
        )
        Spacer(Modifier.height(14.dp))
        AmphoraButton(
            stringResource(R.string.btn_manage_sources),
            onOpen,
            kind = ButtonKind.Secondary,
            icon = Icons.Outlined.Extension,
        )
    }
}
