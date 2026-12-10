package build.amphora.plugin.host

import build.amphora.plugin.InstallState
import build.amphora.plugin.PluginError
import build.amphora.plugin.PluginInfo
import build.amphora.sdk.session.LaunchExtras
import java.io.File
import kotlinx.serialization.Serializable

/** An installed package exposing a game-source plugin service, and whether the host trusts it. */
public data class DiscoveredPlugin(
    val packageName: String,
    /** Class name of the bound service; bound with an explicit component. */
    val serviceName: String,
    /** Reverse-domain id from the `plugin_id` meta-data; empty when missing ([TrustStatus.Invalid]). */
    val pluginId: String,
    val displayName: String,
    val homepage: String?,
    val apiVersion: Int,
    /** Linux UID of the plugin package: the only caller its file brokers and callbacks accept. */
    val uid: Int,
    /** Lowercase hex SHA-256 of each current APK signing certificate, shown on the enable screen. */
    val certSha256: List<String>,
    /** The certificate pinned when the user enabled the plugin, or null. */
    val pinnedCertSha256: String?,
    val trust: TrustStatus,
) {
    /** Stable key distinguishing multiple plugin services declared inside the same APK. */
    public val key: String get() = "$packageName/$serviceName"
}

/** Why a [DiscoveredPlugin] can or cannot be used. Only [Enabled] plugins are ever bound. */
public sealed interface TrustStatus {
    /** Valid but not enabled: the user has not confirmed its package and certificate yet. */
    public data object Available : TrustStatus

    /** Enabled, and its signing certificate still matches the pin. */
    public data object Enabled : TrustStatus

    /** The signing certificate no longer matches the pin: disabled until the user enables it again. */
    public data object SignatureChanged : TrustStatus

    /**
     * [otherPackage] declares the same `plugin_id`. An enabled claimant keeps working and the others
     * are ignored; while none is enabled, none can be until the duplicates are uninstalled.
     */
    public data class Conflict(val otherPackage: String) : TrustStatus

    /** Declares an `api_version` this host does not speak. */
    public data class Unsupported(val apiVersion: Int) : TrustStatus

    /** Malformed declaration; [reason] is an English diagnostic. */
    public data class Invalid(val reason: String) : TrustStatus
}

/** The latest handshake of a [PluginSession]. */
public data class HandshakeResult(
    /** What the plugin reported; `setupIntent` is null when it was rejected. */
    val info: PluginInfo,
    /** The plugin offered a `setupIntent` created by another app; it was dropped (anti-phishing). */
    val setupIntentRejected: Boolean = false,
) {
    /** Whether the plugin needs the user to finish setup (`STATE_NEEDS_SETUP`). */
    public val needsSetup: Boolean get() = info.state == PluginInfo.STATE_NEEDS_SETUP
}

/** An install the host started or re-attached, with the latest progress the plugin reported. */
public data class ActiveInstall(
    val installId: String,
    val pluginId: String,
    val sourceGameId: String,
    val variantId: String,
    /** Host-owned directory the plugin writes into through its file broker. */
    val gameDir: File,
    /** An `InstallState.STATUS_*` value. */
    val status: Int = InstallState.STATUS_QUEUED,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    val filesDone: Int = 0,
    val filesTotal: Int = 0,
    val speedBps: Long = 0,
    val etaSeconds: Int = -1,
    /** Why it failed, or a transient problem (plugin unreachable) while it is still pending. */
    val error: PluginError? = null,
    /** `Game.id` in the SDK library once [status] is `STATUS_DONE`. */
    val gameId: String? = null,
    /** Store-provided display title when supplied to [PluginHost.install]. */
    val title: String? = null,
) {
    /** Done, failed or cancelled: the plugin will report nothing more. */
    public val isTerminal: Boolean get() = status in InstallState.STATUS_DONE..InstallState.STATUS_CANCELLED
}

/** One validated official launch option reported by a game-source plugin (e.g. DX11 vs Vulkan). */
@Serializable
public data class StoredLaunchTarget(
    val exeRelPath: String,
    val workingDirRel: String? = null,
    val args: List<String> = emptyList(),
    val label: String = "",
    val primary: Boolean = false,
)

/** Where a plugin-installed `Game` came from; persisted in `plugin-host/games.json` keyed by `Game.id`. */
@Serializable
public data class ManagedGameRecord(
    val pluginId: String,
    val sourceGameId: String,
    val variantId: String,
    /** Build the directory holds; sent back as `installedToken` for differential updates. */
    val buildToken: String,
    /** Last install id, used for `FORGET` on uninstall. */
    val installId: String,
    /** Absolute path of the host-owned game directory (the game's `D:` root). */
    val gameDir: String,
    /** All validated launch options reported at install time (append-only for older `games.json`). */
    val launchTargets: List<StoredLaunchTarget> = emptyList(),
    /** Index into [launchTargets] currently selected by the user. */
    val selectedLaunchIndex: Int = 0,
    /** Optional ARM64 / mobile compatibility tier (`CompatTier.*`, 0 = unknown). */
    val compatTier: Int = 0,
    /** Optional short compatibility note reported by the source. */
    val compatNote: String? = null,
    /** Optional controller support level (`ControllerSupport.*`, 0 = unknown). */
    val controllerSupport: Int = 0,
    /** True when the source recommends direct/absolute pointer touch input. */
    val preferDirectTouch: Boolean = false,
) {
    /** Currently active launch option, or null when the install predates multi-target storage. */
    public val selectedLaunchTarget: StoredLaunchTarget?
        get() =
            launchTargets.getOrNull(selectedLaunchIndex)
                ?: launchTargets.firstOrNull { it.primary }
                ?: launchTargets.firstOrNull()
}

/** Per-launch overrides produced by [PluginHost.prepareLaunch], plus its cleanup handle. */
public data class PreparedPluginLaunch(
    val sessionId: String,
    val pluginId: String,
    val sourceGameId: String,
    val extras: LaunchExtras,
    internal val sessionDir: File,
)
