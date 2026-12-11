package build.amphora.discovery

import build.amphora.sdk.library.Game
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Why an executable path was hidden from local discovery. */
@Serializable
enum class HideReason {
    /** User explicitly hid a discovered game or executable. */
    Ignored,

    /** Automatically recorded when a local game was removed from the library. */
    RemovedGame,
}

/** A loose executable (one sitting in a shared folder such as `Download/`) hidden from discovery. */
@Serializable
data class HiddenExeEntry(
    val path: String,
    val displayName: String,
    val reason: HideReason = HideReason.Ignored,
    val hiddenAt: Long = 0L,
)

/** A whole game folder hidden from discovery: every executable under [path] stays out of scans. */
@Serializable
data class HiddenRootEntry(
    val path: String,
    val displayName: String,
    val reason: HideReason = HideReason.Ignored,
    val hiddenAt: Long = 0L,
)

@Serializable
data class ExcludedFolderEntry(val path: String, val excludedAt: Long = 0L)

/**
 * Host-owned local discovery preferences & visibility state (D18: lives in `:app`, never
 * in `:sdk`'s `SettingsCatalog`). Every stored path is canonical, so lookups compare strings.
 */
@Serializable
data class DiscoveryState(
    val seeded: Boolean = false,
    val scanWholeDevice: Boolean = true,
    val pinnedFolders: List<String> = emptyList(),
    val hiddenRoots: List<HiddenRootEntry> = emptyList(),
    val hiddenExes: List<HiddenExeEntry> = emptyList(),
    val excludedFolders: List<ExcludedFolderEntry> = emptyList(),
    val seenRoots: Set<String> = emptySet(),
) {
    /** Hidden discoveries (game folders + loose executables); scan-scope exclusions are not hidden items. */
    val hiddenDiscoveryCount: Int get() = hiddenRoots.size + hiddenExes.size

    /** Whether discovery should skip [canon], an executable's canonical path. */
    fun hides(canon: String): Boolean = hiddenExes.any { it.path == canon } ||
        hiddenRoots.any { isPathInside(canon, it.path) } ||
        excludedFolders.any { isPathInside(canon, it.path) }
}

/**
 * JSON store at `files/library-discovery.json` for pinned folders, whole-device toggle,
 * hidden game folders and loose executables, excluded folders, and seen discovery root keys.
 *
 * The in-memory [state] changes synchronously so screens react at once; with a [writeScope]
 * the file is written on one background writer (always the latest state, coalesced), without
 * one it is written inline.
 */
