package build.amphora.plugin;

parcelable LaunchRegEntry {
    const int HIVE_HKCU = 1;
    const int HIVE_HKLM = 2;

    const int TYPE_KEY_ONLY = 0;
    const int TYPE_SZ = 1;
    const int TYPE_DWORD = 2;

    int hive = 1;
    /** Backslash-separated key path without hive prefix, e.g. `Software\Vendor\App`. */
    String keyPath;
    /** Value name (`""` for the default value; ignored when valueType == TYPE_KEY_ONLY). */
    @nullable String valueName;
    int valueType = 1;
    /** Used when valueType == TYPE_SZ. */
    @nullable String stringValue;
    /** Used when valueType == TYPE_DWORD. */
    int dwordValue = 0;
}
