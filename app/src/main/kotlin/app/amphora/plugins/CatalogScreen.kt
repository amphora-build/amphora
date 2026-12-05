package app.amphora.plugins

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.amphora.LocalAppGraph
import app.amphora.Message
import app.amphora.R
import app.amphora.plugin.SourceGame
import app.amphora.plugin.host.HandshakeResult
import app.amphora.shell.AmphoraDialog
import app.amphora.shell.Screen
import app.amphora.ui.components.AmphoraButton
import app.amphora.ui.components.ButtonKind
import app.amphora.ui.components.ButtonSize
import app.amphora.ui.components.Chip
import app.amphora.ui.components.EmptyState
import app.amphora.ui.components.Hairline
import app.amphora.ui.components.IconTile
import app.amphora.ui.components.ListRow
import app.amphora.ui.components.Panel
import app.amphora.ui.components.ProgressTrack
import app.amphora.ui.components.Readout
import app.amphora.ui.components.SectionHeader
import app.amphora.ui.components.SectionLabel
import app.amphora.ui.components.StatusPill
import app.amphora.ui.components.Tag
import app.amphora.ui.components.Tone
import app.amphora.ui.components.panelSlice
import app.amphora.ui.format.Formats
import app.amphora.ui.theme.Amphora

/**
 * One enabled plugin: its setup state, its catalog page by page, and its installs. Setup runs in
 * the plugin's own activity (the handshake's verified `setupIntent`); on return the plugin is
 * asked again where things stand.
 */
@Composable
fun CatalogScreen(pluginId: String, onBack: () -> Unit, onOpenGame: (String) -> Unit) {
    val graph = LocalAppGraph.current
    val model = viewModel(key = "catalog:$pluginId") { CatalogViewModel(graph, pluginId) }
    val ui by model.ui.collectAsStateWithLifecycle()
    val plugin by model.plugin.collectAsStateWithLifecycle()
    val installs by model.installs.collectAsStateWithLifecycle()
    val detail by model.detail.collectAsStateWithLifecycle()
    val setup = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        model.onSetupReturned()
    }
    val openSetup = { intent: PendingIntent ->
        try {
            setup.launch(IntentSenderRequest.Builder(intent).build(), setupOptions())
        } catch (e: RuntimeException) {
            graph.messages.show(
                graph.string(R.string.catalog_setup_failed, e.message ?: e.javaClass.simpleName),
                Message.Tone.Error,
            )
        }
    }
    val connected = ui.connection as? CatalogConnection.Connected
    val info = connected?.handshake?.info
    val name = plugin?.displayName?.ifBlank { null } ?: info?.displayName ?: pluginId

    Screen(
        title = name,
        overline = "Source",
        subtitle = info?.accountName?.let { stringResource(R.string.catalog_account, it) } ?: plugin?.packageName,
        onBack = onBack,
        actions = {
            val intent = info?.setupIntent
            if (intent != null && !connected.handshake.needsSetup) {
                AmphoraButton(
                    stringResource(R.string.btn_setup),
                    { openSetup(intent) },
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.Settings,
                )
            }
            AmphoraButton(
                stringResource(R.string.btn_refresh),
                { if (connected != null && !connected.handshake.needsSetup) model.reload() else model.connect() },
                kind = ButtonKind.Secondary,
                size = ButtonSize.Compact,
                icon = Icons.Outlined.Refresh,
                enabled = !ui.loading && ui.connection != CatalogConnection.Connecting,
            )
        },
    ) {
        val active = installs.installs
        if (active.isNotEmpty()) {
            item(key = "installs") {
                Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(8.dp)) {
                    SectionHeader(
                        stringResource(R.string.plugins_section_installs),
                        Modifier.padding(horizontal = 10.dp),
                        tag = "Installs",
                    )
                    active.forEachIndexed { index, install ->
                        if (index > 0) Hairline()
                        InstallRow(
                            install = install,
                            title = installs.games.firstOrNull { it.id == install.gameId }?.title
                                ?: ui.games.firstOrNull { it.sourceGameId == install.sourceGameId }?.title
                                ?: install.sourceGameId,
                            source = name,
                            onControl = { model.control(install, it) },
                            onRetry = { model.retry(install) },
                            onOpenGame = onOpenGame,
                        )
                    }
                }
            }
        }
        when (val connection = ui.connection) {
            CatalogConnection.Connecting ->
                item(key = "state") {
                    Panel(Modifier.fillMaxWidth()) {
                        SectionHeader(stringResource(R.string.catalog_connecting, name), tag = "Binding")
                        ProgressTrack(null, ticks = false, height = 4.dp)
                    }
                }
            CatalogConnection.Unavailable ->
                item(key = "state") {
                    Problem(
                        stringResource(R.string.catalog_unavailable_title),
                        stringResource(R.string.catalog_unavailable_detail),
                        model::connect,
                    )
                }
            is CatalogConnection.Failed ->
                item(key = "state") {
                    Problem(stringResource(R.string.catalog_failed_title), connection.message, model::connect)
                }
            is CatalogConnection.Connected ->
                if (connection.handshake.needsSetup) {
                    item(key = "state") { NeedsSetup(connection.handshake, openSetup) }
                } else {
                    catalog(ui, installs, connection.canInstall, model)
                }
        }
    }

    detail?.let { current ->
        GameDialog(
            detail = current,
            installs = installs,
            canInstall = connected?.canInstall == true,
            cover = { model.cover(it) },
            onInstall = model::install,
            onRetry = { model.openGame(current.sourceGameId) },
            onDismiss = model::closeGame,
        )
    }
}

