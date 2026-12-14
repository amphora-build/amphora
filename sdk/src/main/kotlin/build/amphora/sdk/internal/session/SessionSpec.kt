package build.amphora.sdk.internal.session

import build.amphora.sdk.session.SessionPhase
import build.amphora.sdk.settings.Resolution
import kotlinx.serialization.Serializable

/**
 * Everything the `:wine` process needs to run one session, fully resolved in
 * the app process (settings, paths, environment). The session process does
 * no policy: it loads the driver, starts the command and hosts the windows.
 */
@Serializable
internal data class SessionSpec(
    val id: String,
    val title: String,
    val gameId: String?,
    val runtimeName: String,
    val loader: String,
    val server: String,
    /** Directory holding ntdll.so, win32u.so, wineandroid.so. */
    val unixLibDir: String,
    val prefixDir: String,
    /** Unix working directory of the Wine process. */
    val workingDir: String,
    /** Program and arguments, run inside the desktop by explorer. */
    val command: List<String>,
    val env: Map<String, String>,
    /** The Wine desktop, resolved against the screen when planned. */
    val desktopWidth: Int,
    val desktopHeight: Int,
    val scale: String,
    val dpi: Int,
    /** The frame rate setting (`screen`, `game`, `unlimited` or a number), for the host's refresh rate vote. */
    val frameRate: String,
    /** Performance HUD mode: `off`, `fps`, or `detail`. */
    val hud: String = "off",
    /** Touch input mode: `direct`, `trackpad`, or `rts`. */
    val touchMode: String = "direct",
    /** KBM overlay and gamepad-to-KBM preset (`auto`, `rts`, `dsp`, `factorio`, `rimworld`, `rts-classic`). */
    val kbmPreset: String = "auto",
    /** Physical controller behavior: `auto`, `native`, or `kbm`. */
    val gamepadMode: String = "auto",
    /** Auto-enable the on-screen virtual gamepad when starting with no physical gamepad connected. */
    val preferVirtualGamepad: Boolean = false,
    /** Whether to SIGSTOP Wine game processes when the session goes to background. */
    val backgroundPause: Boolean = true,
    /** Cached PE icon PNG path for the game-first boot screen, if available. */
    val iconPath: String? = null,
    /** Host executable path (used to locate an optional offline cover/poster image). */
    val exePath: String? = null,
    /** Host path of [build.amphora.sdk.session.LaunchExtras.executableOverride], when one ran instead of the game. */
    val executableOverride: String? = null,
    /** [build.amphora.sdk.session.LaunchExtras.auxiliary]: no play time or last-played credit. */
    val auxiliary: Boolean = false,
    val logFile: String,
    val recordFile: String,
    val lockFile: String,
    val createdAt: Long,
    /** Pre-launch preparation timings measured in the app process before starting `:wine`. */
    val prepTimings: PrepTimings = PrepTimings(),
    /** What the boot screen continues with: the preparation steps that ran and the expected boot time. */
    val boot: BootForecast = BootForecast(),
    /** Host-provided cover image ([build.amphora.sdk.session.LaunchPresentation.coverArt]), if any. */
    val coverArt: String? = null,
) {
    val desktop: Resolution get() = Resolution(desktopWidth, desktopHeight)

    /**
     * argv: the loader through the system linker (W^X: app files cannot be
     * execve()d directly), explorer hosting the command in a desktop of the
     * planned size. The size must be explicit: without one, explorer makes an
     * 800x600 virtual desktop and the driver's screen size is ignored.
     *
     * Games use a non-"shell" desktop name so Wine's explorer skips the
     * Windows taskbar and Start button; built-in desktop tools keep "shell".
     */
    fun argv(): List<String> = listOf(
        LINKER,
        loader,
        "c:\\windows\\system32\\explorer.exe",
        "/desktop=${if (gameId != null) DESKTOP_GAME else DESKTOP_TOOL},${desktopWidth}x$desktopHeight,android",
    ) + command

    companion object {
        const val LINKER = "/system/bin/linker64"
        const val DESKTOP_GAME = "amphora"
        const val DESKTOP_TOOL = "shell"
    }
}

/** `sessions/current.json`, written by the `:wine` process while it lives. */
@Serializable
internal data class SessionRecord(
    val spec: SessionSpec,
    val pid: Int,
    val startedAt: Long,
    /** Heartbeat, so the end time is known even if nobody watched the process die. */
    val lastSeen: Long,
    val phase: SessionPhase,
    /** "1280x720" once the desktop exists. */
    val desktop: String? = null,
    /** Total accepted native 3D presents seen in this session (even when shorter than pacing warmup). */
    val presents: Long = 0L,
    /** Latest [FramePacingTracker] summary line; the app process logs it once the session has ended. */
    val pacing: String? = null,
    /** Latest [SessionDiagnostics] summary lines; the app process logs them once the session has ended. */
    val diagnostics: List<String> = emptyList(),
    /** From the session process starting to the game's first frame, once it got there; 0 before. */
    val bootMs: Long = 0L,
)
