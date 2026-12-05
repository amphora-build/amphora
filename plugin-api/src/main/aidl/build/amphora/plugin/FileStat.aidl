package build.amphora.plugin;

parcelable FileStat {
    String relPath;
    long sizeBytes = 0;
    long mtimeMs = 0;
    boolean isDir = false;
}
