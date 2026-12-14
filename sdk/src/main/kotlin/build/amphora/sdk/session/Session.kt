package build.amphora.sdk.session

import android.app.Activity
import androidx.annotation.StringRes
import build.amphora.sdk.R
import build.amphora.sdk.library.BuiltinTool
import build.amphora.sdk.library.Game
import build.amphora.sdk.settings.EffectiveConfig
import java.io.File
import java.lang.ref.WeakReference
import kotlinx.serialization.Serializable

/** What a session runs: a game from the library, or a program that ships with Wine. */
public sealed interface LaunchTarget {
    public val title: String

    /** A game from the library. */
    public data class Play(val game: Game) : LaunchTarget {
        override val title: String get() = game.title
    }

    /** A program that ships with Wine (cmd, notepad, winecfg…), optionally inside a specific [game]'s prefix. */
    public data class Tool(val tool: BuiltinTool, val game: Game? = null) : LaunchTarget {
        override val title: String get() = game?.let { "${tool.title} · ${it.title}" } ?: tool.title
    }
}

/**
 * How the host hands its screen over to the session window. Everything is
 * optional: by default the session starts in a task of its own with the SDK's
 * enter animation.
 *
 * @param hostActivity the activity the launch came from; the session then
 *   shares its task, so the host's own transition and Back work in one task.
 *   It is held weakly: preparing a launch can take a long time (the first one
 *   on a runtime builds the template prefix), and the SDK must not keep a host
 *   alive that the user has left. If it is gone or finishing when the session
 *   starts, the session gets its own task instead.
 */
public class LaunchPresentation(
    /**
     * ARGB the session window starts flooded with, continuing the host's own
     * transition; no window animations. Null (the default) uses the
     * `Theme.Amphora.Session` window background and the SDK's enter animation.
     */
    public val floodColor: Int? = null,
    hostActivity: Activity? = null,
    /**
     * Suspends right before the session activity starts, e.g. until the host's
     * transition covers the screen. It runs in the coroutine context of the
     * [SessionController.launch] caller and has no built-in timeout: callers
     * should bound it themselves (`withTimeout`) — a suspending block that
     * never returns stalls the launch in `Launching` forever.
     */
    public val awaitReadyToPresent: (suspend () -> Unit)? = null,
    /** When the user asked for the launch (wall clock); the session's timer counts from it. */
    public val launchStartedAt: Long? = null,
    /**
     * Asked right before the session activity starts (with a [floodColor] only): true when the
     * host is showing launch progress laid out like the session's boot screen (cover, title,
     * step list), so the boot screen takes over in place instead of gathering the flood into
     * the cover first.
     */
    public val hostShowsProgress: () -> Boolean = { false },
    /**
     * Asked right before the session activity starts: an image the boot and ending screens show
     * as the game's cover, e.g. the host library's own art, so the flood lands on (and the game
     * shrinks back into) the cover it left from. It must stay readable for the session's
     * lifetime. Null (the default) uses the SDK's own lookup next to the executable.
     */
    public val coverArt: () -> File? = { null },
) {
    private val host: WeakReference<Activity>? = hostActivity?.let(::WeakReference)

    /** The host, if it was given and is still usable. */
    internal val hostActivity: Activity?
        get() = host?.get()?.takeUnless { it.isFinishing || it.isDestroyed }
}

/** Where a live session is in its life. */
@Serializable
public enum class SessionPhase(
    /** Canonical English name, for logs and tests; host UIs use [labelRes]. */
    public val label: String,
    /** The localized form of [label]. */
    @get:StringRes public val labelRes: Int,
) {
    /** The session process is up; Wine has not shown its desktop yet. */
    Starting("Starting", R.string.amphora_session_phase_starting),

    /** Wine's desktop is up; the session is usable. */
    Running("Running", R.string.amphora_session_phase_running),

    /** Being ended. */
    Ending("Ending", R.string.amphora_session_phase_ending),
}

