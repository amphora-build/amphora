package build.amphora.plugin;

import build.amphora.plugin.SyncConflictItem;
import build.amphora.plugin.SyncSideSummary;

/** Outcome of one stateless IGameSourcePlugin.syncSaves call. */
parcelable SyncResult {
    /** SyncStatus.* value. */
    int status;
    int downloadedFiles;
    int uploadedFiles;
    int deletedFiles;
    long bytesTransferred;
    long syncedAtEpochMs;
    @nullable String message;
    @nullable SyncSideSummary localSummary;
    @nullable SyncSideSummary remoteSummary;
    /** Up to PluginContract.MAX_SYNC_CONFLICT_ITEMS sample differing files on SyncStatus.CONFLICT. */
    @nullable List<SyncConflictItem> conflicts;
}
