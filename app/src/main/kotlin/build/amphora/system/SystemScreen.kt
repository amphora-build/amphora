package build.amphora.system

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DisplaySettings
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import build.amphora.BuildConfig
import build.amphora.LocalAppGraph
import build.amphora.R
import build.amphora.library.UtilitiesPanel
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
import build.amphora.sdk.engine.RuntimeSource
import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.engine.RuntimeUpdate
import build.amphora.sdk.engine.Support
import build.amphora.sdk.engine.VerifyResult
import build.amphora.sdk.library.Game
import build.amphora.sdk.logs.LogFile
import build.amphora.sdk.session.SessionState
import build.amphora.shell.ConfirmDialog
import build.amphora.shell.Screen
import build.amphora.shell.rememberCopier
import build.amphora.shell.rememberLaunchGate
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraSwitch
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.IconAction
import build.amphora.ui.components.IconTile
import build.amphora.ui.components.InlineDisclosure
import build.amphora.ui.components.KeyValueRow
import build.amphora.ui.components.ListRow
import build.amphora.ui.components.MasonryColumns
import build.amphora.ui.components.Panel
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.Readout
import build.amphora.ui.components.SectionHeader
import build.amphora.ui.components.SectionLabel
import build.amphora.ui.components.Segmented
import build.amphora.ui.components.StatusDot
import build.amphora.ui.components.StatusPill
import build.amphora.ui.components.Tone
import build.amphora.ui.format.Formats
import build.amphora.ui.theme.Amphora
import java.text.DateFormat
import java.util.Date

