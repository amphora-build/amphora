package build.amphora.plugins

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import build.amphora.LocalAppGraph
import build.amphora.R
import build.amphora.plugin.InstallAction
import build.amphora.plugin.InstallState
import build.amphora.plugin.host.ActiveInstall
import build.amphora.plugin.host.TrustStatus
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraSideSheet
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.IconAction
import build.amphora.ui.components.Panel
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.Readout
import build.amphora.ui.components.SectionHeader
import build.amphora.ui.components.StatusDot
import build.amphora.ui.components.StatusPill
import build.amphora.ui.components.Tone
import build.amphora.ui.components.focusableClick
import build.amphora.ui.components.of
import build.amphora.ui.components.verticalScrollEdgeFade
import build.amphora.ui.format.Formats
import build.amphora.ui.format.formatEta
import build.amphora.ui.theme.Amphora

@StringRes
private fun statusLabel(status: Int): Int = when (status) {
    InstallState.STATUS_QUEUED -> R.string.install_status_queued
    InstallState.STATUS_RUNNING -> R.string.install_status_running
    InstallState.STATUS_VERIFYING -> R.string.install_status_verifying
    InstallState.STATUS_PAUSED -> R.string.install_status_paused
    InstallState.STATUS_WAITING_NETWORK -> R.string.install_status_waiting_network
    InstallState.STATUS_WAITING_STORAGE -> R.string.install_status_waiting_storage
    InstallState.STATUS_WAITING_HOST -> R.string.install_status_waiting_host
    InstallState.STATUS_DONE -> R.string.pill_installed
    InstallState.STATUS_FAILED -> R.string.pill_failed
    InstallState.STATUS_CANCELLED -> R.string.install_status_cancelled
    else -> R.string.install_status_queued
}

private fun statusTone(install: ActiveInstall): Tone = when (install.status) {
    InstallState.STATUS_DONE -> Tone.Ok
    InstallState.STATUS_FAILED -> Tone.Danger
    InstallState.STATUS_CANCELLED -> Tone.Neutral
    InstallState.STATUS_PAUSED -> Tone.Neutral
    InstallState.STATUS_WAITING_NETWORK, InstallState.STATUS_WAITING_STORAGE, InstallState.STATUS_WAITING_HOST ->
        Tone.Warn
    else -> if (install.error != null) Tone.Warn else Tone.Accent
}

@Composable
fun InstallStatusPill(install: ActiveInstall) {
    val working = !install.isTerminal && install.status != InstallState.STATUS_PAUSED && install.error == null
    StatusPill(stringResource(statusLabel(install.status)), statusTone(install), pulse = working)
}

/**
 * One install from a game source: what it is, its live progress and the controls that apply now.
 * A finished install offers the game through [onOpenGame] (null where the row already sits on
 * that game's page, so no button leads nowhere); an ended one can be retried or dismissed.
 */
