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
