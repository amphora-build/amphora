package build.amphora.plugin;

/**
 * Informational progress callback for IGameSourcePlugin.syncSaves (<= 4 Hz throttled by SyncProgress).
 * Methods are only ever appended.
 */
oneway interface ISyncProgress {
    /**
     * Reports current sync progress.
     * phase: SyncPhase.CHECKING | DOWNLOADING | UPLOADING | COMMITTING.
     */
    void onProgress(int phase, int doneFiles, int totalFiles, long doneBytes, long totalBytes, @nullable String currentFile);
}