@Composable
fun InstallRow(
    install: ActiveInstall,
    title: String,
    source: String,
    onControl: (Int) -> Unit,
    onRetry: () -> Unit,
    onOpenGame: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    Column(modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "$source · ${install.variantId}",
                    style = Amphora.type.monoSmall,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.padding(start = 12.dp))
            InstallStatusPill(install)
        }
        if (!install.isTerminal) {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ProgressTrack(install.fraction, ticks = false, height = 5.dp, modifier = Modifier.weight(1f))
                install.fraction?.let { frac ->
                    Text(
                        "${(frac * 100).toInt()}%",
                        style = Amphora.type.monoSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.accent,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Readout(
                    stringResource(R.string.runtime_readout_progress),
                    if (install.bytesTotal > 0) {
                        "${Formats.bytes(install.bytesDone)} / ${Formats.bytes(install.bytesTotal)}"
                    } else {
                        Formats.bytes(install.bytesDone)
                    },
                )
                if (install.filesTotal > 0) {
                    Readout(stringResource(R.string.readout_files), "${install.filesDone} / ${install.filesTotal}")
                }
                if (install.speedBps > 0) {
                    Readout(stringResource(R.string.runtime_readout_speed), Formats.rate(install.speedBps))
                }
                formatEta(install.bytesTotal - install.bytesDone, install.speedBps)?.let {
                    Readout(stringResource(R.string.runtime_readout_eta), it)
                }
            }
        }
        install.error?.userMessage?.takeIf { it.isNotBlank() }?.let { message ->
            Spacer(Modifier.height(8.dp))
            Text(
                "✗ $message",
                style = Amphora.type.mono,
                color = if (install.isTerminal) colors.danger else colors.warn,
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val gameId = install.gameId
            when {
                install.status == InstallState.STATUS_DONE && gameId != null && onOpenGame != null ->
                    AmphoraButton(
                        stringResource(R.string.btn_open_game),
                        { onOpenGame(gameId) },
                        kind = ButtonKind.Secondary,
                        size = ButtonSize.Compact,
                        icon = Icons.Outlined.SportsEsports,
                    )
                install.status == InstallState.STATUS_FAILED || install.status == InstallState.STATUS_CANCELLED ->
                    AmphoraButton(
                        stringResource(R.string.btn_retry),
                        onRetry,
                        kind = ButtonKind.Secondary,
                        size = ButtonSize.Compact,
                        icon = Icons.Outlined.Refresh,
                    )
                install.canResume ->
                    AmphoraButton(
                        stringResource(R.string.btn_resume),
                        { onControl(InstallAction.RESUME) },
                        kind = ButtonKind.Secondary,
                        size = ButtonSize.Compact,
                        icon = Icons.Outlined.PlayArrow,
                    )
                install.canPause ->
                    AmphoraButton(
                        stringResource(R.string.runtime_btn_pause),
                        { onControl(InstallAction.PAUSE) },
                        kind = ButtonKind.Secondary,
                        size = ButtonSize.Compact,
                        icon = Icons.Outlined.Pause,
                    )
            }
            if (install.isTerminal) {
                AmphoraButton(
                    stringResource(R.string.btn_dismiss),
                    { onControl(InstallAction.FORGET) },
                    kind = ButtonKind.Ghost,
                    size = ButtonSize.Compact,
                )
            } else {
                AmphoraButton(
                    stringResource(R.string.btn_cancel_install),
                    { onControl(InstallAction.CANCEL) },
                    kind = ButtonKind.Danger,
                    size = ButtonSize.Compact,
                    icon = Icons.Outlined.Close,
                )
            }
        }
    }
}

/** Pulsing while bytes are moving: not ended, not paused, no transient problem. */
private val ActiveInstall.working: Boolean
    get() = !isTerminal && status != InstallState.STATUS_PAUSED && error == null

/**
 * Fixed-height live downloads summary bar for a source page, under its stage. Tapping opens
 * [DownloadsSideSheet] as an overlay so the page never shifts; [onDismissFinished] (shown once
 * nothing is running) forgets the ended installs so a finished bar does not linger.
 */