/**
 * Android 14+ only lets the plugin's setup activity start from its PendingIntent when Amphora, the
 * visible sender, lends its foreground; the host already checked the plugin created the intent.
 */
@SuppressLint("WrongConstant")
private fun setupOptions(): ActivityOptionsCompat {
    val options = ActivityOptionsCompat.makeBasic()
    when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA ->
            options.setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE,
            )
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
            @Suppress("DEPRECATION")
            options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
    }
    return options
}

@Composable
private fun Problem(title: String, detail: String, onRetry: () -> Unit) {
    Panel(Modifier.fillMaxWidth()) {
        EmptyState(
            Icons.Outlined.CloudOff,
            title,
            detail = detail,
            action = {
                AmphoraButton(
                    stringResource(R.string.btn_retry),
                    onRetry,
                    kind = ButtonKind.Secondary,
                    icon = Icons.Outlined.Refresh,
                )
            },
        )
    }
}

@Composable
private fun NeedsSetup(handshake: HandshakeResult, onSetup: (PendingIntent) -> Unit) {
    val colors = Amphora.colors
    val intent = handshake.info.setupIntent
    Panel(Modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.catalog_setup_title), tag = "Setup") {
            StatusPill(stringResource(R.string.pill_needs_setup), Tone.Warn)
        }
        Text(
            handshake.info.setupHint?.takeIf { it.isNotBlank() } ?: stringResource(R.string.catalog_setup_default_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textMuted,
        )
        if (handshake.setupIntentRejected) {
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.catalog_setup_rejected),
                style = MaterialTheme.typography.bodySmall,
                color = colors.danger,
            )
        }
        if (intent != null) {
            Spacer(Modifier.height(14.dp))
            AmphoraButton(
                stringResource(R.string.btn_open_setup),
                { onSetup(intent) },
                kind = ButtonKind.Primary,
                icon = Icons.Outlined.Settings,
            )
        }
    }
}

