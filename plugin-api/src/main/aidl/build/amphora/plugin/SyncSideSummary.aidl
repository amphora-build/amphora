package build.amphora.plugin;

/** Aggregate summary of one side (local or remote) returned on SyncStatus.CONFLICT. */
parcelable SyncSideSummary {
    int fileCount;
    long totalBytes;
    long latestMtimeMs;
    /** Optional source machine/device name reported by the cloud (e.g. DESKTOP-XXXX). */
    @nullable String deviceName;
}
