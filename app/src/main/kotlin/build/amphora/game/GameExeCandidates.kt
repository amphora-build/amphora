package build.amphora.game

import build.amphora.sdk.library.Game
import build.amphora.sdk.library.PeArch
import build.amphora.sdk.session.EndedSession
import build.amphora.sdk.session.SessionProblem
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Role classification for executables discovered inside a game's directory. */
enum class ExeRole {
    /** Likely main game entry or alternate version (e.g. CHS patch / DX11 / 64-bit). */
    Primary,

    /** Config utility, settings dialog, launcher, or helper best run one-shot. */
    Utility,
}

/** One PE executable inside a game folder, ranked for [LaunchOptionsSheet]. */
data class ExeCandidate(
    val file: File,
    val relativePath: String,
    val sizeBytes: Long,
    val arch: PeArch?,
    val isCurrent: Boolean,
    val role: ExeRole,
    val languageTag: String?,
) {
    val name: String get() = file.name
}

/**
 * Bounded, on-demand scanner for `.exe` files inside a single game's folder.
 *
 * Results stay in memory only (never persisted) so switching executables or
 * launching `Config.exe` one-shot requires zero library schema churn.
 */
object GameExeScanner {
    private const val MAX_DEPTH = 3
    private const val MAX_ENTRIES = 400
    private const val CACHE_TTL_MS = 15_000L
    private const val QUICK_EXIT_SECONDS = 15L

    private data class CacheEntry(val scannedAt: Long, val items: List<ExeCandidate>)

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    private val skipDirs =
        setOf(
            "_commonredist",
            "redist",
            "directx",
            "__installer",
            "dotnet",
            "vcredist",
            "assets",
            "asset",
            "movies",
            "movie",
            "video",
            "videos",
            "audio",
            "sound",
            "sounds",
            "voice",
            "voices",
            "bgm",
            "se",
            "cg",
            "bg",
            "saves",
            "save",
            "savedata",
            "logs",
            "log",
            "cache",
            "shadercache",
            "node_modules",
            ".git",
        )

    private val noisePrefixes =
        listOf(
            "unins",
            "uninstall",
            "unitycrashhandler",
            "crashpad",
            "crashreport",
            "crashhandler",
            "vcredist",
            "vc_redist",
            "dxsetup",
            "dotnetfx",
            "ue4prereq",
            "ueprereq",
            "easyanticheat",
            "battleye",
            "createdump",
            "zsync",
            "steamerrorreporter",
            "dxwebsetup",
            "oalinst",
            "physxsetup",
            "notification_helper",
        )

    /** Whole-word tokens (after splitting on separators and camelCase) that mark a helper tool. */
    private val utilityTokens =
        setOf(
            "config", "configs", "configuration", "configurator", "doconfig", "setup", "setting", "settings",
            "option", "options", "launcher", "updater", "update", "patcher", "editor", "tool", "tools", "utility",
            "server", "dedicated", "benchmark", "orgview", "manual", "readme", "register", "regsetup",
            "install", "installer", "loader",
        )

    /** Suffixes that still mark a tool when glued to a brand ("REDlauncher", "GameConfig"). */
    private val utilitySuffixes = listOf("launcher", "config", "updater", "patcher", "settings", "setup", "installer")

    /** CJK words matched as substrings: these scripts have no word separators. */
    private val utilityCjk = listOf("設定", "设置", "環境", "环境", "コンフィグ", "安装", "インストール")

    private val camelBoundary = Regex("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")
    private val tokenSeparators = Regex("[^\\p{L}\\p{N}]+")

    private val simplifiedChineseRe =
        Regex(
            "(?:^|[\\s._\\-()\\[\\]])(chs|sc|zh[-_]?cn|cn|gb)(?=$|[\\s._\\-()\\[\\]])|汉化|简中|中文",
            RegexOption.IGNORE_CASE,
        )
    private val traditionalChineseRe =
        Regex("(?:^|[\\s._\\-()\\[\\]])(cht|tc|zh[-_]?tw|big5)(?=$|[\\s._\\-()\\[\\]])|繁中|繁體", RegexOption.IGNORE_CASE)

    fun invalidate(gameDir: File) {
        val prefix = canonicalPath(gameDir) + "|"
        cache.keys.removeIf { it.startsWith(prefix) }
    }