private fun LazyListScope.catalog(
    ui: CatalogUi,
    installs: CatalogInstalls,
    canInstall: Boolean,
    model: CatalogViewModel,
) {
    item(key = "catalog-header") {
        SectionHeader(stringResource(R.string.catalog_section_games), tag = "Catalog") {
            if (ui.loaded) Tag(ui.games.size.toString() + if (ui.nextPageToken != null) "+" else "")
        }
    }
    if (ui.loaded && ui.games.isEmpty() && ui.pageError == null) {
        item(key = "catalog-empty") {
            Panel(Modifier.fillMaxWidth()) {
                EmptyState(Icons.Outlined.SportsEsports, stringResource(R.string.catalog_empty_title))
            }
        }
    }
    val rows = ui.games.size
    ui.games.forEachIndexed { at, game ->
        item(key = "game:${game.sourceGameId}", contentType = "game") {
            val colors = Amphora.colors
            Column(
                Modifier
                    .fillMaxWidth()
                    .panelSlice(first = at == 0, last = at == rows - 1, fill = colors.surface, edge = colors.hairline)
                    .padding(horizontal = 6.dp)
                    .padding(top = if (at == 0) 6.dp else 0.dp, bottom = if (at == rows - 1) 6.dp else 0.dp),
            ) {
                if (at > 0) Hairline()
                GameRow(
                    game = game,
                    installed = installs.managed.containsKey(game.sourceGameId),
                    installing = installs.activeFor(game.sourceGameId) != null,
                    cover = { model.cover(it) },
                    onClick = if (game.unsupportedReason == null) {
                        { model.openGame(game.sourceGameId) }
                    } else {
                        null
                    },
                )
            }
        }
    }
    item(key = "catalog-footer") {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            when {
                ui.loading -> ProgressTrack(null, ticks = false, height = 4.dp)
                ui.pageError != null -> {
                    Text(
                        "✗ ${ui.pageError}",
                        style = Amphora.type.mono,
                        color = Amphora.colors.danger,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    AmphoraButton(
                        stringResource(R.string.btn_retry),
                        model::retryPage,
                        kind = ButtonKind.Secondary,
                        icon = Icons.Outlined.Refresh,
                    )
                }
                ui.nextPageToken != null ->
                    AmphoraButton(stringResource(R.string.btn_load_more), model::loadMore, kind = ButtonKind.Secondary)
            }
            if (!canInstall && ui.loaded) {
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.catalog_no_install),
                    style = MaterialTheme.typography.bodySmall,
                    color = Amphora.colors.textMuted,
                )
            }
        }
    }
}

@Composable
private fun Cover(sourceGameId: String, load: suspend (String) -> ImageBitmap?, size: Dp) {
    val bitmap by produceState<ImageBitmap?>(null, sourceGameId) {
        value = load(sourceGameId)
    }
    val image = bitmap
    if (image == null) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) { IconTile(Icons.Outlined.SportsEsports) }
    } else {
        Image(
            image,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size).clip(MaterialTheme.shapes.small),
        )
    }
}

@Composable
private fun GameRow(
    game: SourceGame,
    installed: Boolean,
    installing: Boolean,
    cover: suspend (String) -> ImageBitmap?,
    onClick: (() -> Unit)?,
) {
    val unsupported = game.unsupportedReason
    val detail =
        unsupported?.let { stringResource(R.string.catalog_unsupported, it) }
            ?: listOfNotNull(
                game.developer?.takeIf { it.isNotBlank() },
                game.version?.takeIf { it.isNotBlank() },
                game.sizeBytes.takeIf { it > 0 }?.let(Formats::bytes),
            ).joinToString(" · ").ifEmpty { null }
    ListRow(
        game.title.orEmpty().ifBlank { game.sourceGameId },
        modifier = Modifier.alpha(if (unsupported != null) 0.5f else 1f),
        detail = detail,
        leading = { Cover(game.sourceGameId, cover, 40.dp) },
        trailing = {
            when {
                installing -> StatusPill(stringResource(R.string.pill_installing), Tone.Accent, pulse = true)
                installed -> StatusPill(stringResource(R.string.pill_installed), Tone.Ok)
                unsupported != null -> StatusPill(stringResource(R.string.pill_unsupported), Tone.Neutral)
            }
        },
        onClick = onClick,
    )
}

