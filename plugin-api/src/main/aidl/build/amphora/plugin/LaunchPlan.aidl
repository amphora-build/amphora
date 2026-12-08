package build.amphora.plugin;

import build.amphora.plugin.LaunchEnvVar;
import build.amphora.plugin.LaunchRegEntry;

parcelable LaunchPlan {
    /** Base directory for executable/workingDir relative paths. */
    const int BASE_GAME = 0;
    const int BASE_RUNTIME = 1;
    const int BASE_SESSION = 2;

    /** Where executableRelPath resolves; ignored when executableRelPath is null or empty. */
    int executableBase = 0;
    /** Optional executable override relative to executableBase (`/`-separated); null launches the game exe directly. */
    @nullable String executableRelPath;
    /** Optional arguments prepended before the game's configured arguments. */
    @nullable List<String> args;
    /** Where workingDirRelPath resolves; ignored when workingDirRelPath is null. */
    int workingDirBase = 0;
    /** Optional working directory override relative to workingDirBase (`""` for root); null keeps the game default. */
    @nullable String workingDirRelPath;
    /** Extra environment variables (engine-owned variables are never overwritten). */
    @nullable List<LaunchEnvVar> env;
    /** Scoped prefix registry keys/values applied before Wine starts. */
    @nullable List<LaunchRegEntry> registryEntries;
    /**
     * Optional relative path inside `sessionDir` (`/`-separated) where the host creates a
     * symlink pointing to this game's install directory before launch. Cleaned up on session end.
     */
    @nullable String sessionGameDirLinkRel;
}
