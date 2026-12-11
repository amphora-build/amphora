package build.amphora.sdk.library

import androidx.annotation.StringRes
import build.amphora.sdk.R
import java.io.File
import kotlinx.serialization.Serializable

/**
 * A Windows program the user added. [id] is assigned once and keys per-game
 * settings and statistics, so they survive the exe being updated; [exeSha256]
 * is the identity used to match our per-game fixes (13 §2).
 */
@Serializable
public data class Game(
    val id: String,
    val title: String,
    /** Absolute Unix path of the executable. */
    val exePath: String,
    val exeSha256: String,
    val exeSize: Long,
    val arch: PeArch,
    /**
     * The Steam AppID known before launch: passed to [GameLibrary.add] or read
     * from `steam_appid.txt` next to the exe (explicitly passed wins).
     */
    val detectedAppId: Long? = null,
    val addedAt: Long,
    val lastPlayedAt: Long? = null,
    val playSeconds: Long = 0,
    /**
     * Prefix the game runs in: its own, named after [id], when added. Separate
     * from [id] so games can share one (12 §3.3).
     */
    val prefixId: String = DEFAULT_PREFIX,
    /**
     * Explicit game root directory mounted as drive `D:`. Null means infer from
     * [exePath] by climbing standard binary subdirectories (e.g. `bin/x64/`,
     * `Binaries/Win64/`).
     */
    val rootPath: String? = null,
    /** Whether the user hid this game from the primary library view (non-destructive). */
    val hidden: Boolean = false,
) {
    val exeName: String get() = File(exePath).name

    /** Directory containing the executable itself; used as the process working directory. */
    val exeDirectory: File get() = File(exePath).parentFile ?: File("/")

    /** Game root directory mounted as drive `D:` so `../data` paths resolve inside `D:`. */
    val directory: File get() = rootPath?.let(::File) ?: inferRoot(File(exePath))

    /** Shared helpers and the [DEFAULT_PREFIX] tools run in. */
    public companion object {
        /** The prefix built-in tools run in. */
        public const val DEFAULT_PREFIX: String = "default"

        private val binaryDirNames =
            setOf(
                "bin", "bin32", "bin64", "binaries",
                "x64", "x86", "x86_64", "amd64", "i386",
                "win32", "win64", "win_x64", "win_x86", "windows", "win",
                "shipping", "release", "retail", "pc", "system", "system64",
            )

        /** Never climb into a shared storage root when inferring a game's `D:` root. */
        private val storageStopNames =
            setOf("0", "sdcard", "emulated", "storage", "download", "downloads", "games", "documents")

        /**
         * Infers the game root for [exe]: climbs standard binary subdirectories
         * (`bin/`, `bin/x64/`, `Binaries/Win64/`) and, for Unreal Engine layouts
         * (`<Root>/<Project>/Binaries/Win64/`), climbs one more level when a
         * sibling `Engine/` directory exists.
         */
        public fun inferRoot(exe: File): File {
            var dir = exe.parentFile ?: return File("/")
            var climbedBinaries = false
            while (true) {
                val name = dir.name.lowercase()
                if (name !in binaryDirNames) break
                val parent = dir.parentFile ?: break
                if (!canClimbTo(parent)) break
                if (name == "binaries") climbedBinaries = true
                dir = parent
            }
            if (climbedBinaries) {
                val parent = dir.parentFile
                if (parent != null && canClimbTo(parent) && hasEngineSibling(parent)) {
                    dir = parent
                }
            }
            return dir
        }

        private fun canClimbTo(dir: File): Boolean = dir.parentFile != null && dir.name.lowercase() !in storageStopNames

        private fun hasEngineSibling(dir: File): Boolean =
            dir.listFiles()?.any { it.isDirectory && it.name.equals("engine", ignoreCase = true) } == true
    }
}

/** Machine type from the PE header. */
@Serializable
public enum class PeArch(
    /** Canonical English machine name ("x64", "ARM64EC"), for logs and tests. */
    public val label: String,
    /** Runs without x86 translation. */
    public val native: Boolean,
) {
    X86("x86", false),
    X64("x64", false),
    Arm64("ARM64", true),
    Arm64ec("ARM64EC", true),
    Unknown("?", false),
}

/**
 * Programs that ship with Wine, runnable before any game is added: the
 * quickest way to see the runtime work and to poke at a prefix.
 */
public enum class BuiltinTool(
    /** Canonical English name, for logs and tests; host UIs use [titleRes]. */
    public val title: String,
    /** The localized form of [title]. */
    @get:StringRes public val titleRes: Int,
    /** Canonical English description, for logs and tests; host UIs use [detailRes]. */
    public val detail: String,
    /** The localized form of [detail]. */
    @get:StringRes public val detailRes: Int,
    /** Command line given to explorer /desktop. */
    public val command: List<String>,
) {
    Console(
        "Command Prompt",
        R.string.amphora_tool_console_title,
        "cmd in the Wine console",
        R.string.amphora_tool_console_detail,
        listOf("wineconsole.exe"),
    ),
    Notepad(
        "Notepad",
        R.string.amphora_tool_notepad_title,
        "Minimal GDI window",
        R.string.amphora_tool_notepad_detail,
        listOf("notepad.exe"),
    ),
    Explorer(
        "File Explorer",
        R.string.amphora_tool_explorer_title,
        "Browse prefix and mapped drives",
        R.string.amphora_tool_explorer_detail,
        listOf("winefile.exe"),
    ),
    Regedit(
        "Registry Editor",
        R.string.amphora_tool_regedit_title,
        "Inspect and edit prefix registry",
        R.string.amphora_tool_regedit_detail,
        listOf("regedit.exe"),
    ),
    Winecfg(
        "Wine Configuration",
        R.string.amphora_tool_winecfg_title,
        "Windows version, audio and DLL overrides",
        R.string.amphora_tool_winecfg_detail,
        listOf("winecfg.exe"),
    ),
    TaskManager(
        "Task Manager",
        R.string.amphora_tool_taskmgr_title,
        "Inspect processes and CPU usage",
        R.string.amphora_tool_taskmgr_detail,
        listOf("taskmgr.exe"),
    ),
    Control(
        "Control Panel",
        R.string.amphora_tool_control_title,
        "Game controllers and system applets",
        R.string.amphora_tool_control_detail,
        listOf("control.exe"),
    ),
    Minesweeper(
        "Minesweeper",
        R.string.amphora_tool_minesweeper_title,
        "winemine — quick mouse test",
        R.string.amphora_tool_minesweeper_detail,
        listOf("winemine.exe"),
    ),
}
