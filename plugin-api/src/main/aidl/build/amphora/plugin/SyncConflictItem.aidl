package build.amphora.plugin;

/** One sample differing save file included in SyncResult.conflicts (capped at 16 items). */
parcelable SyncConflictItem {
    /** Virtual relative path under the save broker (e.g. appdata_locallow/Studio/Game/save.dat). */
    String relPath;
    long localBytes;
    long localMtimeMs;
    long remoteBytes;
    long remoteMtimeMs;
}
