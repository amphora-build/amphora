package build.amphora.system

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import build.amphora.BuildConfig
import build.amphora.LocalAppGraph
import build.amphora.R
import build.amphora.plugins.PluginsPanel
import build.amphora.runtime.RuntimePanel
import build.amphora.sdk.AmphoraLocale
import build.amphora.sdk.AppLanguage
import build.amphora.sdk.container.PrefixInfo
import build.amphora.sdk.container.TemplateInfo
import build.amphora.sdk.engine.AddonArtifact
import build.amphora.sdk.engine.AddonState
import build.amphora.sdk.engine.Component
import build.amphora.sdk.engine.DeviceInfo
import build.amphora.sdk.engine.InstalledRuntime
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.engine.Support
import build.amphora.sdk.engine.VerifyResult
import build.amphora.sdk.library.Game
import build.amphora.sdk.logs.LogFile
import build.amphora.sdk.session.SessionState
import build.amphora.shell.ConfirmDialog
import build.amphora.shell.Screen
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.KeyValueRow
import build.amphora.ui.components.ListRow
import build.amphora.ui.components.Panel
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.Readout
import build.amphora.ui.components.SectionHeader
import build.amphora.ui.components.SectionLabel
import build.amphora.ui.components.Segmented
import build.amphora.ui.components.StatusPill
import build.amphora.ui.components.Tag
import build.amphora.ui.components.Tone
import build.amphora.ui.format.Formats
import build.amphora.ui.theme.Amphora
import java.text.DateFormat
import java.util.Date

@Composable
fun SystemScreen(onOpenLogs: () -> Unit, onOpenSources: () -> Unit, onOpenLicenses: () -> Unit) {
    val graph = LocalAppGraph.current
    val model = viewModel { SystemViewModel(graph) }
    val ui by model.ui.collectAsStateWithLifecycle()
    val runtime by model.runtime.collectAsStateWithLifecycle()
    val session by model.session.collectAsStateWithLifecycle()
    val games by model.games.collectAsStateWithLifecycle()
    val mono by model.mono.collectAsStateWithLifecycle()
    var confirm by rememberSaveable { mutableStateOf<Danger?>(null) }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    val idle = session is SessionState.Idle && !ui.busy

    Screen(
        title = stringResource(R.string.system_title),
        overline = "System",
        subtitle = stringResource(R.string.system_subtitle),
    ) { layout ->
        val runtimePanel: @Composable () -> Unit = {
            when (val state = runtime) {
                is RuntimeState.Ready ->
                    RuntimeReady(
                        state.runtime,
                        model.recipe.id,
                        model.recipe.components,
                        ui.verify,
                        idle,
                        model::verify,
                    ) {
                        confirm = Danger.Uninstall
                    }
                else -> RuntimePanel(state, model.sideloadDir, model::install, model::cancelInstall)
            }
        }
        val addonsPanel: @Composable () -> Unit = {
            model.monoArtifact?.let { artifact ->
                AddonsPanel(artifact, mono, idle, model::installMono) { confirm = Danger.RemoveMono }
            }
        }
        val prefixPanel: @Composable () -> Unit = {
            PrefixPanel(ui.prefixes, games.orEmpty(), idle) { confirm = Danger.ResetPrefix }
        }
        val logsPanel: @Composable () -> Unit = { LogsPanel(ui.logs, onOpenLogs) { confirm = Danger.ClearLogs } }
        val sourcesPanel: @Composable () -> Unit = { PluginsPanel(onOpenSources) }
        val devicePanel: @Composable () -> Unit = { DevicePanel(ui.device) }
        val storagePanel: @Composable () -> Unit = { StoragePanel(ui.storageAccess) }
        val languagePanel: @Composable () -> Unit = { LanguagePanel() }
        val aboutPanel: @Composable () -> Unit = { AboutPanel(model.recipe.id, model.dataDir.path, onOpenLicenses) }

        if (layout.wide) {
            item(key = "columns") {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        runtimePanel()
                        addonsPanel()
                        sourcesPanel()
                        logsPanel()
                        languagePanel()
                        aboutPanel()
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        devicePanel()
                        storagePanel()
                        prefixPanel()
                    }
                }
            }
        } else {
            item(key = "runtime") { runtimePanel() }
            if (model.monoArtifact != null) item(key = "addons") { addonsPanel() }
            item(key = "device") { devicePanel() }
            item(key = "prefix") { prefixPanel() }
            item(key = "sources") { sourcesPanel() }
            item(key = "storage") { storagePanel() }
            item(key = "logs") { logsPanel() }
            item(key = "language") { languagePanel() }
            item(key = "about") { aboutPanel() }
        }
    }

    when (confirm) {
        Danger.Uninstall ->
            ConfirmDialog(
                title = stringResource(R.string.system_uninstall_title),
                message = stringResource(R.string.system_uninstall_body, Formats.bytes(model.recipe.runtime.bytes)),
                confirmLabel = stringResource(R.string.btn_uninstall),
                danger = true,
                onConfirm = model::uninstall,
                onDismiss = { confirm = null },
            )
        Danger.ResetPrefix ->
            ConfirmDialog(
                title = stringResource(R.string.system_reset_default_prefix_title),
                message = stringResource(R.string.system_reset_default_prefix_body),
                confirmLabel = stringResource(R.string.btn_rebuild),
                danger = true,
                onConfirm = model::resetPrefix,
                onDismiss = { confirm = null },
            )
        Danger.RemoveMono ->
            ConfirmDialog(
                title = stringResource(R.string.system_mono_remove_title),
                message = stringResource(
                    R.string.system_mono_remove_body,
                    Formats.bytes(model.monoArtifact?.bytes ?: 0),
                ),
                confirmLabel = stringResource(R.string.btn_remove),
                danger = true,
                onConfirm = model::removeMono,
                onDismiss = { confirm = null },
            )
        Danger.ClearLogs ->
            ConfirmDialog(
                title = stringResource(R.string.logs_clear_dialog_title),
                message = stringResource(R.string.logs_clear_dialog_body),
                confirmLabel = stringResource(R.string.btn_clear),
                danger = true,
                onConfirm = model::clearLogs,
                onDismiss = { confirm = null },
            )
        null -> Unit
    }
}