@Composable
fun DownloadsSummaryBar(
    installs: List<ActiveInstall>,
    titleOf: (ActiveInstall) -> String,
    onOpenSheet: () -> Unit,
    modifier: Modifier = Modifier,
    onDismissFinished: (() -> Unit)? = null,
) {
    val colors = Amphora.colors
    val running = installs.firstOrNull { !it.isTerminal } ?: installs.first()
    val activeCount = installs.count { !it.isTerminal }
    val fraction = running.fraction
    val percent = fraction?.takeIf { !running.isTerminal }?.let { "${(it * 100).toInt()}%" }
    val speed = running.speedBps.takeIf { it > 0 && !running.isTerminal }?.let(Formats::rate)
    Panel(modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .focusableClick(MaterialTheme.shapes.large, onClick = onOpenSheet)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StatusDot(tone = statusTone(running), pulse = running.working, size = 7.dp)
                    Text(
                        titleOf(running),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    val meta = listOfNotNull(
                        if (activeCount > 1) {
                            pluralStringResource(R.plurals.catalog_installs_active, activeCount, activeCount)
                        } else {
                            null
                        },
                        // An ended install says how it ended rather than a frozen percentage.
                        if (running.isTerminal) stringResource(statusLabel(running.status)) else percent,
                        speed,
                    ).joinToString(" · ")
                    if (meta.isNotEmpty()) {
                        Text(meta, style = Amphora.type.monoSmall, color = colors.textMuted, maxLines = 1)
                    }
                    Icon(
                        Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = null,
                        tint = colors.textMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (activeCount == 0 && onDismissFinished != null) {
                    IconAction(
                        Icons.Outlined.Close,
                        stringResource(R.string.downloads_clear_finished),
                        onClick = onDismissFinished,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
            }
            if (activeCount > 0) {
                ProgressTrack(fraction, ticks = false, height = 2.dp)
            }
        }
    }
}

/**
 * The home header's downloads light: shown only while something needs the player (running,
 * paused or failed; a finished install is told by its toast), opening [onOpen]'s sheet. It
 * collects the installs itself, so live progress recomposes this pill, never the library.
 */
@Composable
fun DownloadsHeaderPill(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val graph = LocalAppGraph.current
    val installs by graph.plugins.installs.collectAsStateWithLifecycle()
    val shown = installs.filter { !it.isTerminal || it.status == InstallState.STATUS_FAILED }
    if (shown.isEmpty()) return
    val lead = shown.firstOrNull { !it.isTerminal } ?: shown.first()
    val activeCount = shown.count { !it.isTerminal }
    val label = when {
        activeCount == 0 -> stringResource(R.string.downloads_pill_failed)
        else -> listOfNotNull(
            pluralStringResource(R.plurals.downloads_pill_active, activeCount, activeCount),
            lead.fraction?.let { "${(it * 100).toInt()}%" },
        ).joinToString(" · ")
    }
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.small
    Row(
        modifier
            // One header band: the same 36dp as the search pill, `IconAction` and compact buttons.
            .height(36.dp)
            .clip(shape)
            .background(colors.surfaceRaised)
            .border(1.dp, colors.hairlineStrong, shape)
            .focusableClick(shape, onClickLabel = stringResource(R.string.downloads_sheet_title), onClick = onOpen)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StatusDot(tone = statusTone(lead), pulse = lead.working, size = 7.dp)
        Text(
            label,
            style = Amphora.type.monoSmall.copy(fontWeight = FontWeight.Medium),
            color = colors.text,
            maxLines = 1,
        )
    }
}

/**
 * Steam-style Downloads side sheet with live throughput chart, peak/current readouts, and per-task
 * controls. Renders as an overlay via [AmphoraSideSheet] so expanding never shifts the underlying
 * page. The throughput telemetry is collected only while the sheet's content is composed.
 */
@Composable
fun DownloadsSideSheet(
    visible: Boolean,
    installs: List<ActiveInstall>,
    titleOf: (ActiveInstall) -> String,
    sourceOf: (ActiveInstall) -> String,
    onControl: (ActiveInstall, Int) -> Unit,
    onRetry: (ActiveInstall) -> Unit,
    onOpenGame: (String) -> Unit,
    onDismiss: () -> Unit,
    width: Dp? = 440.dp,
    onClearFinished: (() -> Unit)? = null,
) {
    LaunchedEffect(installs.isEmpty(), visible) {
        if (visible && installs.isEmpty()) onDismiss()
    }
    AmphoraSideSheet(visible = visible && installs.isNotEmpty(), onDismiss = onDismiss, width = width) {
        val colors = Amphora.colors
        val telemetry by LocalAppGraph.current.downloadTelemetry.collectAsStateWithLifecycle()
        val activeList = installs.filter { !it.isTerminal }
        val finishedList = installs.filter { it.isTerminal }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.downloads_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.text,
                )
                if (telemetry.activeCount > 0) {
                    Text(
                        pluralStringResource(
                            R.plurals.catalog_installs_active,
                            telemetry.activeCount,
                            telemetry.activeCount,
                        ),
                        style = Amphora.type.monoSmall,
                        color = colors.accent,
                    )
                }
            }
            if (finishedList.isNotEmpty() && onClearFinished != null) {
                AmphoraButton(
                    stringResource(R.string.downloads_clear_finished),
                    onClearFinished,
                    kind = ButtonKind.Ghost,
                    size = ButtonSize.Compact,
                )
            }
            IconAction(Icons.Outlined.Close, stringResource(R.string.btn_close), onClick = onDismiss)
        }

        Spacer(Modifier.height(12.dp))
        Hairline()
        Spacer(Modifier.height(12.dp))

        if (telemetry.activeCount > 0 || telemetry.samplesBps.any { it > 0L }) {
            DownloadSpeedGraph(telemetry)
            Spacer(Modifier.height(14.dp))
        }

        val listScroll = rememberScrollState()
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScrollEdgeFade(listScroll)
                .verticalScroll(listScroll)
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (activeList.isNotEmpty()) {
                SectionHeader(stringResource(R.string.downloads_section_active), tag = "${activeList.size}")
                Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(4.dp)) {
                    activeList.forEachIndexed { idx, install ->
                        if (idx > 0) Hairline()
                        InstallRow(
                            install = install,
                            title = titleOf(install),
                            source = sourceOf(install),
                            onControl = { onControl(install, it) },
                            onRetry = { onRetry(install) },
                            onOpenGame = {
                                onDismiss()
                                onOpenGame(it)
                            },
                        )
                    }
                }
            }
            if (finishedList.isNotEmpty()) {
                SectionHeader(stringResource(R.string.downloads_section_finished), tag = "${finishedList.size}")
                Panel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(4.dp)) {
                    finishedList.forEachIndexed { idx, install ->
                        if (idx > 0) Hairline()
                        InstallRow(
                            install = install,
                            title = titleOf(install),
                            source = sourceOf(install),
                            onControl = { onControl(install, it) },
                            onRetry = { onRetry(install) },
                            onOpenGame = {
                                onDismiss()
                                onOpenGame(it)
                            },
                        )
                    }
                }
            }
        }
    }
}