@Composable
fun SystemScreen(
    onOpenGameDefaults: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenHidden: () -> Unit,
    onOpenLicenses: () -> Unit,
) {
    val graph = LocalAppGraph.current
    val model = viewModel { SystemViewModel(graph) }
    val ui by model.ui.collectAsStateWithLifecycle()
    val runtime by model.runtime.collectAsStateWithLifecycle()
    val recipe by model.recipe.collectAsStateWithLifecycle()
    val runtimeSource by model.runtimeSource.collectAsStateWithLifecycle()
    val availableUpdate by model.availableUpdate.collectAsStateWithLifecycle()
    val canRollback by model.canRollback.collectAsStateWithLifecycle()
    val session by model.session.collectAsStateWithLifecycle()
    val games by model.games.collectAsStateWithLifecycle()
    val mono by model.mono.collectAsStateWithLifecycle()
    val discoveryConfig by graph.discovery.config.collectAsStateWithLifecycle()
    var confirm by rememberSaveable { mutableStateOf<Danger?>(null) }
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    val idle = session is SessionState.Idle && !ui.busy
    val gate = rememberLaunchGate()
    var toolsExpanded by rememberSaveable { mutableStateOf(false) }
    val hiddenCount =
        remember(games, discoveryConfig) {
            games.orEmpty().count { it.hidden } + discoveryConfig.hiddenDiscoveryCount
        }

    Screen(title = stringResource(R.string.system_title)) { layout ->
        val runtimePanel: @Composable () -> Unit = {
            when (val state = runtime) {
                is RuntimeState.Ready ->
                    RuntimeReady(
                        runtime = state.runtime,
                        recipeId = recipe.id,
                        components = recipe.components,
                        source = runtimeSource,
                        availableUpdate = availableUpdate,
                        canRollback = canRollback,
                        checkingUpdates = ui.checkingUpdates,
                        verify = ui.verify,
                        idle = idle,
                        onVerify = model::verify,
                        onCheckUpdates = model::checkForRuntimeUpdates,
                        onRequestUpdate = { confirm = Danger.UpdateRuntime },
                        onRequestRollback = { confirm = Danger.RollbackRuntime },
                        onUninstall = { confirm = Danger.Uninstall },
                    )
                else ->
                    RuntimePanel(
                        state = state,
                        sideloadDir = model.sideloadDir,
                        onInstall = model::install,
                        onCancel = model::cancelInstall,
                        canRollback = canRollback && idle,
                        onRollback = { confirm = Danger.RollbackRuntime },
                    )
            }
        }
        val addonsPanel: @Composable () -> Unit = {
            recipe.mono?.let { artifact ->
                AddonsPanel(artifact, mono, idle, model::installMono) { confirm = Danger.RemoveMono }
            }
        }
        val libraryPanel: @Composable () -> Unit = {
            LibraryPanel(
                storageGranted = ui.storageAccess,
                hiddenCount = hiddenCount,
                onOpenHidden = onOpenHidden,
            )
        }
        val generalPanel: @Composable () -> Unit = {
            GeneralPanel(
                logs = ui.logs,
                recipeId = recipe.id,
                dataDir = model.dataDir.path,
                onOpenLogs = onOpenLogs,
                onOpenLicenses = onOpenLicenses,
            )
        }
        val toolsPanel: @Composable () -> Unit = {
            UtilitiesPanel(
                expanded = toolsExpanded,
                ready = runtime is RuntimeState.Ready,
                canLaunch = runtime is RuntimeState.Ready && session is SessionState.Idle,
                columns = if (layout.wide) 1 else layout.columns(232.dp),
                gate = gate,
                onToggle = { toolsExpanded = !toolsExpanded },
            )
        }
        val devicePanel: @Composable () -> Unit = { DevicePanel(ui.device) }
        val prefixPanel: @Composable () -> Unit = {
            PrefixPanel(ui.prefixes, ui.prefixesRefreshing, games.orEmpty(), idle) { confirm = Danger.ResetPrefix }
        }

        item(key = "game-defaults") { GameDefaultsPanel(onOpenGameDefaults) }
        if (layout.wide) {
            item(key = "columns") {
                // Re-pack once panels whose height depends on loading have settled; never mid-expand.
                MasonryColumns(
                    rebalanceKey = listOf(
                        ui.prefixes is Load.Done,
                        ui.device is Load.Done,
                        runtime::class,
                        recipe.mono != null,
                    ),
                ) {
                    libraryPanel()
                    runtimePanel()
                    devicePanel()
                    prefixPanel()
                    addonsPanel()
                    toolsPanel()
                    generalPanel()
                }
            }
        } else {
            item(key = "library") { libraryPanel() }
            item(key = "runtime") { runtimePanel() }
            item(key = "device") { devicePanel() }
            item(key = "prefix") { prefixPanel() }
            if (recipe.mono != null) item(key = "addons") { addonsPanel() }
            item(key = "tools") { toolsPanel() }
            item(key = "general") { generalPanel() }
        }
    }

    when (confirm) {
        Danger.Uninstall ->
            ConfirmDialog(
                title = stringResource(R.string.system_uninstall_title),
                message = stringResource(R.string.system_uninstall_body, Formats.bytes(recipe.runtime.bytes)),
                confirmLabel = stringResource(R.string.btn_uninstall),
                danger = true,
                onConfirm = model::uninstall,
                onDismiss = { confirm = null },
            )
        Danger.UpdateRuntime -> {
            val update = availableUpdate
            LaunchedEffect(update) {
                if (update == null) confirm = null
            }
            if (update != null) {
                ConfirmDialog(
                    title = stringResource(R.string.system_runtime_update_confirm_title, update.recipeId),
                    message = stringResource(
                        R.string.system_runtime_update_confirm_body,
                        Formats.bytes(update.runtime.size),
                    ),
                    confirmLabel = stringResource(R.string.system_runtime_btn_update),
                    danger = false,
                    onConfirm = model::applyRuntimeUpdate,
                    onDismiss = { confirm = null },
                )
            }
        }
        Danger.RollbackRuntime ->
            ConfirmDialog(
                title = stringResource(R.string.system_runtime_rollback_confirm_title),
                message = stringResource(R.string.system_runtime_rollback_confirm_body),
                confirmLabel = stringResource(R.string.system_runtime_btn_rollback),
                danger = false,
                onConfirm = model::rollbackRuntime,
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
                    Formats.bytes(recipe.mono?.bytes ?: 0),
                ),
                confirmLabel = stringResource(R.string.btn_remove),
                danger = true,
                onConfirm = model::removeMono,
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

private enum class Danger { Uninstall, UpdateRuntime, RollbackRuntime, ResetPrefix, RemoveMono }

/** Optional components outside the runtime; today only Wine Mono. One row, its action beside it. */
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
    Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(6.dp)) {
        Column(Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp)) {
            SectionHeader(stringResource(R.string.system_section_addons))
            Text(
                stringResource(R.string.system_addons_desc),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
            )
        }
        Spacer(Modifier.height(4.dp))
        ListRow(
            stringResource(R.string.system_mono_title, artifact.version),
            detail = stringResource(
                R.string.system_mono_detail,
                Formats.bytes(artifact.size),
                Formats.bytes(artifact.bytes),
            ),
            detailMono = true,
            leading = { IconTile(Icons.Outlined.Extension) },
            trailing = {
                when (state) {
                    is AddonState.Installed -> {
                        StatusPill(stringResource(R.string.pill_installed), Tone.Ok)
                        IconAction(
                            Icons.Outlined.DeleteOutline,
                            stringResource(R.string.btn_remove),
                            onRemove,
                            enabled = idle,
                        )
                    }
                    is AddonState.Downloading, is AddonState.Installing ->
                        StatusPill(stringResource(R.string.pill_installing), Tone.Accent, pulse = true)
                    is AddonState.NotInstalled, is AddonState.Failed ->
                        AmphoraButton(
                            stringResource(
                                if (state is AddonState.Failed) R.string.btn_retry else R.string.btn_install,
                            ),
                            onInstall,
                            kind = ButtonKind.Primary,
                            size = ButtonSize.Compact,
                            icon = Icons.Outlined.Download,
                        )
                    AddonState.Unavailable, AddonState.Checking -> Unit
                }
            },
        )
        Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 6.dp)) {
            when (state) {
                is AddonState.Downloading -> ProgressTrack(state.progress, ticks = false, height = 4.dp)
                is AddonState.Installing -> ProgressTrack(null, ticks = false, height = 4.dp)
                is AddonState.Failed ->
                    Text(state.error.message(context), style = Amphora.type.monoSmall, color = colors.danger)
                else -> Unit
            }
        }
    }
}