/** What a launch is doing before the session process takes over. */
public enum class LaunchStep(
    /** Canonical English name, for logs and tests; host UIs use [labelRes]. */
    public val label: String,
    /** The localized form of [label]. */
    @get:StringRes public val labelRes: Int,
    /** Takes long enough to be worth explaining. */
    public val slow: Boolean = false,
) {
    /** Resolving settings and planning the launch. */
    Planning("Preparing launch", R.string.amphora_launch_step_planning),

    /** Wine initializes the template prefix: once per installed runtime. */
    Template("Initializing Windows environment", R.string.amphora_launch_step_template, slow = true),

    /** A prefix is made from the template. */
    Prefix("Creating prefix", R.string.amphora_launch_step_prefix),

    /** Wine Mono's support package is registered in the prefix. */
    Mono("Configuring Wine Mono", R.string.amphora_launch_step_mono),

    /** Fossilize replays saved or pooled pipelines into Turnip's shader cache. */
    Shaders("Preparing shaders", R.string.amphora_launch_step_shaders, slow = true),

    /** The session spec is handed to the `:wine` process. */
    Starting("Starting session", R.string.amphora_launch_step_starting),
}

/**
 * When a launch is expected to show the game: the remaining steps and the boot, each from the
 * median of its last measurements on this device (and for this game, where that matters), with
 * built-in defaults filling the gaps. Remade at every [LaunchStep] change; between changes hosts
 * count down from it, and once it has passed they should say the launch is taking longer than
 * usual rather than count below zero.
 */
public data class LaunchEstimate(
    /** When the estimate was made (wall clock). */
    val since: Long,
    /** How long the rest of the launch, up to the game's first frame, was expected to take from [since]. */
    val remainingMs: Long,
    /** Every part came from this device's own history; false when defaults filled in. */
    val measured: Boolean,
    /** The launch includes one-time setup: the Windows environment or the game's prefix. */
    val firstLaunch: Boolean,
) {
    /** When the game's first frame is expected (wall clock). */
    val readyAt: Long get() = since + remainingMs
}

/** Where sessions are. There is at most one: Wine's driver binds one socket per device. */
public sealed interface SessionState {
    /** No session. [last] is the most recent one that ended. */
    public data class Idle(val last: EndedSession?) : SessionState

    /**
     * Between "launch" and the session process reporting in; [step] says what is being done,
     * [steps] lists every step this launch goes through in order (done, current and still
     * expected: one-time setup only when it is needed), and [estimate] says when the game
     * should show up.
     */
    public data class Launching(
        val title: String,
        val step: LaunchStep = LaunchStep.Planning,
        val steps: List<LaunchStep> = listOf(step),
        val estimate: LaunchEstimate? = null,
    ) : SessionState

    /** A session is running (or ending) in `:wine`; [session] describes it. */
    public data class Live(val session: LiveSession) : SessionState
}

/** A running session, as `sessions/current.json` last reported it. */
public data class LiveSession(
    val id: String,
    val title: String,
    /** The library game it plays; null for built-in tools. */
    val gameId: String?,
    /** The `:wine` process id. */
    val pid: Int,
    /** When the session process reported in (wall clock). */
    val startedAt: Long,
    val phase: SessionPhase,
    /** Wine desktop size, "1280x720", once it exists. */
    val desktop: String?,
    /** Its session log (see [build.amphora.sdk.logs.LogStore]). */
    val logFile: File,
    /** Host path of the executable that ran instead of the game's own, or null for the game itself. */
    val executableOverride: String? = null,
    /** True for a [LaunchExtras.auxiliary] run (a config tool or installer, not play). */
    val auxiliary: Boolean = false,
)

/** Deterministic cause of an abnormal session end; null when no known fatal signal was observed. */
public enum class SessionProblem(
    /** Canonical English name, for logs and tests; host UIs use [labelRes]. */
    public val label: String,
    /** The localized form of [label]. */
    @get:StringRes public val labelRes: Int,
) {
    OutOfMemory("Killed by Android (out of memory)", R.string.amphora_problem_oom),
    ProcessLimit("Killed by Android (process or battery limit)", R.string.amphora_problem_process_limit),
    NativeCrash("Engine or GPU driver crashed", R.string.amphora_problem_native_crash),
    Anr("Session stopped responding", R.string.amphora_problem_anr),
    AppCrash("Program crashed", R.string.amphora_problem_app_crash),
    MissingDll("Missing required Windows DLL", R.string.amphora_problem_missing_dll),
    MissingMono("Requires Wine Mono (.NET Framework)", R.string.amphora_problem_missing_mono),
    VulkanFailed("Turnip Vulkan driver failed to initialize", R.string.amphora_problem_vulkan),
}

