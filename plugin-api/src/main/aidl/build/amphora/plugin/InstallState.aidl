package build.amphora.plugin;

import build.amphora.plugin.InstallResult;
import build.amphora.plugin.PluginError;

parcelable InstallState {
    const int STATUS_QUEUED = 0;
    const int STATUS_RUNNING = 1;
    const int STATUS_VERIFYING = 2;
    const int STATUS_PAUSED = 3;
    const int STATUS_WAITING_NETWORK = 4;
    const int STATUS_WAITING_STORAGE = 5;
    const int STATUS_WAITING_HOST = 6;
    const int STATUS_DONE = 7;
    const int STATUS_FAILED = 8;
    const int STATUS_CANCELLED = 9;

    String installId;
    int status = 0;
    /** Non-null only for STATUS_DONE. */
    @nullable InstallResult result;
    /** Non-null only for STATUS_FAILED. */
    @nullable PluginError error;
}