/** One label column for every fact on this page, so values line up panel to panel. */
private val SYSTEM_LABEL_WIDTH = 112.dp

@Composable
private fun RuntimeReady(
    runtime: InstalledRuntime,
    recipeId: String,
    components: Set<Component>,
    source: RuntimeSource,
    availableUpdate: RuntimeUpdate?,
    canRollback: Boolean,
    checkingUpdates: Boolean,
    verify: build.amphora.system.Load<VerifyResult>?,
    idle: Boolean,
    onVerify: () -> Unit,
    onCheckUpdates: () -> Unit,
    onRequestUpdate: () -> Unit,
    onRequestRollback: () -> Unit,
    onUninstall: () -> Unit,
) {
    val colors = Amphora.colors
    val manifest = runtime.manifest
    var details by rememberSaveable { mutableStateOf(false) }
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.system_section_runtime)) {
            StatusPill(stringResource(R.string.pill_ready), Tone.Ok)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Readout("Wine", manifest.wine.version)
            Readout(stringResource(R.string.game_readout_size), Formats.bytes(manifest.bytes))
            Readout(stringResource(R.string.readout_files), manifest.files.toString())
            Readout(stringResource(R.string.kv_recipe), recipeId)
        }
        if (availableUpdate != null) {
            Spacer(Modifier.height(14.dp))
            Hairline()
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StatusDot(Tone.Accent, size = 8.dp)
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.system_runtime_update_available, availableUpdate.recipeId),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.text,
                    )
                    val notes = availableUpdate.notes?.trim().orEmpty()
                    Text(
                        if (notes.isNotEmpty()) {
                            stringResource(
                                R.string.system_runtime_update_detail_notes,
                                Formats.bytes(availableUpdate.runtime.size),
                                notes,
                            )
                        } else {
                            stringResource(
                                R.string.system_runtime_update_detail,
                                Formats.bytes(availableUpdate.runtime.size),
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                    )
                }
                AmphoraButton(
                    stringResource(R.string.system_runtime_btn_update),
                    onRequestUpdate,
                    kind = ButtonKind.Primary,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.Download,
                    enabled = idle,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AmphoraButton(
                stringResource(R.string.btn_verify_files),
                onVerify,
                kind = ButtonKind.Secondary,
                size = ButtonSize.Compact,
                icon = Icons.AutoMirrored.Outlined.FactCheck,
                enabled = verify != Load.Loading && idle,
            )
            AmphoraButton(
                stringResource(
                    if (checkingUpdates) {
                        R.string.system_runtime_checking_updates
                    } else {
                        R.string.system_runtime_check_updates
                    },
                ),
                onCheckUpdates,
                kind = ButtonKind.Ghost,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.Refresh,
                enabled = !checkingUpdates && idle,
            )
            if (canRollback) {
                AmphoraButton(
                    stringResource(R.string.system_runtime_btn_rollback),
                    onRequestRollback,
                    kind = ButtonKind.Ghost,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.RestartAlt,
                    enabled = idle,
                )
            }
        }
        when (verify) {
            null -> Unit
            Load.Loading -> {
                Spacer(Modifier.height(10.dp))
                ProgressTrack(null, ticks = false, height = 4.dp, modifier = Modifier.fillMaxWidth())
            }
            is Load.Done -> {
                Spacer(Modifier.height(8.dp))
                Text(
                    verify.value.detail,
                    style = Amphora.type.monoSmall,
                    color = if (verify.value.ok) colors.ok else colors.danger,
                )
            }
            is Load.Failed -> {
                Spacer(Modifier.height(8.dp))
                Text(
                    verify.message,
                    style = Amphora.type.monoSmall,
                    color = colors.danger,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        InlineDisclosure(
            stringResource(R.string.system_runtime_details),
            expanded = details,
            onToggle = { details = !details },
        ) {
            KeyValueRow(
                stringResource(R.string.system_runtime_source_label),
                stringResource(
                    when (source) {
                        RuntimeSource.Bundled -> R.string.system_runtime_source_bundled
                        RuntimeSource.Channel -> R.string.system_runtime_source_channel
                    },
                ),
                labelWidth = SYSTEM_LABEL_WIDTH,
            )
            KeyValueRow(
                stringResource(R.string.kv_commit),
                Formats.shortHash(manifest.wine.commit),
                labelWidth = SYSTEM_LABEL_WIDTH,
            )
            KeyValueRow(
                stringResource(R.string.kv_upstream),
                manifest.wine.upstreamTag,
                labelWidth = SYSTEM_LABEL_WIDTH,
            )
            KeyValueRow(
                stringResource(R.string.game_kv_arch),
                manifest.wine.archs.joinToString(" · "),
                labelWidth = SYSTEM_LABEL_WIDTH,
            )
            manifest.fex?.let {
                KeyValueRow("FEX", formatComponentVersion(it.version, it.commit), labelWidth = SYSTEM_LABEL_WIDTH)
            }
            manifest.dxvk?.let {
                KeyValueRow("DXVK", formatComponentVersion(it.version, it.commit), labelWidth = SYSTEM_LABEL_WIDTH)
            }
            manifest.vkd3d?.let {
                KeyValueRow(
                    "vkd3d-proton",
                    formatComponentVersion(it.version, it.commit),
                    labelWidth = SYSTEM_LABEL_WIDTH,
                )
            }
            manifest.mesa?.let {
                KeyValueRow(
                    stringResource(R.string.kv_gpu_driver),
                    "Turnip · Mesa ${it.version}",
                    labelWidth = SYSTEM_LABEL_WIDTH,
                )
            }
            manifest.media?.let {
                KeyValueRow(
                    stringResource(Component.Media.labelRes),
                    "GStreamer ${it.gstreamerVersion} · FFmpeg ${it.ffmpegVersion}",
                    labelWidth = SYSTEM_LABEL_WIDTH,
                )
            }
            KeyValueRow(
                stringResource(R.string.kv_abi),
                "${manifest.abi} · API ${manifest.minSdk}+",
                labelWidth = SYSTEM_LABEL_WIDTH,
            )
            Spacer(Modifier.height(10.dp))
            SectionLabel(stringResource(R.string.system_recipe_components))
            Spacer(Modifier.height(8.dp))
            val shipped = Component.entries.filter { it in components }.map { stringResource(it.labelRes) }
            val planned =
                Component.entries.filter {
                    it !in components
                }.map { "${stringResource(it.labelRes)} (${it.milestone})" }
            Text(shipped.joinToString("  ·  "), style = Amphora.type.monoSmall, color = colors.textMuted)
            if (planned.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(planned.joinToString("  ·  "), style = Amphora.type.monoSmall, color = colors.textFaint)
            }
            Spacer(Modifier.height(14.dp))
            AmphoraButton(
                stringResource(R.string.system_btn_uninstall_runtime),
                onUninstall,
                kind = ButtonKind.Danger,
                size = ButtonSize.Compact,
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
                SectionHeader(stringResource(R.string.system_section_device))
                ProgressTrack(null, ticks = false, height = 4.dp)
            }
            is Load.Failed -> {
                SectionHeader(stringResource(R.string.system_section_device))
                Text(device.message, style = MaterialTheme.typography.bodyMedium, color = colors.danger)
            }
            is Load.Done -> {
                val info = device.value
                val support = info.support
                SectionHeader(formatDeviceTitle(info.manufacturer, info.model)) {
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
                Spacer(Modifier.height(8.dp))
                var details by rememberSaveable { mutableStateOf(false) }
                InlineDisclosure(
                    stringResource(R.string.system_device_details),
                    expanded = details,
                    onToggle = { details = !details },
                ) {
                    info.soc?.let { KeyValueRow("SoC", it, labelWidth = SYSTEM_LABEL_WIDTH) }
                    KeyValueRow(
                        stringResource(R.string.kv_renderer),
                        info.gpu ?: stringResource(R.string.value_unknown),
                        labelWidth = SYSTEM_LABEL_WIDTH,
                    )
                    KeyValueRow("Android", "${info.android} · API ${info.sdk}", labelWidth = SYSTEM_LABEL_WIDTH)
                    KeyValueRow(
                        stringResource(R.string.kv_kernel),
                        info.kernel.substringBefore('-').substringBefore(' '),
                        labelWidth = SYSTEM_LABEL_WIDTH,
                    )
                    KeyValueRow(
                        stringResource(R.string.kv_page_size),
                        Formats.bytes(info.pageSize),
                        labelWidth = SYSTEM_LABEL_WIDTH,
                    )
                    KeyValueRow(
                        stringResource(R.string.kv_storage),
                        "${Formats.bytes(info.storageFree)} / ${Formats.bytes(info.storageTotal)}",
                        labelWidth = SYSTEM_LABEL_WIDTH,
                    )
                    KeyValueRow(
                        stringResource(R.string.kv_abi),
                        info.abis.joinToString(" "),
                        labelWidth = SYSTEM_LABEL_WIDTH,
                    )
                }
            }
        }
    }
}

@Composable
private fun PrefixPanel(
    prefixes: Load<PrefixOverview>,
    refreshing: Boolean,
    games: List<Game>,
    idle: Boolean,
    onReset: () -> Unit,
) {
    val colors = Amphora.colors
    // Last known numbers stay up, dimmed, while a re-measure runs; a quick one barely shows.
    val staleAlpha by animateFloatAsState(if (refreshing) 0.5f else 1f, tween(240), label = "prefixStale")
    Panel(Modifier.fillMaxWidth()) {
        when (prefixes) {
            Load.Loading -> {
                // Same skeleton as the loaded card (pill, blurb, readouts) so the panel never collapses
                // to a hairline while dozens of prefixes are being measured.
                SectionHeader(stringResource(R.string.system_section_prefixes)) {
                    StatusPill(stringResource(R.string.pill_checking), Tone.Neutral, pulse = true)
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
                    Readout(stringResource(R.string.readout_prefixes), "—")
                    Readout(stringResource(R.string.readout_disk_used), "—")
                    Readout(stringResource(R.string.readout_userdata), "—")
                }
                Spacer(Modifier.height(14.dp))
                ProgressTrack(null, ticks = false, height = 3.dp)
            }
            is Load.Failed -> {
                SectionHeader(stringResource(R.string.system_section_prefixes))
                Text(prefixes.message, style = MaterialTheme.typography.bodyMedium, color = colors.danger)
            }
            is Load.Done -> {
                val overview = prefixes.value
                val template = overview.template
                SectionHeader(stringResource(R.string.system_section_prefixes)) {
                    when {
                        refreshing -> StatusPill(stringResource(R.string.pill_checking), Tone.Neutral, pulse = true)
                        template != null -> StatusPill(stringResource(R.string.pill_template_ready), Tone.Ok)
                        else -> StatusPill(stringResource(R.string.pill_no_template), Tone.Neutral)
                    }
                }
                Text(
                    stringResource(R.string.system_prefixes_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    modifier = Modifier.graphicsLayer { alpha = staleAlpha },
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
                    Readout(stringResource(R.string.readout_userdata), Formats.bytes(overview.userdataBytes))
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
            labelWidth = SYSTEM_LABEL_WIDTH,
        )
        return
    }
    val linksText = pluralStringResource(R.plurals.count_links, template.links, template.links)
    val filesText = pluralStringResource(R.plurals.count_files, template.files, template.files)
    KeyValueRow(
        stringResource(R.string.kv_template),
        "$linksText · $filesText · ${Formats.bytes(template.bytes)}",
        labelWidth = SYSTEM_LABEL_WIDTH,
    )
    KeyValueRow(
        stringResource(R.string.kv_built_at),
        stringResource(
            R.string.system_template_built_detail,
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(template.builtAt)),
            template.buildMillis / 1000,
        ),
        mono = false,
        labelWidth = SYSTEM_LABEL_WIDTH,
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
                info.stale -> StatusPill(stringResource(R.string.pill_rebuild), Tone.Info)
                !info.initialized -> StatusPill(stringResource(R.string.pill_not_built), Tone.Neutral)
            }
        },
    )
}

/**
 * The engine's per-game defaults (the global SettingsCatalog layer), first in Settings: it is the
 * one thing here a player tunes on purpose; everything below is the machine's state.
 */
@Composable
private fun GameDefaultsPanel(onOpen: () -> Unit) {
    val colors = Amphora.colors
    Panel(Modifier.fillMaxWidth(), onClick = onOpen, contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            IconTile(Icons.Outlined.DisplaySettings, tint = colors.accent)
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.system_game_defaults_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.text,
                )
                Text(
                    stringResource(R.string.system_game_defaults_detail),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = colors.textMuted)
        }
    }
}

/** Everything that is a place to go or a single choice: one calm list instead of five panels. */
@Composable
private fun LibraryPanel(storageGranted: Boolean, hiddenCount: Int, onOpenHidden: () -> Unit) {
    val context = LocalContext.current
    val colors = Amphora.colors
    val chevron: @Composable RowScope.() -> Unit = {
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = colors.textFaint)
    }
    Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(6.dp)) {
        SectionHeader(
            stringResource(R.string.system_section_library),
            Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp),
        )
        ListRow(
            stringResource(R.string.system_section_storage),
            detail = stringResource(
                if (storageGranted) R.string.system_storage_granted else R.string.system_storage_denied,
            ),
            leading = { IconTile(Icons.Outlined.FolderOpen) },
            trailing = {
                if (storageGranted) {
                    StatusPill(stringResource(R.string.pill_granted), Tone.Ok)
                } else {
                    AmphoraButton(
                        stringResource(R.string.btn_grant_access),
                        { StorageAccess.request(context) },
                        kind = ButtonKind.Primary,
                        size = ButtonSize.Compact,
                    )
                }
            },
        )
        Hairline()
        ListRow(
            stringResource(R.string.system_hidden_title),
            detail =
            if (hiddenCount > 0) {
                pluralStringResource(R.plurals.system_hidden_count, hiddenCount, hiddenCount)
            } else {
                stringResource(R.string.system_hidden_none)
            },
            leading = { IconTile(Icons.Outlined.VisibilityOff) },
            trailing = chevron,
            onClick = onOpenHidden,
        )
        Hairline()
        AutoArtworkRow()
    }
}