/** A session that ended: how long it ran, whether it reached the desktop, and why it failed. */
public data class EndedSession(
    val id: String,
    val title: String,
    /** The library game it played; null for built-in tools. */
    val gameId: String?,
    val startedAt: Long,
    val endedAt: Long,
    /** False when Wine never showed its desktop: the start failed. */
    val reachedDesktop: Boolean,
    val logFile: File,
    /** Non-null when OS exit metadata or a closed set of deterministic Wine fatal lines explains an abnormal end. */
    val problem: SessionProblem? = null,
    /** Host path of the executable that ran instead of the game's own, or null for the game itself. */
    val executableOverride: String? = null,
    /** True for a [LaunchExtras.auxiliary] run: no play time was credited for it. */
    val auxiliary: Boolean = false,
) {
    /** How long the session ran, in whole seconds. */
    val seconds: Long get() = ((endedAt - startedAt) / 1000).coerceAtLeast(0)
}

/** How [SessionController.launch] ended. */
public sealed interface LaunchResult {
    /** The session process was started; [warnings] are non-fatal things worth telling the user. */
    public data class Started(val sessionId: String, val warnings: List<String>) : LaunchResult

    /** Another session is running; end it first. */
    public data class Busy(val session: LiveSession) : LaunchResult

    /** No runtime is installed; install one first. */
    public data object RuntimeNotReady : LaunchResult

    /** The launch could not be prepared or started. */
    public data class Failed(val message: String) : LaunchResult
}

/** What [SessionController.launch] would run, without running it. */
public data class LaunchPreview(
    val config: EffectiveConfig,
    /** The command line, one argument per element. */
    val argv: List<String>,
    val workingDir: String,
    val warnings: List<String>,
)

/** Windows registry hive supported for pre-launch prefix patching. */
public enum class RegistryHive {
    /** `HKEY_CURRENT_USER` (`user.reg`). */
    HKCU,

    /** `HKEY_LOCAL_MACHINE` (`system.reg`). */
    HKLM,
}

/**
 * A Windows registry key or value applied to the game's Wine prefix before a session starts.
 * Only game-writable subtrees allowed by the prefix registry policy (`Software\<vendor>\...`
 * and `Software\Wow6432Node\<vendor>\...`, excluding Wine/OS/runtime subtrees) are accepted;
 * other keys are skipped with a launch warning.
 */
public data class LaunchRegistryEntry(
    val hive: RegistryHive,
    /** Backslash-separated key path without hive prefix, e.g. `Software\Vendor\App`. */
    val keyPath: String,
    /** Value name (`""` for the default `@` value, `null` to only ensure the key exists). */
    val valueName: String? = null,
    /** Non-null writes a `REG_SZ` string value; mutually exclusive with [dwordValue]. */
    val stringValue: String? = null,
    /** Non-null writes a `REG_DWORD` 32-bit value; mutually exclusive with [stringValue]. */
    val dwordValue: Int? = null,
)

/**
 * Optional per-launch overrides supplied by the host without modifying persisted game settings
 * or files on disk.
 */
public data class LaunchExtras(
    /** Host executable path to run instead of the game's primary executable, or null for the game itself. */
    val executableOverride: File? = null,
    /** Arguments prepended before the game's configured arguments. */
    val args: List<String> = emptyList(),
    /** Host working directory override, or null to use the target's default working directory. */
    val workingDirOverride: File? = null,
    /** Extra environment variables; engine-owned and setting-owned variables are never overwritten. */
    val env: Map<String, String> = emptyMap(),
    /** Environment variable names whose values are redacted in session logs. */
    val redactedEnvKeys: Set<String> = emptySet(),
    /** Scoped registry entries applied to the prefix before Wine starts. */
    val registryEntries: List<LaunchRegistryEntry> = emptyList(),
    /** When true, auto-enables the on-screen virtual gamepad at startup if no physical gamepad is connected. */
    val preferVirtualGamepad: Boolean = false,
    /**
     * Marks a run that is not play, such as a configuration tool or a redistributable installer
     * started with [executableOverride]: the session credits no play time and does not update
     * [build.amphora.sdk.library.Game.lastPlayedAt]. A plugin-declared launch target is play and
     * leaves this false.
     */
    val auxiliary: Boolean = false,
) {
    /** Defaults for [LaunchExtras]. */
    public companion object {
        /** No overrides. */
        public val Empty: LaunchExtras = LaunchExtras()
    }
}