class DiscoveryStore(private val file: File, private val writeScope: CoroutineScope? = null) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val lock = Any()
    private val _state = MutableStateFlow(load())
    val state: StateFlow<DiscoveryState> = _state.asStateFlow()

    private val writer = Dispatchers.IO.limitedParallelism(1)
    private val writeQueued = AtomicBoolean(false)

    private fun load(): DiscoveryState {
        if (!file.isFile) return DiscoveryState()
        return runCatching { json.decodeFromString<DiscoveryState>(file.readText()) }
            .getOrDefault(DiscoveryState())
    }

    private fun update(transform: (DiscoveryState) -> DiscoveryState): DiscoveryState {
        val (next, changed) =
            synchronized(lock) {
                val updated = transform(_state.value)
                val changed = updated != _state.value
                if (changed) _state.value = updated
                updated to changed
            }
        if (changed) schedulePersist()
        return next
    }

    private fun schedulePersist() {
        val scope = writeScope
        if (scope == null) {
            synchronized(lock) { persist(_state.value) }
            return
        }
        if (!writeQueued.compareAndSet(false, true)) return
        scope.launch(writer) {
            writeQueued.set(false)
            persist(_state.value)
        }
    }

    private fun persist(value: DiscoveryState) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(value))
            if (!tmp.renameTo(file)) {
                file.writeText(json.encodeToString(value))
                tmp.delete()
            }
        }
    }

    /**
     * One-time seed for default pinned folders: existing `Games/` and `Download/` directories on
     * internal storage, plus the parent directories of already-imported local games so upgrading
     * users never see an empty Folders tab. Folders inside [privateDirs] (the app's own data,
     * where plugin games live) are never pinned.
     */
    fun ensureSeeded(internalRoot: File?, existingLocalGames: List<Game>, privateDirs: List<File> = emptyList()) {
        if (_state.value.seeded) return
        val seeds = LinkedHashSet<String>()
        val internalCanon = internalRoot?.let(::canonicalPathOf)
        val privateCanons = privateDirs.map(::canonicalPathOf)
        if (internalRoot != null && internalRoot.isDirectory) {
            for (name in DEFAULT_PIN_NAMES) {
                val candidate = File(internalRoot, name)
                if (candidate.isDirectory) seeds += canonicalPathOf(candidate)
            }
        }
        for (game in existingLocalGames) {
            val dir = game.directory
            val parent = dir.parentFile ?: continue
            val parentCanon = canonicalPathOf(parent)
            if (parentCanon == "/" || parentCanon == internalCanon) continue
            if (privateCanons.any { isPathInside(parentCanon, it) }) continue
            if (parent.isDirectory && seeds.none { isPathInside(parentCanon, it) }) {
                seeds += parentCanon
            }
        }
        update { current ->
            if (current.seeded) {
                current
            } else {
                val excluded = current.excludedFolders.map { it.path }.toSet()
                val merged = (current.pinnedFolders + seeds).distinct().filterNot { it in excluded }
                current.copy(seeded = true, pinnedFolders = merged)
            }
        }
    }

    fun setScanWholeDevice(enabled: Boolean) {
        update { it.copy(scanWholeDevice = enabled) }
    }

    /** Pins [canon] (a canonical folder path) for supplemental scanning. Returns true if newly pinned. */
    fun pinFolder(canon: String): Boolean {
        var added = false
        update { current ->
            val alreadyPinned = canon in current.pinnedFolders
            added = !alreadyPinned
            current.copy(
                pinnedFolders = if (alreadyPinned) current.pinnedFolders else current.pinnedFolders + canon,
                excludedFolders = current.excludedFolders.filterNot { it.path == canon },
            )
        }
        return added
    }

    fun unpinFolder(canon: String) {
        update { current -> current.copy(pinnedFolders = current.pinnedFolders - canon) }
    }

    /** Hides the game folder [canon] (and everything under it) from discovery. */
    fun hideRoot(canon: String, displayName: String, reason: HideReason, nowMs: Long = System.currentTimeMillis()) {
        update { current ->
            val entry = HiddenRootEntry(canon, displayName.ifBlank { File(canon).name }, reason, nowMs)
            current.copy(hiddenRoots = listOf(entry) + current.hiddenRoots.filterNot { it.path == canon })
        }
    }

    fun restoreRoot(canon: String) {
        update { current -> current.copy(hiddenRoots = current.hiddenRoots.filterNot { it.path == canon }) }
    }

    /** Hides loose executables, each `(canonical path, label, reason)`. */
    fun hideExes(entries: List<Triple<String, String, HideReason>>, nowMs: Long = System.currentTimeMillis()) {
        if (entries.isEmpty()) return
        update { current ->
            val byPath = LinkedHashMap<String, HiddenExeEntry>()
            for (existing in current.hiddenExes) byPath[existing.path] = existing
            for ((canon, label, reason) in entries) {
                byPath[canon] = HiddenExeEntry(canon, label.ifBlank { File(canon).name }, reason, nowMs)
            }
            current.copy(hiddenExes = byPath.values.sortedByDescending { it.hiddenAt })
        }
    }

    fun hideExe(canon: String, displayName: String, reason: HideReason, nowMs: Long = System.currentTimeMillis()) {
        hideExes(listOf(Triple(canon, displayName, reason)), nowMs)
    }

    fun restoreExe(canon: String) {
        update { current -> current.copy(hiddenExes = current.hiddenExes.filterNot { it.path == canon }) }
    }

    /** Unhides every hidden game folder and loose executable. */
    fun restoreAllHidden() {
        update { it.copy(hiddenRoots = emptyList(), hiddenExes = emptyList()) }
    }

    /**
     * Drops hide records that would keep [canon] (an executable the user just added on purpose)
     * out of discovery: its own entry and any hidden folder containing it.
     */
    fun forgetHidesOf(canon: String) {
        update { current ->
            current.copy(
                hiddenExes = current.hiddenExes.filterNot { it.path == canon },
                hiddenRoots = current.hiddenRoots.filterNot { isPathInside(canon, it.path) },
            )
        }
    }

    fun excludeFolder(canon: String, nowMs: Long = System.currentTimeMillis()) {
        update { current ->
            current.copy(
                pinnedFolders = current.pinnedFolders - canon,
                excludedFolders = listOf(ExcludedFolderEntry(canon, nowMs)) +
                    current.excludedFolders.filterNot { it.path == canon },
            )
        }
    }

    fun restoreFolder(canon: String) {
        update { current -> current.copy(excludedFolders = current.excludedFolders.filterNot { it.path == canon }) }
    }

    fun restoreAllFolders() {
        update { it.copy(excludedFolders = emptyList()) }
    }

    fun markRootsSeen(rootPaths: Collection<String>) {
        if (rootPaths.isEmpty()) return
        update { current ->
            val merged = (current.seenRoots + rootPaths).takeLastIfOversized(MAX_SEEN_ROOTS)
            if (merged == current.seenRoots) current else current.copy(seenRoots = merged)
        }
    }

    private companion object {
        val DEFAULT_PIN_NAMES = listOf("Games", "Download")
        const val MAX_SEEN_ROOTS = 500
    }
}

private fun Set<String>.takeLastIfOversized(limit: Int): Set<String> =
    if (size <= limit) this else toList().takeLast(limit).toSet()

internal fun canonicalPathOf(file: File): String = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }

internal fun isPathInside(path: String, parentPrefix: String): Boolean {
    if (path == parentPrefix) return true
    val prefix = if (parentPrefix.endsWith(File.separatorChar)) parentPrefix else parentPrefix + File.separatorChar
    return path.startsWith(prefix)
}

internal fun normalizedLower(value: String): String = value.lowercase(Locale.ROOT)