/** Steam-style live download throughput chart (current, peak, total progress, and 60-sample graph). */
@Composable
private fun DownloadSpeedGraph(telemetry: DownloadTelemetry) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.medium
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceSunken)
            .border(1.dp, colors.hairline, shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Readout(
                stringResource(R.string.downloads_readout_current),
                if (telemetry.currentBps > 0L) Formats.rate(telemetry.currentBps) else "0 B/s",
                tone = if (telemetry.currentBps > 0L) Tone.Accent else Tone.Neutral,
            )
            Readout(
                stringResource(R.string.downloads_readout_peak),
                if (telemetry.peakBps > 0L) Formats.rate(telemetry.peakBps) else "—",
            )
            if (telemetry.bytesTotal > 0L) {
                Readout(
                    stringResource(R.string.downloads_readout_total),
                    "${Formats.bytes(telemetry.bytesDone)} / ${Formats.bytes(telemetry.bytesTotal)}",
                )
            }
        }

        val samples = telemetry.samplesBps
        val maxScale = (samples.maxOrNull() ?: 0L).coerceAtLeast(telemetry.peakBps).coerceAtLeast(1L)
        Box(
            Modifier
                .fillMaxWidth()
                .height(84.dp),
        ) {
            val finished = telemetry.bytesTotal > 0L && telemetry.bytesDone >= telemetry.bytesTotal
            val tone = when {
                telemetry.currentBps > 0L -> Tone.Accent
                samples.isNotEmpty() && finished -> Tone.Ok
                else -> Tone.Neutral
            }
            val ink = if (tone == Tone.Neutral) colors.textMuted else colors.of(tone)
            Canvas(Modifier.fillMaxWidth().height(84.dp)) {
                val w = size.width
                val h = size.height
                // Subtle horizontal reference grid lines (25% / 50% / 75%).
                for (step in 1..3) {
                    val y = h * (step / 4f)
                    drawLine(
                        color = colors.hairline,
                        start = Offset(0f, y),
                        end = Offset(w, y),
                        strokeWidth = 1f,
                    )
                }
                if (samples.isEmpty()) return@Canvas

                val slots = 60
                val barGap = 2.dp.toPx()
                val slotW = w / slots
                val barW = (slotW - barGap).coerceAtLeast(1.5f)
                val offsetIndex = (slots - samples.size).coerceAtLeast(0)
                val linePath = Path()
                val fillPath = Path()
                var firstPoint = true
                var lastX = 0f

                for (i in samples.indices) {
                    val frac = (samples[i].toFloat() / maxScale.toFloat()).coerceIn(0f, 1f)
                    val barH = (frac * (h - 6f)).coerceAtLeast(if (samples[i] > 0L) 2f else 0f)
                    val xLeft = (offsetIndex + i) * slotW
                    val xCenter = xLeft + barW * 0.5f
                    val yTop = h - barH

                    if (barH > 0f) {
                        drawRoundRect(
                            color = ink.copy(alpha = 0.24f),
                            topLeft = Offset(xLeft, yTop),
                            size = Size(barW, barH),
                            cornerRadius = CornerRadius(1.5f, 1.5f),
                        )
                    }
                    if (firstPoint) {
                        linePath.moveTo(xCenter, yTop)
                        fillPath.moveTo(xCenter, h)
                        fillPath.lineTo(xCenter, yTop)
                        firstPoint = false
                    } else {
                        linePath.lineTo(xCenter, yTop)
                        fillPath.lineTo(xCenter, yTop)
                    }
                    lastX = xCenter
                }
                if (!firstPoint) {
                    fillPath.lineTo(lastX, h)
                    fillPath.close()
                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(ink.copy(alpha = 0.22f), ink.copy(alpha = 0.0f)),
                        ),
                    )
                    drawPath(
                        path = linePath,
                        color = ink,
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
            }
        }
    }
}

