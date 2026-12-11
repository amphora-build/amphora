package build.amphora.plugins

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import build.amphora.shell.Screen
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraDialog
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.CodeWell
import build.amphora.ui.components.EmptyState
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.InlineDisclosure
import build.amphora.ui.components.KeyValueRow
import build.amphora.ui.components.ListRow
import build.amphora.ui.components.Panel
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.SectionHeader
import build.amphora.ui.components.SectionLabel
import build.amphora.ui.components.Tag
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
        if (ui.plugins.isEmpty()) {
            item(key = "plugins-empty") {
                Panel(Modifier.fillMaxWidth()) {
                    if (ui.refreshing) {
                        ProgressTrack(null, ticks = false, height = 4.dp)
                    } else {
                        EmptyState(
                            Icons.Outlined.Extension,
                            stringResource(R.string.plugins_empty_title),
                            detail = stringResource(R.string.plugins_empty_detail),
                        )
                    }
                }
            }
        }
        // Sources in use first (tap to browse), then the ones waiting to be trusted.
        val (enabled, available) = ui.plugins.partition { it.trust == TrustStatus.Enabled }
        val hueSlots = ui.plugins.map { it.packageName }.sorted()
        listOf(
            R.string.plugins_section_enabled to enabled,
            R.string.plugins_section_available to available,
        ).filter { it.second.isNotEmpty() }.forEach { (titleRes, group) ->
            item(key = "plugins-$titleRes") {
                Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(8.dp)) {
                    SectionHeader(stringResource(titleRes), RowInset) { Tag("${group.size}") }
                    group.forEachIndexed { index, plugin ->
                        if (index > 0) Hairline()
                        PluginRow(
                            plugin = plugin,
                            hueSlot = hueSlots.indexOf(plugin.packageName),
                            games = ui.managedBy(plugin),
                            onEnable = {
                                if (plugin.trust == TrustStatus.SignatureChanged) {
                                    trusting = plugin.key
                                } else {
                                    plugin.certSha256.firstOrNull()?.let { cert -> model.enable(plugin, cert) }
                                }
                            },
                            onDisable = {
                                if (ui.managedBy(plugin) > 0) {
                                    disabling = plugin.key
                                } else {
                                    model.disable(plugin, removeInstalledFiles = false)
                                }
                            },
                            onBrowse = { onOpenCatalog(plugin.pluginId) },
                        )
                    }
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

    ui.plugins.firstOrNull { it.key == trusting }?.let { plugin ->
        TrustDialog(plugin, onConfirm = { model.enable(plugin, it) }, onDismiss = { trusting = null })
    }
    ui.plugins.firstOrNull { it.key == disabling }?.let { plugin ->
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

/**
 * One plugin: the row itself browses an enabled source; an untrusted one offers Enable beside it.
 * Identity (plugin id, certificate digest) and Disable wait behind "Details".
 */
@Composable
private fun PluginRow(
    plugin: DiscoveredPlugin,
    hueSlot: Int,
    games: Int,
    onEnable: () -> Unit,
    onDisable: () -> Unit,
    onBrowse: () -> Unit,
) {
    val colors = Amphora.colors
    val enabled = plugin.trust == TrustStatus.Enabled
    var showDetails by rememberSaveable(plugin.key) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        ListRow(
            plugin.displayName.ifBlank { plugin.packageName },
            detail = listOfNotNull(
                plugin.packageName,
                games.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.plugins_games_installed, it, it) },
            ).joinToString(" · "),
            detailMono = true,
            leading = { PluginIcon(hueSlot, plugin.displayName.ifBlank { plugin.packageName }, enabled) },
            trailing = {
                when (plugin.trust) {
                    TrustStatus.Enabled ->
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = colors.textFaint)
                    TrustStatus.Available, TrustStatus.SignatureChanged -> {
                        if (plugin.trust == TrustStatus.SignatureChanged) TrustPill(plugin.trust)
                        AmphoraButton(
                            stringResource(R.string.btn_enable),
                            onEnable,
                            kind = if (plugin.trust ==
                                TrustStatus.SignatureChanged
                            ) {
                                ButtonKind.Danger
                            } else {
                                ButtonKind.Secondary
                            },
                            size = ButtonSize.Compact,
                            icon = Icons.Outlined.VerifiedUser,
                        )
                    }
                    else -> TrustPill(plugin.trust)
                }
            },
            onClick = if (enabled) onBrowse else null,
        )
        Column(Modifier.padding(start = 54.dp, end = 10.dp, bottom = 8.dp)) {
            trustDetail(plugin.trust)?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (plugin.trust == TrustStatus.SignatureChanged) colors.danger else colors.warn,
                    modifier = Modifier.padding(start = 6.dp, bottom = 4.dp),
                )
            }
            InlineDisclosure(
                stringResource(R.string.plugins_details_show),
                expanded = showDetails,
                onToggle = { showDetails = !showDetails },
            ) {
                Column(Modifier.padding(start = 6.dp).widthIn(max = 640.dp)) {
                    val keyWidth = 88.dp
                    KeyValueRow(stringResource(R.string.kv_package), plugin.packageName, labelWidth = keyWidth)
                    KeyValueRow(
                        stringResource(R.string.kv_plugin_id),
                        plugin.pluginId.ifEmpty { "—" },
                        labelWidth = keyWidth,
                    )
                    plugin.certSha256.forEach { cert ->
                        KeyValueRow("SHA-256", certFingerprintLines(cert, 16).joinToString("\n"), labelWidth = keyWidth)
                    }
                    if (enabled) {
                        Spacer(Modifier.height(8.dp))
                        AmphoraButton(
                            stringResource(R.string.btn_disable),
                            onDisable,
                            kind = ButtonKind.Danger,
                            size = ButtonSize.Compact,
                            icon = Icons.Outlined.Block,
                        )
                    }
                }
            }
        }
    }
}

/**
 * A monogram in a per-package hue ([hueSlot] is the package's place among installed plugins, so
 * neighbours never share a color). Plugin APKs rarely ship a real launcher icon (the system
 * substitutes the stock robot), so the hue is what tells two "Steam" sources apart.
 */
@Composable
private fun PluginIcon(hueSlot: Int, title: String, enabled: Boolean) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.small
    val hues = listOf(colors.accent, colors.info, colors.ok, colors.warn, colors.danger)
    val hue = hues[hueSlot.coerceAtLeast(0) % hues.size].copy(alpha = if (enabled) 1f else 0.6f)
    Box(
        Modifier
            .size(36.dp)
            .clip(shape)
            .background(hue.copy(alpha = 0.14f))
            .border(1.dp, hue.copy(alpha = 0.35f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            title.trim().firstOrNull()?.uppercase() ?: "?",
            style = MaterialTheme.typography.titleMedium,
            color = hue,
        )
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