private fun formatComponentVersion(version: String, commit: String): String {
    val short = Formats.shortHash(commit)
    val prefix = short.take(7)
    return if (prefix.isNotEmpty() && version.contains(prefix, ignoreCase = true)) {
        version
    } else {
        "$version · $short"
    }
}

private fun formatDeviceTitle(manufacturer: String, model: String): String {
    val cleanMaker = manufacturer.trim()
    val cleanModel = model.trim()
    if (cleanMaker.isEmpty() || cleanModel.startsWith(cleanMaker, ignoreCase = true)) {
        return cleanModel
    }
    val displayMaker =
        if (cleanMaker.all { it.isLowerCase() || !it.isLetter() }) {
            cleanMaker.replaceFirstChar { it.uppercaseChar() }
        } else {
            cleanMaker
        }
    return "$displayMaker $cleanModel"
}

private enum class Danger { Uninstall, ResetPrefix, RemoveMono, ClearLogs }

/** Optional components outside the runtime; today only Wine Mono. */
@Composable
private fun AddonsPanel(
    artifact: AddonArtifact,
    state: AddonState,
    idle: Boolean,
    onInstall: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = Amphora.colors
    val context = LocalContext.current
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.system_section_addons), tag = "Add-ons")
        Text(
            stringResource(R.string.system_addons_desc),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
        )
        Spacer(Modifier.height(6.dp))
        ListRow(
            stringResource(R.string.system_mono_title, artifact.version),
            detail = stringResource(
                R.string.system_mono_detail,
                Formats.bytes(artifact.size),
                Formats.bytes(artifact.bytes),
            ),
            trailing = {
                when (state) {
                    is AddonState.Installed -> StatusPill(stringResource(R.string.pill_installed), Tone.Ok)
                    is AddonState.Downloading, is AddonState.Installing ->
                        StatusPill(stringResource(R.string.pill_installing), Tone.Accent, pulse = true)
                    is AddonState.Failed -> StatusPill(stringResource(R.string.pill_failed), Tone.Danger)
                    is AddonState.NotInstalled -> StatusPill(stringResource(R.string.pill_not_installed), Tone.Neutral)
                    AddonState.Unavailable, AddonState.Checking -> Unit
                }
            },
        )
        when (state) {
            is AddonState.Downloading -> {
                Spacer(Modifier.height(8.dp))
                ProgressTrack(state.progress, ticks = false, height = 4.dp)
            }
            is AddonState.Installing -> {
                Spacer(Modifier.height(8.dp))
                ProgressTrack(null, ticks = false, height = 4.dp)
            }
            is AddonState.Failed -> {
                Spacer(Modifier.height(8.dp))
                Text("✗ " + state.error.message(context), style = Amphora.type.mono, color = colors.danger)
            }
            else -> Unit
        }
        Spacer(Modifier.height(14.dp))
        when (state) {
            is AddonState.Installed ->
                AmphoraButton(
                    stringResource(R.string.btn_remove),
                    onRemove,
                    kind = ButtonKind.Danger,
                    icon = Icons.Outlined.DeleteOutline,
                    enabled = idle,
                )
            is AddonState.NotInstalled, is AddonState.Failed ->
                AmphoraButton(
                    stringResource(R.string.btn_install),
                    onInstall,
                    kind = ButtonKind.Primary,
                    icon = Icons.Outlined.Download,
                )
            else -> Unit
        }
    }
}

