package build.amphora.plugin

/** Discovery, versioning and size limits shared by hosts and plugins (17-PLUGIN-ARCHITECTURE §3). */
public object PluginContract {
    /** Intent action a plugin's bound service declares in its intent filter. */
    public const val ACTION_GAME_SOURCE_PLUGIN: String = "build.amphora.action.GAME_SOURCE_PLUGIN"

    /** Service meta-data: integer major protocol version the plugin implements. */
    public const val META_API_VERSION: String = "build.amphora.plugin.api_version"

    /** Service meta-data: reverse-domain plugin id, unique across installed plugins. */
    public const val META_PLUGIN_ID: String = "build.amphora.plugin.plugin_id"

    /** Service meta-data: user-visible plugin name (string resource or literal). */
    public const val META_DISPLAY_NAME: String = "build.amphora.plugin.display_name"

    /** Service meta-data: plugin homepage URL shown on the host's enable screen. */
    public const val META_HOMEPAGE: String = "build.amphora.plugin.homepage"

    /** Major protocol version of this library; bumped only for unavoidable breaking changes. */
    public const val API_VERSION: Int = 1

    /** Hard cap on one parcelled [CatalogPage] or [FileListPage], protecting the 1 MB Binder buffer. */
    public const val MAX_PAGE_BYTES: Int = 64 * 1024

    /** Hard cap on `pageSize`; larger requests are clamped to it. */
    public const val MAX_PAGE_SIZE: Int = 100

    /** Recommended `pageSize` for hosts. */
    public const val DEFAULT_PAGE_SIZE: Int = 50

    /** Minimum interval between forwarded progress updates (<= 4 Hz). */
    public const val PROGRESS_MIN_INTERVAL_MS: Long = 250L

    /** Maximum number of sample conflict entries returned in [SyncResult.conflicts]. */
    public const val MAX_SYNC_CONFLICT_ITEMS: Int = 16
}

/** `kind` values accepted by `IGameSourcePlugin.openArtwork`. */
public object ArtworkKind {
    /** Portrait library cover. */
    public const val COVER: String = "cover"

    /** Small square icon. */
    public const val ICON: String = "icon"

    /** Wide banner image. */
    public const val HERO: String = "hero"
}

/** Bits of [PluginInfo.capabilities]. */
public object Capability {
    /** `listGames`, `getGame` and `openArtwork`. */
    public const val CATALOG: Int = 1

    /** `startInstall`, `attachInstall` and `controlInstall`. */
    public const val INSTALL: Int = 2

    /** `searchGames` (remote store/catalog search). */
    public const val SEARCH: Int = 4

    /** `listFeedGames` (plugin-declared browsable feeds in [PluginInfo.feeds]). */
    public const val FEEDS: Int = 8

    /** `syncSaves` (stateless pre-launch / post-exit cloud save synchronization). */
    public const val CLOUD_SYNC: Int = 16

    /** `prepareLaunch` and `notifySessionEnded` (pre-launch runtime preparation). */
    public const val LAUNCH_PREPARE: Int = 32
}

/** `action` values of `IGameSourcePlugin.controlInstall`. */
public object InstallAction {
    /** Pause a running task. */
    public const val PAUSE: Int = 1

    /** Resume a paused or waiting task. */
    public const val RESUME: Int = 2

    /** Cancel the task; the host revokes its file broker. */
    public const val CANCEL: Int = 3

    /** Drop the plugin's record of the task after the host deleted the game directory. */
    public const val FORGET: Int = 4
}

/** `compatTier` values on [SourceGame] (aligned with ARM64 / Steam Frame compatibility categories). */
public object CompatTier {
    /** Not rated or not reported by the source. */
    public const val UNKNOWN: Int = 0

    /** Explicitly unsupported on this platform (e.g. incompatible anti-cheat or DRM). */
    public const val UNSUPPORTED: Int = 1

    /** Playable with minor caveats or extra configuration. */
    public const val PLAYABLE: Int = 2

    /** Verified to work well out of the box on ARM64 / Proton. */
    public const val VERIFIED: Int = 3
}

/** `controllerSupport` values on [SourceGame]. */
public object ControllerSupport {
    /** Not declared by the source. */
    public const val UNKNOWN: Int = 0

    /** Mouse / keyboard only (no native gamepad support declared). */
    public const val NONE: Int = 1

