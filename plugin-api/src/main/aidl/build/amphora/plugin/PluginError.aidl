package build.amphora.plugin;

parcelable PluginError {
    const int CODE_UNKNOWN = 0;
    const int CODE_UNSUPPORTED = 1;
    const int CODE_NEEDS_SETUP = 2;
    const int CODE_NETWORK = 3;
    const int CODE_STORAGE = 4;
    const int CODE_NOT_FOUND = 5;
    const int CODE_IO = 6;
    const int CODE_CORRUPT = 7;

    int code = 0;
    /** Localized, ready to display. */
    String userMessage;
    @nullable String debugMessage;
    boolean retryable = false;
}
