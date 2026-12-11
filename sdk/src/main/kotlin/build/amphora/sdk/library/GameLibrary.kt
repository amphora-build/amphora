package build.amphora.sdk.library

import android.content.Context
import build.amphora.sdk.R
import build.amphora.sdk.internal.AmphoraJson
import build.amphora.sdk.internal.AmphoraLog
import build.amphora.sdk.internal.AmphoraPaths
import build.amphora.sdk.internal.io.sha256
import build.amphora.sdk.internal.io.writeAtomically
import build.amphora.sdk.internal.io.writeTextAtomically
import build.amphora.sdk.internal.sdkString
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

/** How [GameLibrary.add] ended. */
public sealed interface AddResult {
    /** The exe was added; [game] is the new entry. */
    public data class Added(val game: Game) : AddResult

    /** The exe is already in the library (same canonical path); [game] is the existing entry. */
    public data class AlreadyAdded(val game: Game) : AddResult

    /** The exe cannot be added; [reason] is a localized message for the user. */
    public data class Rejected(val reason: String) : AddResult
}

@Serializable
internal data class LibraryFile(val format: Int = 1, val games: List<Game> = emptyList())

/** The games the user added, persisted in `library.json`. */
public class GameLibrary internal constructor(
    private val paths: AmphoraPaths,
    private val io: CoroutineContext,
    scope: CoroutineScope,
    private val sessionBusy: suspend () -> Boolean = { false },
    private val context: Context? = null,
    /** Called with the removed game and the games that remain. */
    private val onRemoved: suspend (Game, List<Game>) -> Unit,
) {
    private val mutex = Mutex()
    private val _games = MutableStateFlow<List<Game>?>(null)
    private val noIconCache = ConcurrentHashMap.newKeySet<String>()

    /** Null until loaded; then sorted by last played, then title. */
    public val games: StateFlow<List<Game>?> = _games.asStateFlow()

    init {
        scope.launch { load() }
    }

    /** The game with [id], or null. */
    public fun find(id: String): Game? = _games.value?.firstOrNull { it.id == id }

    /** Expected cache location for [game]'s extracted cover icon. */
    public fun iconFile(game: Game): File = paths.cover(game.id)

    /**
     * Returns the cached PNG icon for [game], extracting it lazily from the PE
     * executable's `.rsrc` section when not cached yet, or null if unavailable.
     */
    public suspend fun ensureIcon(game: Game): File? = withContext(io) {
        val target = paths.cover(game.id)
        if (target.isFile && target.length() > 0L) return@withContext target
        val missKey = "${game.id}:${game.exeSha256}"
        if (missKey in noIconCache) return@withContext null
        extractIconNow(game, target).also { extracted ->
            if (extracted == null) noIconCache.add(missKey)
        }
    }

    /** The machine type of [exe], or null when it is not a Windows executable. Reads only the header. */
    public suspend fun inspect(exe: File): PeArch? = withContext(io) { PeInfo.arch(exe) }

    /**
     * Adds [exe]: checks it is a PE executable, hashes it, picks a title. A
     * game is its file, however the path to it is spelled: `/sdcard/…` and
     * `/storage/emulated/0/…` are the same game.
     *
     * [detectedAppId] is the Steam AppID the caller already knows (e.g. from
     * an installed depot); a positive value wins over `steam_appid.txt`
     * auto-detection. Null (default) keeps file detection.
     * [title] overrides [suggestTitle] when non-blank.
     */
    public suspend fun add(
        exe: File,
        rootDir: File? = null,
        detectedAppId: Long? = null,
        title: String? = null,
    ): AddResult {
        load()
        val path = withContext(io) { canonicalPath(exe) }
        _games.value?.firstOrNull { it.exePath == path }?.let { return AddResult.AlreadyAdded(it) }
        if (!exe.isFile) {
            return AddResult.Rejected(
                context.sdkString(R.string.amphora_err_file_unreadable, "File not found or unreadable"),
            )
        }
        val resolvedRoot =
            rootDir?.let { dir ->
                val canon = withContext(io) { canonicalPath(dir) }
                if (!File(path).toPath().startsWith(File(canon).toPath())) {
                    return AddResult.Rejected(
                        context.sdkString(
                            R.string.amphora_err_root_mismatch,
                            "Game root directory does not contain this executable",
                        ),
                    )
                }
                canon
            }
        val arch =
            withContext(io) { PeInfo.arch(exe) }
                ?: return AddResult.Rejected(
                    context.sdkString(R.string.amphora_err_not_windows_exe, "Not a valid Windows executable"),
                )
        return try {
            val game =
                withContext(io) {
                    val id = UUID.randomUUID().toString().replace("-", "").take(12)
                    val root = resolvedRoot?.let(::File) ?: Game.inferRoot(File(path))
                    Game(
                        id = id,
                        title = title?.trim()?.takeIf { it.isNotEmpty() } ?: suggestTitle(exe),
                        exePath = path,
                        exeSha256 = sha256(exe),
                        exeSize = exe.length(),
                        arch = arch,
                        detectedAppId =
                        detectedAppId?.takeIf { it > 0 } ?: detectAppId(File(path).parentFile, root),
                        addedAt = System.currentTimeMillis(),
                        // A prefix of its own (12 §3.3): thin prefixes make that cheap.
                        prefixId = id,
                        rootPath = resolvedRoot,
                    )
                }
            withContext(io) { extractIconNow(game, paths.cover(game.id)) }
            var existing: Game? = null
            mutate { current ->
                val dup = current.firstOrNull { it.exePath == path }
                if (dup != null) {
                    existing = dup
                    current
                } else {
                    current + game
                }
            }
            existing?.let {
                paths.cover(game.id).delete()
                return AddResult.AlreadyAdded(it)
            }
            AddResult.Added(game)
        } catch (e: IOException) {
            AmphoraLog.e("could not add $path", e)
            val detail = e.message ?: e.javaClass.simpleName
            AddResult.Rejected(context.sdkString(R.string.amphora_err_io, "I/O error: $detail", detail))
        }
    }

    /** Returns why it failed, or null. A blank title is ignored. */
    public suspend fun rename(id: String, title: String): String? {
        val clean = title.trim()
        if (clean.isEmpty()) return null
        return guarded("rename $id") {
            mutate { games ->
                games.map {
                    if (it.id ==
                        id
                    ) {
                        it.copy(title = clean)
                    } else {
                        it
                    }
                }
            }
        }
    }

    /** Marks [id] hidden or visible in the primary library view without deleting any data. Returns why it failed, or null. */
    public suspend fun setHidden(id: String, hidden: Boolean): String? {
        load()
        val game = find(id) ?: return gameMissing()
        if (game.hidden == hidden) return null
        return guarded("setHidden $id") {
            mutate { games ->
                games.map { if (it.id == id) it.copy(hidden = hidden) else it }
            }
        }
    }

    /**
     * Switches [id]'s primary executable to [exe], preserving [Game.id],
     * [Game.title], [Game.prefixId], playtime, and per-game settings while
     * recomputing its PE hash, size, architecture, Steam AppID, and cached icon.
     *
     * When [rootDir] is null and [exe] stays inside the current [Game.directory],
     * that directory stays drive `D:` (it is pinned into [Game.rootPath] when
     * [Game.inferRoot] for [exe] would pick another one); outside it, `rootPath`
     * is cleared so `D:` follows [Game.inferRoot] for [exe]. A `rootPath` equal to
     * what [Game.inferRoot] gives is stored as null. Returns why it failed, or null.
     */
    public suspend fun setExecutable(id: String, exe: File, rootDir: File? = null): String? {
        load()
        val game = find(id) ?: return gameMissing()
        if (sessionBusy()) return busyRetarget()
        if (!exe.isFile) {
            return context.sdkString(R.string.amphora_err_file_unreadable, "File not found or unreadable")
        }
        val path = withContext(io) { canonicalPath(exe) }
        val currentCanonical = withContext(io) { canonicalPath(File(game.exePath)) }
        _games.value?.firstOrNull { it.id != id && it.exePath == path }?.let { return exeOwned(it) }
        val pinned: String? =
            if (rootDir != null) {
                val canon = withContext(io) { canonicalPath(rootDir) }
                if (!File(path).toPath().startsWith(File(canon).toPath())) {
                    return context.sdkString(
                        R.string.amphora_err_root_mismatch,
                        "Game root directory does not contain this executable",
                    )
                }
                canon
            } else {
                val curDir = withContext(io) { canonicalPath(game.directory) }
                if (File(path).toPath().startsWith(File(curDir).toPath())) game.rootPath ?: curDir else null
            }
        val resolvedRoot =
            pinned?.takeUnless { root -> root == withContext(io) { canonicalPath(Game.inferRoot(File(path))) } }
        if (path == currentCanonical && resolvedRoot == game.rootPath) return null
        val arch =
            withContext(io) { PeInfo.arch(exe) }
                ?: return context.sdkString(
                    R.string.amphora_err_not_windows_exe,
                    "Not a valid Windows executable",
                )
        val iconTarget = paths.cover(game.id)
        val iconStaged = File(iconTarget.parentFile, "${iconTarget.name}.next")
        return try {
            guarded("setExecutable $id") {
                val newRoot = resolvedRoot?.let(::File) ?: Game.inferRoot(File(path))
                val hash = withContext(io) { sha256(exe) }
                val size = withContext(io) { exe.length() }
                val fileAppId = withContext(io) { detectAppId(File(path).parentFile, newRoot) }
                // Staged next to the live icon and swapped in just before the new entry is
                // published, so a screen reacting to the change never decodes the old icon.
                val staged = withContext(io) {
                    iconStaged.delete()
                    extractIconNow(game.copy(exePath = path), iconStaged)
                }
                if (sessionBusy()) throw IllegalStateException(busyRetarget())
                var collision: Game? = null
                var retargeted = false
                mutate(
                    transform = { games ->
                        val conflict = games.firstOrNull { it.id != id && it.exePath == path }
                        if (conflict != null) {
                            collision = conflict
                            games
                        } else {
                            games.map { current ->
                                if (current.id != id) return@map current
                                retargeted = true
                                current.copy(
                                    exePath = path,
                                    exeSha256 = hash,
                                    exeSize = size,
                                    arch = arch,
                                    detectedAppId = fileAppId ?: current.detectedAppId,
                                    rootPath = resolvedRoot,
                                )
                            }
                        }
                    },
                    beforePublish = { if (retargeted) publishIcon(game.id, staged, iconTarget, dropStale = true) },
                )
                collision?.let { throw IllegalStateException(exeOwned(it)) }
                if (!retargeted) throw IllegalStateException(gameMissing())
            }
        } finally {
            withContext(io) { iconStaged.delete() }
        }
    }

    /**
     * Removes the entry with its settings, its prefix and `C:\users` (unless
     * another game shares the prefix); the game's own files are not touched.
     * Returns why it failed, or null.
     */
    public suspend fun remove(id: String): String? {
        load()
        val game = find(id) ?: return null
        if (sessionBusy()) {
            return context.sdkString(
                R.string.amphora_err_library_busy_remove,
                "Cannot remove game while a session is running",
            )
        }
        return guarded("remove $id") {
            mutate { games -> games.filterNot { it.id == id } }
            withContext(io) {
                runCatching { paths.cover(game.id).delete() }
                noIconCache.removeIf { it.startsWith("${game.id}:") }
            }
            onRemoved(game, _games.value.orEmpty())
        }
    }

    /**
     * Re-reads steam_appid.txt and the exe's hash, e.g. after the game
     * updated. Without a steam_appid.txt the stored AppID (e.g. one passed to
     * [add]) is kept. Returns why it failed, or null.
     */
    public suspend fun refresh(id: String): String? {
        load()
        val game = find(id) ?: return null
        val exe = File(game.exePath)
        if (!exe.isFile) {
            return context.sdkString(R.string.amphora_err_file_not_found, "File not found: ${exe.path}", exe.path)
        }
        val iconTarget = paths.cover(game.id)
        val iconStaged = File(iconTarget.parentFile, "${iconTarget.name}.next")
        return try {
            guarded("refresh $id") {
                val hash = withContext(io) { sha256(exe) }
                val fileAppId = withContext(io) { detectAppId(exe.parentFile, game.directory) }
                val size = withContext(io) { exe.length() }
                val staged = withContext(io) {
                    iconStaged.delete()
                    extractIconNow(game, iconStaged)
                }
                var found = false
                mutate(
                    transform = { games ->
                        games.map { current ->
                            // Only the exe-derived fields: a rename or hide that raced the hash survives.
                            if (current.id != id || current.exePath != game.exePath) return@map current
                            found = true
                            current.copy(
                                exeSha256 = hash,
                                exeSize = size,
                                detectedAppId = fileAppId ?: current.detectedAppId,
                            )
                        }
                    },
                    beforePublish = { if (found) publishIcon(game.id, staged, iconTarget, dropStale = false) },
                )
            }
        } finally {
            withContext(io) { iconStaged.delete() }
        }
    }

    /**
     * Swaps a staged icon in for [target]. Without one, [dropStale] deletes the old icon (it
     * belongs to another exe); otherwise the old icon stays.
     */
    private fun publishIcon(gameId: String, staged: File?, target: File, dropStale: Boolean) {
        noIconCache.removeIf { it.startsWith("$gameId:") }
        when {
            staged != null -> staged.renameTo(target)
            dropStale -> target.delete()
        }
    }

    private fun gameMissing(): String =
        context.sdkString(R.string.amphora_err_game_missing, "Game is no longer in the library")

    private fun busyRetarget(): String = context.sdkString(
        R.string.amphora_err_library_busy_retarget,
        "Cannot change executable while a session is running",
    )

    private fun exeOwned(owner: Game): String = context.sdkString(
        R.string.amphora_err_exe_already_owned,
        "Executable is already used by ${owner.title}",
        owner.title,
    )

    private fun extractIconNow(game: Game, target: File): File? = try {
        val icon = PeInfo.extractBestIcon(File(game.exePath)) ?: return null
        writeAtomically(target, icon.toPngBytes())
        target
    } catch (e: IOException) {
        AmphoraLog.w("could not cache icon for ${game.id}", e)
        null
    }

    private fun canonicalPath(file: File): String = try {
        file.canonicalPath
    } catch (e: IOException) {
        file.absolutePath
    }

    private suspend fun guarded(what: String, block: suspend () -> Unit): String? = try {
        block()
        null
    } catch (e: IOException) {
        AmphoraLog.e("library: $what failed", e)
        e.message ?: e.javaClass.simpleName
    } catch (e: IllegalStateException) {
        AmphoraLog.e("library: $what failed", e)
        e.message ?: e.javaClass.simpleName
    }

    /** Best effort: losing a play-time entry must not stop a session from being finalized. */
    internal suspend fun recordPlay(id: String, startedAt: Long, seconds: Long) {
        guarded("record play $id") {
            mutate { games ->
                games.map {
                    if (it.id ==
                        id
                    ) {
                        it.copy(lastPlayedAt = startedAt, playSeconds = it.playSeconds + seconds)
                    } else {
                        it
                    }
                }
            }
        }
    }

    private suspend fun load() {
        if (_games.value != null) return
        mutex.withLock {
            if (_games.value != null) return
            _games.value = sort(withContext(io) { read() })
        }
    }

    private fun read(): List<Game> {
        val file = paths.library
        if (!file.isFile) return emptyList()
        return try {
            AmphoraJson.decodeFromString(LibraryFile.serializer(), file.readText()).games
        } catch (e: SerializationException) {
            AmphoraLog.e("library.json is unreadable; keeping it aside", e)
            file.renameTo(File(file.parentFile, "library.json.corrupt-${System.currentTimeMillis()}"))
            emptyList()
        } catch (e: IllegalArgumentException) {
            AmphoraLog.e("library.json is unreadable; keeping it aside", e)
            file.renameTo(File(file.parentFile, "library.json.corrupt-${System.currentTimeMillis()}"))
            emptyList()
        }
    }

    /**
     * Applies [transform] to the latest list under the lock, persists it, runs [beforePublish]
     * (on [io], after the write) and only then publishes the new list to collectors.
     */
    private suspend fun mutate(beforePublish: (() -> Unit)? = null, transform: (List<Game>) -> List<Game>) {
        load()
        mutex.withLock {
            val next = sort(transform(_games.value.orEmpty()))
            val json = AmphoraJson.encodeToString(LibraryFile.serializer(), LibraryFile(games = next))
            withContext(io) {
                writeTextAtomically(paths.library, json)
                beforePublish?.invoke()
            }
            _games.value = next
        }
    }

    private fun sort(games: List<Game>): List<Game> =
        games.sortedWith(compareByDescending<Game> { it.lastPlayedAt ?: 0L }.thenBy { it.title.lowercase() })

    /** Title heuristics shared by every host that adds games. */
    public companion object {
        /** Build, platform and engine tags trimmed off the end of an exe name ("Hades-Win64-Shipping"). */
        private val trailingTags =
            Regex(
                "(?i)(?:[-_.\\s]+(win64|win32|x64|x86|amd64|shipping|client|launcher|voxygen|dx11|dx12|vk|cn))+$",
            )
        private val genericStems =
            setOf(
                "game", "launcher", "start", "play", "main", "run", "client", "app",
                "setup", "shipping", "win64", "win32", "bin", "x64", "x86",
            )
        private val genericDirs =
            genericStems +
                setOf("bin32", "bin64", "binaries", "x86_64", "amd64", "win_x64", "win_x86", "release", "retail")

        /** Shared storage containers: a title is never borrowed from these. */
        private val containerDirs =
            setOf("", "0", "sdcard", "emulated", "storage", "download", "downloads", "games", "documents", "sideload")

        /**
         * A readable title for [exe]: its name without build tags ("Hades-Win64-Shipping" →
         * "Hades"), or, when that is generic ("Game.exe", "Launcher.exe"), the nearest
         * meaningful folder above it, skipping binary folders (`bin/x64/`) and never using a
         * shared storage folder. snake_case and kebab-case ASCII words are spaced and
         * capitalized; CJK and already spaced names are kept as they are.
         */
        public fun suggestTitle(exe: File): String {
            val stem = exe.nameWithoutExtension
            val cleaned = stem.replace(trailingTags, "").trim()
            if (cleaned.isNotEmpty() && cleaned.lowercase() !in genericStems) return prettify(cleaned)
            var dir = exe.parentFile
            while (dir != null && dir.name.lowercase() in genericDirs) dir = dir.parentFile
            val folder = dir?.name?.trim()?.takeUnless { it.lowercase() in containerDirs }
            return prettify(folder ?: cleaned.ifEmpty { stem })
        }

        private fun prettify(raw: String): String {
            if (raw.any { Character.isIdeographic(it.code) } || raw.contains(' ')) return raw
            return raw
                .split('_', '-')
                .filter { it.isNotEmpty() }
                .joinToString(" ") { word ->
                    if (word.any { it.isUpperCase() }) word else word.replaceFirstChar { it.uppercaseChar() }
                }.ifEmpty { raw }
        }

        internal fun detectAppId(dir: File?, rootDir: File? = null): Long? {
            var current = dir ?: return null
            val stop = rootDir?.toPath()?.normalize()
            while (true) {
                val file = File(current, "steam_appid.txt")
                if (file.isFile && file.length() <= 64) {
                    file.readText().trim().toLongOrNull()?.takeIf { it > 0 }?.let { return it }
                }
                if (stop == null || current.toPath().normalize() == stop) return null
                val parent = current.parentFile ?: return null
                if (!parent.toPath().normalize().startsWith(stop)) return null
                current = parent
            }
        }
    }
}
