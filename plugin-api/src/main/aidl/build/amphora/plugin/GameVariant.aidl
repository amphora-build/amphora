package build.amphora.plugin;

parcelable GameVariant {
    /** E.g. "windows-x64" / "public" / "beta". */
    String id;
    String label;
    long sizeBytes = 0;
    /** Opaque build token (manifestId / uploadId+md5 / mtime+size); the host compares it to detect updates. */
    String buildToken;
    boolean isDefault = false;
}