@Composable
private fun RuntimeReady(
    runtime: InstalledRuntime,
    recipeId: String,
    components: Set<Component>,
    verify: build.amphora.system.Load<VerifyResult>?,
    idle: Boolean,
    onVerify: () -> Unit,
    onUninstall: () -> Unit,
) {
    val colors = Amphora.colors
    val manifest = runtime.manifest
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.system_section_runtime), tag = "Runtime") {
            StatusPill(stringResource(R.string.pill_ready), Tone.Ok)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Readout("Wine", manifest.wine.version)
            Readout(stringResource(R.string.readout_files), manifest.files.toString())
            Readout(stringResource(R.string.game_readout_size), Formats.bytes(manifest.bytes))
        }
        Spacer(Modifier.height(12.dp))
        KeyValueRow(stringResource(R.string.kv_commit), Formats.shortHash(manifest.wine.commit))
        KeyValueRow(stringResource(R.string.kv_upstream), manifest.wine.upstreamTag)
        KeyValueRow(stringResource(R.string.game_kv_arch), manifest.wine.archs.joinToString(" · "))
        manifest.fex?.let { KeyValueRow("FEX", formatComponentVersion(it.version, it.commit)) }
        manifest.dxvk?.let { KeyValueRow("DXVK", formatComponentVersion(it.version, it.commit)) }
        manifest.vkd3d?.let { KeyValueRow("vkd3d-proton", formatComponentVersion(it.version, it.commit)) }
        manifest.mesa?.let { KeyValueRow(stringResource(R.string.kv_gpu_driver), "Turnip · Mesa ${it.version}") }
        manifest.media?.let {
            KeyValueRow(
                stringResource(Component.Media.labelRes),
                "GStreamer ${it.gstreamerVersion} · FFmpeg ${it.ffmpegVersion}",
            )
        }
        KeyValueRow(stringResource(R.string.kv_abi), "${manifest.abi} · API ${manifest.minSdk}+")
        KeyValueRow(stringResource(R.string.kv_recipe), recipeId)
        Spacer(Modifier.height(10.dp))
        SectionLabel(stringResource(R.string.system_recipe_components))
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Component.entries.forEach { component ->
                val label = stringResource(component.labelRes)
                if (component in components) {
                    Tag(label, tone = Tone.Ok)
                } else {
                    Tag("$label · ${component.milestone}")
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        when (verify) {
            null -> Unit
            Load.Loading -> {
                ProgressTrack(null, ticks = false, height = 4.dp)
                Spacer(Modifier.height(12.dp))
            }
            is Load.Done -> {
                Text(
                    (if (verify.value.ok) "✓ " else "✗ ") + verify.value.detail,
                    style = Amphora.type.mono,
                    color = if (verify.value.ok) colors.ok else colors.danger,
                )
                Spacer(Modifier.height(12.dp))
            }
            is Load.Failed -> {
                Text("✗ ${verify.message}", style = Amphora.type.mono, color = colors.danger)
                Spacer(Modifier.height(12.dp))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AmphoraButton(
                stringResource(R.string.btn_verify_files),
                onVerify,
                kind = ButtonKind.Secondary,
                icon = Icons.AutoMirrored.Outlined.FactCheck,
                enabled = verify != Load.Loading,
            )
            AmphoraButton(
                stringResource(R.string.btn_uninstall),
                onUninstall,
                kind = ButtonKind.Danger,
                icon = Icons.Outlined.DeleteOutline,
                enabled = idle,
            )
        }
    }
}

@Composable
private fun DevicePanel(device: Load<DeviceInfo>) {
    val colors = Amphora.colors
    val context = LocalContext.current
    Panel(Modifier.fillMaxWidth()) {
        when (device) {
            Load.Loading -> {
                SectionHeader(stringResource(R.string.system_section_device), tag = "Device")
                ProgressTrack(null, ticks = false, height = 4.dp)
            }
            is Load.Failed -> {
                SectionHeader(stringResource(R.string.system_section_device), tag = "Device")
                Text(device.message, style = MaterialTheme.typography.bodyMedium, color = colors.danger)
            }
            is Load.Done -> {
                val info = device.value
                val support = info.support
                SectionHeader(formatDeviceTitle(info.manufacturer, info.model), tag = "Device") {
                    when (support) {
                        Support.Supported -> StatusPill(stringResource(R.string.pill_supported), Tone.Ok)
                        is Support.Untested -> StatusPill(stringResource(R.string.pill_untested), Tone.Warn)
                        is Support.Unsupported -> StatusPill(stringResource(R.string.pill_unsupported), Tone.Danger)
                    }
                }
                val reason =
                    when (support) {
                        Support.Supported -> null
                        is Support.Untested -> support.reason(context)
                        is Support.Unsupported -> support.reason(context)
                    }
                if (reason != null) {
                    Text(
                        reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (support is Support.Unsupported) colors.danger else colors.warn,
                    )
                    Spacer(Modifier.height(10.dp))
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Readout(
                        "GPU",
                        info.adreno?.let { "Adreno $it" } ?: info.gpu?.takeIf { it.isNotBlank() } ?: "?",
                        Modifier.weight(1.3f),
                    )
                    Readout(stringResource(R.string.readout_ram), Formats.bytes(info.totalRam), Modifier.weight(1f))
                    Readout(
                        stringResource(R.string.readout_free_storage),
                        Formats.bytes(info.storageFree),
                        Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(12.dp))
                info.soc?.let { KeyValueRow("SoC", it) }
                KeyValueRow(stringResource(R.string.kv_renderer), info.gpu ?: stringResource(R.string.value_unknown))
                KeyValueRow("Android", "${info.android} · API ${info.sdk}")
                KeyValueRow(stringResource(R.string.kv_kernel), info.kernel.substringBefore('-').substringBefore(' '))
                KeyValueRow(stringResource(R.string.kv_page_size), Formats.bytes(info.pageSize))
                KeyValueRow(
                    stringResource(R.string.kv_storage),
                    "${Formats.bytes(info.storageFree)} / ${Formats.bytes(info.storageTotal)}",
                )
                KeyValueRow(stringResource(R.string.kv_abi), info.abis.joinToString(" "))
            }
        }
    }
}

@Composable
private fun PrefixPanel(prefixes: Load<PrefixOverview>, games: List<Game>, idle: Boolean, onReset: () -> Unit) {
    val colors = Amphora.colors
    Panel(Modifier.fillMaxWidth()) {
        when (prefixes) {
            Load.Loading -> {
                SectionHeader(stringResource(R.string.system_section_prefixes), tag = "Prefixes")
                ProgressTrack(null, ticks = false, height = 4.dp)
            }
            is Load.Failed -> {
                SectionHeader(stringResource(R.string.system_section_prefixes), tag = "Prefixes")
                Text(prefixes.message, style = MaterialTheme.typography.bodyMedium, color = colors.danger)
            }
            is Load.Done -> {
                val overview = prefixes.value
                val template = overview.template
                SectionHeader(stringResource(R.string.system_section_prefixes), tag = "Prefixes") {
                    if (template != null) {
                        StatusPill(stringResource(R.string.pill_template_ready), Tone.Ok)
                    } else {
                        StatusPill(stringResource(R.string.pill_no_template), Tone.Neutral)
                    }
                }
                Text(
                    stringResource(R.string.system_prefixes_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Readout(
                        stringResource(R.string.readout_prefixes),
                        overview.prefixes.count {
                            it.initialized
                        }.toString(),
                    )
                    Readout(stringResource(R.string.readout_disk_used), Formats.bytes(overview.bytes))
                    Readout("C:\\users", Formats.bytes(overview.userdataBytes))
                }
                Spacer(Modifier.height(12.dp))
                TemplateRows(template)
                if (overview.prefixes.isNotEmpty()) {
                    var showAllPrefixes by rememberSaveable { mutableStateOf(false) }
                    val maxPreview = 5
                    val shownPrefixes =
                        if (showAllPrefixes || overview.prefixes.size <= maxPreview) {
                            overview.prefixes
                        } else {
                            overview.prefixes.take(maxPreview)
                        }
                    Spacer(Modifier.height(6.dp))
                    Hairline()
                    shownPrefixes.forEach { info -> PrefixRow(info, games) }
                    if (overview.prefixes.size > maxPreview) {
                        Spacer(Modifier.height(6.dp))
                        AmphoraButton(
                            text =
                            if (showAllPrefixes) {
                                stringResource(R.string.system_prefixes_collapse)
                            } else {
                                pluralStringResource(
                                    R.plurals.system_prefixes_show_all,
                                    overview.prefixes.size,
                                    overview.prefixes.size,
                                )
                            },
                            onClick = { showAllPrefixes = !showAllPrefixes },
                            kind = ButtonKind.Ghost,
                            size = ButtonSize.Compact,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                AmphoraButton(
                    stringResource(R.string.btn_rebuild_default_prefix),
                    onReset,
                    kind = ButtonKind.Secondary,
                    icon = Icons.Outlined.RestartAlt,
                    enabled = idle && overview.default?.record != null,
                )
            }
        }
    }
}

@Composable
private fun TemplateRows(template: TemplateInfo?) {
    if (template == null) {
        KeyValueRow(
            stringResource(R.string.kv_template),
            stringResource(R.string.system_template_pending),
            mono = false,
        )
        return
    }
    val linksText = pluralStringResource(R.plurals.count_links, template.links, template.links)
    val filesText = pluralStringResource(R.plurals.count_files, template.files, template.files)
    KeyValueRow(
        stringResource(R.string.kv_template),
        "$linksText · $filesText · ${Formats.bytes(template.bytes)}",
    )
    KeyValueRow(
        stringResource(R.string.kv_built_at),
        stringResource(
            R.string.system_template_built_detail,
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(template.builtAt)),
            template.buildMillis / 1000,
        ),
        mono = false,
    )
}

/** One prefix: whose it is, what it takes, and whether the next launch rebuilds it. */
@Composable
private fun PrefixRow(info: PrefixInfo, games: List<Game>) {
    val owners = games.filter { it.prefixId == info.id }.map { it.title }
    val sep = stringResource(R.string.prefix_owner_sep)
    val toolsLabel = stringResource(R.string.prefix_owner_tools)
    val title =
        when {
            info.id == Game.DEFAULT_PREFIX && owners.isEmpty() -> toolsLabel
            info.id == Game.DEFAULT_PREFIX -> (listOf(toolsLabel) + owners).joinToString(sep)
            owners.isEmpty() -> stringResource(R.string.prefix_owner_unlisted)
            else -> owners.joinToString(sep)
        }
    val stats =
        if (info.initialized) {
            val filesText = pluralStringResource(R.plurals.count_files, info.files, info.files)
            val bytesText = Formats.bytes(info.bytes).replace(' ', '\u00A0')
            " · $bytesText · $filesText"
        } else {
            ""
        }
    val detail =
        buildString {
            append(info.id)
            append(stats)
            if (info.userdataFiles > 0) {
                val usersText = Formats.bytes(info.userdataBytes).replace(' ', '\u00A0')
                append(" · users\u00A0$usersText")
            }
        }
    ListRow(
        title,
        detail = detail,
        detailMono = true,
        trailing = {
            when {
                info.stale -> StatusPill(stringResource(R.string.pill_rebuild), Tone.Warn)
                !info.initialized -> StatusPill(stringResource(R.string.pill_not_built), Tone.Neutral)
            }
        },
    )
}

@Composable
private fun StoragePanel(granted: Boolean) {
    val colors = Amphora.colors
    val context = LocalContext.current
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.system_section_storage), tag = "Storage") {
            StatusPill(
                stringResource(if (granted) R.string.pill_granted else R.string.pill_denied),
                if (granted) Tone.Ok else Tone.Warn,
            )
        }
        Text(
            stringResource(if (granted) R.string.system_storage_granted else R.string.system_storage_denied),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
        )
        if (!granted) {
            Spacer(Modifier.height(14.dp))
            AmphoraButton(
                stringResource(R.string.btn_grant_access),
                { StorageAccess.request(context) },
                kind = ButtonKind.Primary,
                icon = Icons.Outlined.FolderOpen,
            )
        }
    }
}

@Composable
private fun LogsPanel(logs: Load<List<LogFile>>, onOpen: () -> Unit, onClear: () -> Unit) {
    val colors = Amphora.colors
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.system_section_logs), tag = "Logs")
        val list = (logs as? Load.Done)?.value.orEmpty()
        Text(
            if (list.isEmpty()) {
                stringResource(R.string.system_logs_empty)
            } else {
                pluralStringResource(
                    R.plurals.system_logs_summary,
                    list.size,
                    list.size,
                    Formats.bytes(list.sumOf { it.bytes }),
                )
            },
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AmphoraButton(
                stringResource(R.string.btn_view_logs),
                onOpen,
                kind = ButtonKind.Secondary,
                icon = Icons.AutoMirrored.Outlined.Article,
                enabled = list.isNotEmpty(),
            )
            AmphoraButton(
                stringResource(R.string.btn_clear),
                onClear,
                kind = ButtonKind.Danger,
                size = ButtonSize.Regular,
                enabled = list.isNotEmpty(),
            )
        }
    }
}

