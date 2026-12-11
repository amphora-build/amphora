package build.amphora.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.amphora.PendingCloudConflict
import build.amphora.R
import build.amphora.plugin.SyncResolution
import build.amphora.plugin.host.CloudSyncSideSummary
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.AmphoraDialog
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.Panel
import build.amphora.ui.components.StatusPill
import build.amphora.ui.components.Tone
import build.amphora.ui.format.Formats
import build.amphora.ui.theme.Amphora
import java.text.DateFormat
import java.util.Date

/**
 * Two-choice Steam Cloud conflict resolution dialog (19-CLOUD-SYNC-DESIGN §6.2).
 *
 * Puts this device and the cloud side by side on tablets (stacked on phones), marks whichever
 * side has the newer modification time and makes its button the primary one, shows the cloud
 * machine name when Valve reports it, lists up to 3 sample differing files, and reassures the
 * user that local files are backed up automatically before overwriting from the cloud.
 */
@Composable
fun CloudSyncConflictDialog(conflict: PendingCloudConflict) {
    val colors = Amphora.colors
    val local = conflict.outcome.localSummary
    val remote = conflict.outcome.remoteSummary
    val localMtime = local?.latestMtimeMs ?: 0L
    val remoteMtime = remote?.latestMtimeMs ?: 0L
    val localIsNewer = localMtime > remoteMtime && localMtime > 0L
    val remoteIsNewer = remoteMtime >= localMtime && remoteMtime > 0L
    val dateFmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }

    AmphoraDialog(
        overline = stringResource(R.string.cloud_conflict_overline),
        title = stringResource(R.string.cloud_conflict_title, conflict.game.title),
        icon = Icons.Outlined.CloudSync,
        tone = Tone.Warn,
        maxWidth = 560.dp,
        onDismiss = conflict.onCancel,
        actions = {
            AmphoraButton(stringResource(R.string.btn_cancel), conflict.onCancel, kind = ButtonKind.Ghost)
            AmphoraButton(
                stringResource(R.string.cloud_conflict_keep_local),
                { conflict.onResolve(SyncResolution.KEEP_LOCAL) },
                kind = if (localIsNewer) ButtonKind.Primary else ButtonKind.Secondary,
                icon = Icons.Outlined.Smartphone,
            )
            AmphoraButton(
                stringResource(R.string.cloud_conflict_keep_remote),
                { conflict.onResolve(SyncResolution.KEEP_REMOTE) },
                kind = if (remoteIsNewer) ButtonKind.Primary else ButtonKind.Secondary,
                icon = Icons.Outlined.Cloud,
            )
        },
    ) {
        Text(
            stringResource(R.string.cloud_conflict_body),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textMuted,
        )
        Spacer(Modifier.height(14.dp))
        val localCard = @Composable { modifier: Modifier ->
            ConflictSideCard(
                label = stringResource(R.string.cloud_conflict_side_local),
                icon = Icons.Outlined.Smartphone,
                summary = local,
                newer = localIsNewer,
                dateFmt = dateFmt,
                modifier = modifier,
            )
        }
        val remoteCard = @Composable { modifier: Modifier ->
            ConflictSideCard(
                label = stringResource(R.string.cloud_conflict_side_remote),
                icon = Icons.Outlined.Cloud,
                summary = remote,
                newer = remoteIsNewer,
                dateFmt = dateFmt,
                modifier = modifier,
            )
        }
        if (Amphora.compact) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                localCard(Modifier.fillMaxWidth())
                remoteCard(Modifier.fillMaxWidth())
            }
        } else {
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                localCard(Modifier.weight(1f).fillMaxHeight())
                remoteCard(Modifier.weight(1f).fillMaxHeight())
            }
        }
        val samples = conflict.outcome.conflicts.take(3)
        if (samples.isNotEmpty()) {
            val names = samples.joinToString(", ") { it.relPath.substringAfterLast('/') }
            val more = conflict.outcome.conflicts.size - samples.size
            Spacer(Modifier.height(12.dp))
            Text(
                if (more > 0) {
                    stringResource(R.string.cloud_conflict_files_more, names, more)
                } else {
                    stringResource(R.string.cloud_conflict_files, names)
                },
                style = Amphora.type.monoSmall,
                color = colors.textFaint,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.cloud_conflict_backup_note),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textFaint,
        )
    }
}

@Composable
private fun ConflictSideCard(
    label: String,
    icon: ImageVector,
    summary: CloudSyncSideSummary?,
    newer: Boolean,
    dateFmt: DateFormat,
    modifier: Modifier = Modifier,
) {
    val colors = Amphora.colors
    Panel(
        modifier = modifier,
        color = if (newer) colors.surfaceRaised else colors.surfaceSunken,
        border = if (newer) colors.accent.copy(alpha = 0.55f) else colors.hairline,
        shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (newer) colors.accent else colors.textMuted,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                label,
                style = MaterialTheme.typography.titleSmall,
                color = colors.text,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (newer) StatusPill(stringResource(R.string.cloud_conflict_newer), Tone.Accent)
        }
        Spacer(Modifier.height(8.dp))
        val timeText =
            summary?.latestMtimeMs?.takeIf { it > 0L }?.let { dateFmt.format(Date(it)) }
                ?: stringResource(R.string.cloud_conflict_no_saves)
        Text(timeText, style = MaterialTheme.typography.bodyMedium, color = colors.text)
        summary?.deviceName?.takeIf { it.isNotBlank() }?.let { device ->
            Text(device, style = MaterialTheme.typography.bodySmall, color = colors.textMuted, maxLines = 1)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            if (summary != null && summary.fileCount > 0) {
                pluralStringResource(
                    R.plurals.cloud_conflict_stats,
                    summary.fileCount,
                    summary.fileCount,
                    Formats.bytes(summary.totalBytes),
                )
            } else {
                stringResource(R.string.cloud_conflict_no_saves)
            },
            style = Amphora.type.monoSmall,
            color = colors.textFaint,
        )
    }
}