@Composable
private fun GeneralPanel(
    logs: Load<List<LogFile>>,
    recipeId: String,
    dataDir: String,
    onOpenLogs: () -> Unit,
    onOpenLicenses: () -> Unit,
) {
    val colors = Amphora.colors
    val context = LocalContext.current
    val logList = (logs as? Load.Done)?.value.orEmpty()
    val chevron: @Composable RowScope.() -> Unit = {
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = colors.textFaint)
    }
    var notifGranted by remember { mutableStateOf(hasNotificationPermission(context)) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notifGranted = granted || hasNotificationPermission(context)
        // Denied with no rationale means Android will not ask again: only the settings page can grant it.
        val activity = context.findActivity()
        if (!notifGranted && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)
        ) {
            openNotificationSettings(context)
        }
    }
    LifecycleResumeEffect(context) {
        notifGranted = hasNotificationPermission(context)
        onPauseOrDispose {}
    }

    Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(6.dp)) {
        SectionHeader(
            stringResource(R.string.system_section_general),
            Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp),
        )
        ListRow(
            stringResource(R.string.system_section_logs),
            detail =
            if (logs is Load.Loading) {
                stringResource(R.string.system_logs_checking)
            } else if (logList.isEmpty()) {
                stringResource(R.string.system_logs_empty)
            } else {
                pluralStringResource(
                    R.plurals.system_logs_summary,
                    logList.size,
                    logList.size,
                    Formats.bytes(logList.sumOf { it.bytes }),
                )
            },
            leading = { IconTile(Icons.AutoMirrored.Outlined.Article) },
            trailing = chevron,
            // Always open: the logs screen has its own empty state, and a dead chevron reads as broken.
            onClick = onOpenLogs,
        )
        Hairline()
        LanguageRow()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Hairline()
            ListRow(
                stringResource(R.string.system_notifications_title),
                detail = stringResource(
                    if (notifGranted) R.string.system_notifications_granted else R.string.system_notifications_denied,
                ),
                leading = { IconTile(Icons.Outlined.NotificationsNone) },
                trailing = {
                    if (notifGranted) {
                        StatusPill(stringResource(R.string.pill_granted), Tone.Ok)
                    } else {
                        AmphoraButton(
                            stringResource(R.string.library_readiness_allow),
                            { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                            kind = ButtonKind.Secondary,
                            size = ButtonSize.Compact,
                        )
                    }
                },
            )
        }
        Hairline()
        BackgroundLimitsRow()
        Hairline()
        ListRow(
            stringResource(R.string.system_btn_licenses),
            leading = { IconTile(Icons.Outlined.Gavel) },
            trailing = chevron,
            onClick = onOpenLicenses,
        )
        Hairline()
        AboutRow(recipeId, dataDir)
    }
}

