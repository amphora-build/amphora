package build.amphora.plugin;

parcelable LaunchPrepareRequest {
    /** Opaque host-generated session identifier; passed back to notifySessionEnded. */
    String sessionId;
    /** Plugin-assigned game identifier (e.g. store app id). */
    String sourceGameId;
    /** Installed variant identifier. */
    String variantId;
    /** Installed build token recorded at install time. */
    @nullable String buildToken;
    /** Relative path of the primary executable inside the game directory (`/`-separated). */
    String exeRelPath;
    /** Relative working directory inside the game directory (`""` for the game root). */
    String workingDirRel;
    /** Windows DOS path of the game directory as Wine will see it (e.g. `Z:\...\game`). */
    String gameDosDir;
    /** Windows DOS path of the persistent per-plugin runtime directory (`runtimeDir` broker root). */
    String runtimeDosDir;
    /** Windows DOS path of the ephemeral per-session scratch directory (`sessionDir` broker root). */
    String sessionDosDir;
    /** Host locale tag (BCP-47, e.g. `en-US`, `zh-CN`). */
    String locale;
}
