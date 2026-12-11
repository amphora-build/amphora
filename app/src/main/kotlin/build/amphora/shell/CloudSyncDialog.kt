package build.amphora.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.amphora.PendingCloudConflict
import build.amphora.R
import build.amphora.plugin.SyncResolution
import build.amphora.plugin.host.CloudSyncSideSummary
import build.amphora.ui.components.AmphoraButton
import build.amphora.ui.components.ButtonKind
import build.amphora.ui.components.Panel
import build.amphora.ui.format.Formats
import build.amphora.ui.theme.Amphora
import java.text.DateFormat
import java.util.Date

/**
 * Two-choice Steam Cloud conflict resolution dialog (19-CLOUD-SYNC-DESIGN §6.2).
 *
 * Highlights whichever side has the newer modification timestamp, displays the cloud machine name
 * when reported by Valve, lists up to 3 sample differing files, and reassures the user that local
 * files are backed up automatically before overwriting from the cloud.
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
        onDismiss = conflict.onCancel,
        actions = {
            AmphoraButton(stringResource(R.string.btn_cancel), conflict.onCancel, kind = ButtonKind.Ghost)
            AmphoraButton(
                stringResource(R.string.cloud_conflict_keep_local),
                { conflict.onResolve(SyncResolution.KEEP_LOCAL) },
                kind = if (localIsNewer) ButtonKind.Primary else ButtonKind.Secondary,
            )
            AmphoraButton(
                stringResource(R.string.cloud_conflict_keep_remote),
                { conflict.onResolve(SyncResolution.KEEP_REMOTE) },
                kind = if (remoteIsNewer) ButtonKind.Primary else ButtonKind.Secondary,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                stringResource(R.string.cloud_conflict_body),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textMuted,
            )
            ConflictSideCard(
                label = stringResource(R.string.cloud_conflict_side_local),
                summary = local,
                newer = localIsNewer,
                dateFmt = dateFmt,
            )
            ConflictSideCard(
                label = stringResource(R.string.cloud_conflict_side_remote),
                summary = remote,
                newer = remoteIsNewer,
                dateFmt = dateFmt,
            )
            val samples = conflict.outcome.conflicts.take(3)
            if (samples.isNotEmpty()) {
                val names = samples.joinToString(", ") { it.relPath.substringAfterLast('/') }
                val suffix =
                    if (conflict.outcome.conflicts.size > samples.size) {
                        " (+${conflict.outcome.conflicts.size - samples.size})"
                    } else {
                        ""
                    }
                Text(
                    stringResource(R.string.cloud_conflict_files, names + suffix),
                    style = Amphora.type.monoSmall,
                    color = colors.textFaint,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                stringResource(R.string.cloud_conflict_backup_note),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textFaint,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun ConflictSideCard(label: String, summary: CloudSyncSideSummary?, newer: Boolean, dateFmt: DateFormat) {
    val colors = Amphora.colors
    Panel(
        modifier = Modifier.fillMaxWidth(),
        color = colors.surfaceRaised,
        border = if (newer) colors.accent.copy(alpha = 0.65f) else colors.hairline,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.titleSmall, color = colors.text)
            if (newer) {
                Text(
                    stringResource(R.string.cloud_conflict_newer),
                    style = Amphora.type.overline,
                    color = colors.accent,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        val timeText =
            summary?.latestMtimeMs?.takeIf { it > 0L }?.let { dateFmt.format(Date(it)) }
                ?: stringResource(R.string.cloud_conflict_no_saves)
        val countAndSize =
            if (summary != null && summary.fileCount > 0) {
                pluralStringResource(
                    R.plurals.cloud_conflict_stats,
                    summary.fileCount,
                    summary.fileCount,
                    Formats.bytes(summary.totalBytes),
                )
            } else {
                stringResource(R.string.cloud_conflict_no_saves)
            }
        val device = summary?.deviceName?.takeIf { it.isNotBlank() }
        val detail = if (device != null) "$timeText · $device" else timeText
        Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
        Text(countAndSize, style = Amphora.type.monoSmall, color = colors.textFaint)
    }
}