@Composable
private fun LanguagePanel() {
    val colors = Amphora.colors
    val context = LocalContext.current
    val activity = context.findActivity()
    val current = AmphoraLocale.current(context)
    val systemLabel = stringResource(R.string.lang_follow_system)
    val enLabel = stringResource(R.string.lang_english)
    val zhLabel = stringResource(R.string.lang_zh_cn)
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.system_section_language), tag = "Language")
        Text(
            stringResource(R.string.system_language_desc),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
        )
        Spacer(Modifier.height(14.dp))
        Segmented(
            options = AppLanguage.entries,
            selected = current,
            onSelect = { selected -> activity?.let { AmphoraLocale.set(it, selected) } },
            label = { option ->
                when (option) {
                    AppLanguage.System -> systemLabel
                    AppLanguage.English -> enLabel
                    AppLanguage.SimplifiedChinese -> zhLabel
                }
            },
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun AboutPanel(recipeId: String, dataDir: String, onOpenLicenses: () -> Unit) {
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.system_section_about), tag = "About")
        KeyValueRow(
            stringResource(R.string.kv_version),
            "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})" + if (BuildConfig.DEBUG) " · debug" else "",
        )
        KeyValueRow(stringResource(R.string.kv_package), BuildConfig.APPLICATION_ID)
        KeyValueRow(stringResource(R.string.kv_recipe), recipeId)
        KeyValueRow(stringResource(R.string.kv_data), dataDir)
        KeyValueRow(stringResource(R.string.kv_engine), "github.com/amphora-build/amphora-engine")
        Spacer(Modifier.height(12.dp))
        AmphoraButton(
            stringResource(R.string.system_btn_licenses),
            onClick = onOpenLicenses,
            kind = ButtonKind.Secondary,
            size = ButtonSize.Regular,
            icon = Icons.AutoMirrored.Outlined.Article,
        )
    }
}