    /**
     * Lists non-noise `.exe` candidates inside [game]'s folder, checking PE headers
     * via [inspect]. Cached briefly in memory per `(directory, exePath)`.
     */
    suspend fun scan(
        game: Game,
        inspect: suspend (File) -> PeArch?,
        forceRefresh: Boolean = false,
    ): List<ExeCandidate> {
        val root = game.directory
        val rootCanon = canonicalPath(root)
        val currentCanon = canonicalPath(File(game.exePath))
        val key = "$rootCanon|$currentCanon"
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            cache[key]?.takeIf { now - it.scannedAt < CACHE_TTL_MS }?.let { return it.items }
        }
        val items = scanDirectory(root, currentCanon, inspect)
        cache[key] = CacheEntry(now, items)
        return items
    }

    internal suspend fun scanDirectory(
        root: File,
        currentExeCanonical: String,
        inspect: suspend (File) -> PeArch?,
    ): List<ExeCandidate> {
        if (!root.isDirectory) return emptyList()
        val rootCanon = canonicalPath(root)
        val found = ArrayList<File>()
        val queue = ArrayDeque<Pair<File, Int>>()
        queue.add(root to 0)
        var visited = 0

        while (queue.isNotEmpty() && visited < MAX_ENTRIES) {
            val (dir, depth) = queue.removeFirst()
            val children = dir.listFiles() ?: continue
            for (child in children) {
                visited++
                if (visited > MAX_ENTRIES) break
                val name = child.name
                if (name.startsWith('.')) continue
                if (child.isDirectory) {
                    if (depth < MAX_DEPTH && name.lowercase(Locale.ROOT) !in skipDirs) {
                        queue.add(child to (depth + 1))
                    }
                } else if (child.isFile && name.endsWith(".exe", ignoreCase = true)) {
                    found += child
                }
            }
        }

        val candidates = ArrayList<ExeCandidate>(found.size)
        for (file in found) {
            val canon = canonicalPath(file)
            val isCurrent = canon == currentExeCanonical
            if (!isCurrent && isNoiseExe(file.nameWithoutExtension)) continue
            val arch = inspect(file)
            if (!isCurrent && arch == null) continue
            val rel =
                canon.removePrefix(rootCanon)
                    .trimStart(File.separatorChar)
                    .ifEmpty { file.name }
            candidates +=
                ExeCandidate(
                    file = file,
                    relativePath = rel,
                    sizeBytes = file.length(),
                    arch = arch,
                    isCurrent = isCurrent,
                    role = classifyRole(file.nameWithoutExtension),
                    languageTag = detectLanguageTag(file.nameWithoutExtension),
                )
        }

        return candidates.sortedWith(
            compareByDescending<ExeCandidate> { it.isCurrent }
                .thenBy { it.role.ordinal }
                .thenBy { it.relativePath.count { c -> c == File.separatorChar } }
                .thenByDescending { it.languageTag != null }
                .thenByDescending { it.sizeBytes }
                .thenBy { it.name.lowercase(Locale.ROOT) },
        )
    }

    /**
     * True when [ended] looks like a wrong-executable launch failure (failed to reach
     * desktop, crashed, or exited within 15s) and does not already have a higher-priority
     * MissingDll / MissingMono fix.
     */
    fun shouldSuggestExeSwitch(ended: EndedSession, otherCandidatesCount: Int): Boolean {
        if (otherCandidatesCount <= 0) return false
        if (ended.gameId == null || ended.auxiliary) return false
        val problem = ended.problem
        if (problem == SessionProblem.MissingDll || problem == SessionProblem.MissingMono) return false
        return !ended.reachedDesktop || problem == SessionProblem.AppCrash || ended.seconds < QUICK_EXIT_SECONDS
    }

    internal fun isNoiseExe(stem: String): Boolean {
        val lower = stem.lowercase(Locale.ROOT)
        return noisePrefixes.any { lower.startsWith(it) || lower.contains("uninstall") }
    }

    internal fun classifyRole(stem: String): ExeRole {
        if (utilityCjk.any { stem.contains(it) }) return ExeRole.Utility
        val tokens =
            stem.split(tokenSeparators)
                .flatMap { it.split(camelBoundary) }
                .map { it.lowercase(Locale.ROOT) }
                .filter { it.isNotEmpty() }
        val utility =
            tokens.any { token ->
                token in utilityTokens || utilitySuffixes.any { token.length > it.length && token.endsWith(it) }
            }
        return if (utility) ExeRole.Utility else ExeRole.Primary
    }

    /**
     * Whether an ended session looks like the wrong executable started: it reached the desktop
     * without a known problem but quit within [QUICK_EXIT_SECONDS], and the folder holds other
     * candidates. Auxiliary runs (config tools, installers) never count. Shared by Home and the
     * game page so both offer the same recovery.
     */
    suspend fun quickExitSuggested(ended: EndedSession, game: Game, inspect: suspend (File) -> PeArch?): Boolean {
        if (ended.auxiliary || ended.gameId != game.id) return false
        if (!ended.reachedDesktop || ended.problem != null || ended.seconds >= QUICK_EXIT_SECONDS) return false
        return withContext(Dispatchers.IO) { scan(game, inspect).any { !it.isCurrent } }
    }

    internal fun detectLanguageTag(stem: String): String? = when {
        simplifiedChineseRe.containsMatchIn(stem) -> "CHS"
        traditionalChineseRe.containsMatchIn(stem) -> "CHT"
        else -> null
    }

    private fun canonicalPath(file: File): String = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
}