/** The trust badge of a discovered plugin. */
@Composable
fun TrustPill(trust: TrustStatus) {
    when (trust) {
        TrustStatus.Enabled -> StatusPill(stringResource(R.string.pill_enabled), Tone.Ok)
        TrustStatus.Available -> StatusPill(stringResource(R.string.pill_available), Tone.Neutral)
        TrustStatus.SignatureChanged -> StatusPill(stringResource(R.string.pill_signature_changed), Tone.Danger)
        is TrustStatus.Conflict -> StatusPill(stringResource(R.string.pill_conflict), Tone.Warn)
        is TrustStatus.Unsupported -> StatusPill(stringResource(R.string.pill_unsupported), Tone.Warn)
        is TrustStatus.Invalid -> StatusPill(stringResource(R.string.pill_invalid), Tone.Danger)
    }
}

/** Why a plugin cannot be enabled as is; null when nothing needs saying. */
@Composable
fun trustDetail(trust: TrustStatus): String? = when (trust) {
    TrustStatus.Enabled, TrustStatus.Available -> null
    TrustStatus.SignatureChanged -> stringResource(R.string.plugins_trust_signature_changed)
    is TrustStatus.Conflict -> stringResource(R.string.plugins_trust_conflict, trust.otherPackage)
    is TrustStatus.Unsupported -> stringResource(R.string.plugins_trust_unsupported, trust.apiVersion)
    is TrustStatus.Invalid -> stringResource(R.string.plugins_trust_invalid, trust.reason)
}