/** A game's variants and the one install action that fits what is on the device. */
@Composable
private fun GameDialog(
    detail: GameDetail,
    installs: CatalogInstalls,
    canInstall: Boolean,
    cover: suspend (String) -> ImageBitmap?,
    onInstall: (SourceGame, String, Boolean) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = Amphora.colors
    val game = (detail as? GameDetail.Ready)?.game
    val managed = installs.managed[detail.sourceGameId]
    val active = installs.activeFor(detail.sourceGameId)
    val variants = game?.variants.orEmpty().filterNotNull()
    var picked by rememberSaveable(detail.sourceGameId) { mutableStateOf<String?>(null) }
    val variant = variants.firstOrNull { it.id == picked } ?: game?.let { preferredVariant(it, managed) }
    val action = variant?.let { variantAction(managed, it) }
    AmphoraDialog(
        title = game?.title?.ifBlank { null } ?: detail.sourceGameId,
        overline = game?.developer,
        onDismiss = onDismiss,
        actions = {
            AmphoraButton(stringResource(R.string.btn_close), onDismiss, kind = ButtonKind.Ghost)
            if (detail is GameDetail.Failed) {
                AmphoraButton(stringResource(R.string.btn_retry), onRetry, kind = ButtonKind.Secondary)
            }
            if (game != null && variant != null && action != null && canInstall && active == null &&
                game.unsupportedReason == null
            ) {
                AmphoraButton(
                    stringResource(
                        when (action) {
                            VariantAction.Install -> R.string.btn_install
                            VariantAction.Update -> R.string.btn_update
                            VariantAction.Verify -> R.string.btn_verify_files
                        },
                    ),
                    { onInstall(game, variant.id, action == VariantAction.Verify) },
                    kind = if (action == VariantAction.Verify) ButtonKind.Secondary else ButtonKind.Primary,
                    icon = Icons.Outlined.Download,
                )
            }
        },
    ) {
        when (detail) {
            is GameDetail.Loading -> ProgressTrack(null, ticks = false, height = 4.dp)
            is GameDetail.Failed ->
                Text("✗ ${detail.message}", style = Amphora.type.mono, color = colors.danger)
            is GameDetail.Ready -> Column {
                val ready = detail.game
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Cover(ready.sourceGameId, cover, 64.dp)
                    Spacer(Modifier.width(16.dp))
                    FlowRow(
                        Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Readout(
                            stringResource(R.string.game_readout_size),
                            Formats.bytes(variant?.sizeBytes ?: ready.sizeBytes),
                        )
                        ready.version?.takeIf { it.isNotBlank() }?.let {
                            Readout(stringResource(R.string.catalog_readout_version), it)
                        }
                        if (ready.steamAppId > 0) Readout("Steam AppID", ready.steamAppId.toString())
                    }
                }
                ready.unsupportedReason?.let {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.catalog_unsupported, it),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.warn,
                    )
                }
                if (variants.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    SectionLabel(stringResource(R.string.catalog_variants))
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        variants.forEach { v ->
                            Chip(
                                label = listOfNotNull(
                                    v.label?.ifBlank {
                                        null
                                    } ?: v.id,
                                    v.sizeBytes.takeIf { it > 0 }?.let(Formats::bytes),
                                )
                                    .joinToString(" · "),
                                selected = v.id == variant?.id,
                                onClick = { picked = v.id },
                            )
                        }
                    }
                } else if (ready.unsupportedReason == null) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.catalog_no_variants),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                    )
                }
                val status =
                    when {
                        active != null -> stringResource(R.string.catalog_status_installing)
                        action == VariantAction.Update -> stringResource(R.string.catalog_status_update)
                        action == VariantAction.Verify -> stringResource(R.string.catalog_status_current)
                        else -> null
                    }
                if (status != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        status,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (action == VariantAction.Update) colors.accent else colors.textMuted,
                    )
                }
            }
        }
    }
}