private fun openNotificationSettings(context: Context) {
    val intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private fun openBatteryOptimizationSettings(context: Context) {
    val intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private fun openDeveloperOptions(context: Context) {
    val devIntent =
        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { context.startActivity(devIntent) }.isFailure) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_DEVICE_INFO_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

private fun isBatteryUnrestricted(context: Context): Boolean = runCatching {
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
}.getOrDefault(false)

private const val PHANTOM_ADB_CMD =
    "adb shell \"/system/bin/device_config put activity_manager " +
        "max_phantom_processes 2147483647\""

@Composable
private fun BackgroundLimitsRow() {
    val colors = Amphora.colors
    val context = LocalContext.current
    val copy = rememberCopier()
    var unrestricted by remember { mutableStateOf(isBatteryUnrestricted(context)) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val copyLabel = stringResource(R.string.system_battery_adb_label)
    LifecycleResumeEffect(context) {
        unrestricted = isBatteryUnrestricted(context)
        onPauseOrDispose {}
    }
    Column(Modifier.fillMaxWidth()) {
        ListRow(
            stringResource(R.string.system_battery_title),
            detail = stringResource(
                if (unrestricted) {
                    R.string.system_battery_unrestricted_desc
                } else {
                    R.string.system_battery_restricted_desc
                },
            ),
            leading = { IconTile(Icons.Outlined.BatterySaver) },
            trailing = {
                if (unrestricted) {
                    StatusPill(stringResource(R.string.system_battery_unrestricted), Tone.Ok)
                } else {
                    AmphoraButton(
                        stringResource(R.string.system_btn_open_settings),
                        { openBatteryOptimizationSettings(context) },
                        kind = ButtonKind.Secondary,
                        size = ButtonSize.Compact,
                    )
                }
            },
        )
        InlineDisclosure(
            stringResource(R.string.system_battery_disclosure),
            expanded = expanded,
            onToggle = { expanded = !expanded },
            modifier = Modifier.padding(start = 54.dp, end = 10.dp, bottom = 6.dp),
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                Text(
                    stringResource(R.string.system_battery_phantom_api34),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
                Spacer(Modifier.height(6.dp))
                AmphoraButton(
                    stringResource(R.string.session_btn_dev_options),
                    { openDeveloperOptions(context) },
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.Compact,
                )
            } else {
                Text(
                    stringResource(R.string.system_battery_phantom_api31),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    PHANTOM_ADB_CMD,
                    style = Amphora.type.monoSmall,
                    color = colors.text,
                )
                Spacer(Modifier.height(6.dp))
                AmphoraButton(
                    stringResource(R.string.btn_copy),
                    { copy(copyLabel, PHANTOM_ADB_CMD) },
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.ContentCopy,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.system_battery_warning),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textFaint,
            )
        }
    }
}

private fun hasNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

@Composable
private fun LanguageRow() {
    val colors = Amphora.colors
    val context = LocalContext.current
    val activity = context.findActivity()
    val current = AmphoraLocale.current(context)
    val systemLabel = stringResource(R.string.lang_follow_system)
    val enLabel = stringResource(R.string.lang_english)
    val zhLabel = stringResource(R.string.lang_zh_cn)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        IconTile(Icons.Outlined.Translate)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column {
                Text(
                    stringResource(R.string.system_section_language),
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.text,
                )
                Text(
                    stringResource(R.string.system_language_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
            }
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
}

@Composable
private fun AutoArtworkRow() {
    val graph = LocalAppGraph.current
    val enabled by graph.prefs.autoFetchArtwork.collectAsStateWithLifecycle()
    ListRow(
        stringResource(R.string.system_auto_artwork_title),
        detail = stringResource(R.string.system_auto_artwork_desc),
        leading = { IconTile(Icons.Outlined.Image) },
        // One focus stop: the row toggles; the switch only shows the state.
        trailing = {
            AmphoraSwitch(
                checked = enabled,
                onCheckedChange = null,
                modifier = Modifier.focusProperties { canFocus = false },
            )
        },
        onClick = { graph.prefs.setAutoFetchArtwork(!enabled) },
    )
}

@Composable
private fun AboutRow(recipeId: String, dataDir: String) {
    var details by rememberSaveable { mutableStateOf(false) }
    val version =
        "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})" + if (BuildConfig.DEBUG) " · debug" else ""
    Column(Modifier.fillMaxWidth()) {
        ListRow(
            stringResource(R.string.system_section_about),
            detail = "Amphora $version",
            detailMono = true,
            leading = { IconTile(Icons.Outlined.Info) },
        )
        InlineDisclosure(
            stringResource(R.string.system_about_details),
            expanded = details,
            onToggle = { details = !details },
            modifier = Modifier.padding(start = 54.dp, end = 10.dp, bottom = 6.dp),
        ) {
            KeyValueRow(
                stringResource(R.string.kv_package),
                BuildConfig.APPLICATION_ID,
                labelWidth = SYSTEM_LABEL_WIDTH,
            )
            KeyValueRow(stringResource(R.string.kv_recipe), recipeId, labelWidth = SYSTEM_LABEL_WIDTH)
            KeyValueRow(stringResource(R.string.kv_data), dataDir, labelWidth = SYSTEM_LABEL_WIDTH)
            KeyValueRow(
                stringResource(R.string.kv_engine),
                "github.com/amphora-build/amphora-engine",
                labelWidth = SYSTEM_LABEL_WIDTH,
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