    /** Partial gamepad support (menus or launchers may need pointer or keyboard input). */
    public const val PARTIAL: Int = 2

    /** Full gamepad support out of the box. */
    public const val FULL: Int = 3
}

/** `direction` values on [SyncRequest]. */
public object SyncDirection {
    /** Pre-launch sync: bring remote updates onto the device (or flush pending local uploads). */
    public const val DOWNLOAD: Int = 1

    /** Post-exit sync: push local save changes and explicit deletions to the cloud. */
    public const val UPLOAD: Int = 2

    /** User-triggered bidirectional manual sync from game details. */
    public const val MANUAL: Int = 3
}

/** `resolution` values on [SyncRequest]. */
public object SyncResolution {
    /** Automatic sync; return [SyncStatus.CONFLICT] if both sides diverged. */
    public const val AUTO: Int = 0

    /** Resolve conflict by uploading the local saves as the new truth. */
    public const val KEEP_LOCAL: Int = 1

    /** Resolve conflict by downloading remote saves (host backs up local files first). */
    public const val KEEP_REMOTE: Int = 2
}

/** `status` values on [SyncResult]. */
public object SyncStatus {
    /** Local and remote saves already match. */
    public const val UP_TO_DATE: Int = 0

    /** One or more files were downloaded, uploaded, or deleted cleanly. */
    public const val SYNCED: Int = 1

    /** Both sides diverged; host must prompt the user and retry with `KEEP_LOCAL` or `KEEP_REMOTE`. */
    public const val CONFLICT: Int = 2

    /** Skipped because the device is offline or the cloud endpoint is temporarily unreachable. */
    public const val SKIPPED_OFFLINE: Int = 3

    /** Skipped because this game or current runtime mode does not support cloud saves. */
    public const val SKIPPED_UNSUPPORTED: Int = 4

    /** Cancelled cooperatively via `SyncRequest.cancelSignal`. */
    public const val SKIPPED_CANCELLED: Int = 5

    /** Local changes could not be uploaded yet and are queued for retry before the next launch. */
    public const val PENDING_UPLOAD: Int = 6

    /** Unrecoverable sync error (see `SyncResult.message`). */
    public const val ERROR: Int = 7
}

/** `phase` values forwarded to [ISyncProgress.onProgress]. */
public object SyncPhase {
    /** Checking remote changelist and scanning local save directories. */
    public const val CHECKING: Int = 1

    /** Downloading save files from the cloud. */
    public const val DOWNLOADING: Int = 2

    /** Uploading local save files to the cloud. */
    public const val UPLOADING: Int = 3

    /** Finalizing upload batch / persisting sync state. */
    public const val COMMITTING: Int = 4
}

/** Virtual top-level root names exposed by the host's multi-root cloud save `IFileBroker`. */
public object CloudSaveRoots {
    /** Windows `Documents` (`WinMyDocuments`). */
    public const val DOCUMENTS: String = "documents"

    /** Windows `AppData\Local` (`WinAppDataLocal`). */
    public const val APPDATA_LOCAL: String = "appdata_local"

    /** Windows `AppData\LocalLow` (`WinAppDataLocalLow`). */
    public const val APPDATA_LOCALLOW: String = "appdata_locallow"

    /** Windows `AppData\Roaming` (`WinAppDataRoaming`). */
    public const val APPDATA_ROAMING: String = "appdata_roaming"

    /** Windows `Saved Games` (`WinSavedGames`). */
    public const val SAVED_GAMES: String = "saved_games"

    /** Windows `Public\Documents` (`WinPublicDocuments`). */
    public const val PUBLIC_DOCUMENTS: String = "public_documents"

    /** Game installation directory (`gameinstall`; executable extensions are write/delete-protected). */
    public const val GAME: String = "game"

    /** Persistent per-plugin runtime directory (`plugin-host/runtime/<pluginId>/`). */
    public const val RUNTIME: String = "runtime"

    /** All supported virtual root names in canonical order. */
    public val ALL: List<String> = listOf(
        DOCUMENTS,
        APPDATA_LOCAL,
        APPDATA_LOCALLOW,
        APPDATA_ROAMING,
        SAVED_GAMES,
        PUBLIC_DOCUMENTS,
        GAME,
        RUNTIME,
    )
}
