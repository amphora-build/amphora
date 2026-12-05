package build.amphora.plugins

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.amphora.R
import build.amphora.plugin.InstallAction
import build.amphora.plugin.InstallState
import build.amphora.plugin.host.ActiveInstall
import build.amphora.plugin.host.TrustStatus
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.ButtonSize
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.Panel
import build.amphora.ui.components.ProgressTrack
import build.amphora.ui.components.Readout
import build.amphora.ui.components.StatusDot
import build.amphora.ui.components.StatusPill
import build.amphora.ui.components.Tone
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
 * A finished install offers the game; an ended one can be retried or dismissed.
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
            ProgressTrack(install.fraction, ticks = false, height = 4.dp)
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

/**
 * Collapsible live downloads bar shared by the Library home screen and each source page so active
 * installs remain visible and controllable even after navigating back to the Library.
 */
@Composable
fun CollapsibleInstallsPanel(
    installs: List<ActiveInstall>,
    expanded: Boolean,
    onToggle: () -> Unit,
    titleOf: (ActiveInstall) -> String,
    sourceOf: (ActiveInstall) -> String,
    onControl: (ActiveInstall, Int) -> Unit,
    onRetry: (ActiveInstall) -> Unit,
    onOpenGame: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    val running = installs.firstOrNull { !it.isTerminal } ?: installs.first()
    val activeCount = installs.count { !it.isTerminal }
    val percent = running.fraction?.let { "${(it * 100).toInt()}%" }
    val speed = running.speedBps.takeIf { it > 0 }?.let(Formats::rate)
    Panel(modifier.fillMaxWidth(), contentPadding = PaddingValues(if (expanded) 8.dp else 0.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .clickable(onClick = onToggle)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatusDot(
                tone = if (activeCount > 0) Tone.Accent else Tone.Ok,
                pulse = activeCount > 0,
                size = 7.dp,
            )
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
                percent,
                speed,
            ).joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(meta, style = Amphora.type.monoSmall, color = colors.textMuted, maxLines = 1)
            }
            Icon(
                if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier.size(18.dp),
            )
        }
        if (expanded) {
            Hairline()
            installs.forEachIndexed { index, install ->
                if (index > 0) Hairline()
                InstallRow(
                    install = install,
                    title = titleOf(install),
                    source = sourceOf(install),
                    onControl = { onControl(install, it) },
                    onRetry = { onRetry(install) },
                    onOpenGame = onOpenGame,
                )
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
