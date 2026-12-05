package build.amphora.plugin;

import build.amphora.plugin.LaunchTargetSpec;

parcelable InstallResult {
    String installId;
    String sourceGameId;
    String variantId;
    /** Persisted by the host and passed back as installedToken next time. */
    String buildToken;
    long steamAppId = 0;
    long sizeBytes = 0;
    List<LaunchTargetSpec> launchTargets;
}
