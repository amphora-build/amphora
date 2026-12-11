package build.amphora.discovery

import build.amphora.sdk.library.Game
import java.io.File
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

@Serializable
data class HiddenExeEntry(
    val path: String,
    val displayName: String,
    val reason: HideReason = HideReason.Ignored,
    val hiddenAt: Long = 0L,
)

@Serializable
data class ExcludedFolderEntry(val path: String, val excludedAt: Long = 0L)

/**
 * Host-owned local discovery preferences & visibility state (D18: lives in `:app`, never
 * in `:sdk`'s `SettingsCatalog`).
 */
@Serializable
data class DiscoveryState(
    val seeded: Boolean = false,
    val scanWholeDevice: Boolean = true,
    val pinnedFolders: List<String> = emptyList(),
    val hiddenExes: List<HiddenExeEntry> = emptyList(),
    val excludedFolders: List<ExcludedFolderEntry> = emptyList(),
    val seenRoots: Set<String> = emptySet(),
) {
    val hiddenItemCount: Int get() = hiddenExes.size + excludedFolders.size
}

/**
 * Atomic JSON store at `files/library-discovery.json` for pinned folders, whole-device toggle,
 * hidden executables, excluded folders, and seen discovery root keys.
 */
class DiscoveryStore(private val file: File) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val lock = Any()
    private val _state = MutableStateFlow(load())
    val state: StateFlow<DiscoveryState> = _state.asStateFlow()

    private fun load(): DiscoveryState {
        if (!file.isFile) return DiscoveryState()
        return runCatching { json.decodeFromString<DiscoveryState>(file.readText()) }
            .getOrDefault(DiscoveryState())
    }

    private fun update(transform: (DiscoveryState) -> DiscoveryState): DiscoveryState {
        val next =
            synchronized(lock) {
                val updated = transform(_state.value)
                if (updated != _state.value) {
                    persistLocked(updated)
                    _state.value = updated
                }
                updated
            }
        return next
    }

    private fun persistLocked(value: DiscoveryState) {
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
     * users never see an empty Folders tab.
     */
    fun ensureSeeded(internalRoot: File?, existingLocalGames: List<Game>) {
        if (_state.value.seeded) return
        val seeds = LinkedHashSet<String>()
        val internalCanon = internalRoot?.let(::canonicalPathOf)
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
            if (parent.isDirectory && seeds.none { isPathInside(parentCanon, it) }) {
                seeds += parentCanon
            }
        }
        update { current ->
            if (current.seeded) {
                current
            } else {
                val excluded = current.excludedFolders.map { canonicalPathOf(File(it.path)) }.toSet()
                val merged = (current.pinnedFolders + seeds).distinct().filterNot { it in excluded }
                current.copy(seeded = true, pinnedFolders = merged)
            }
        }
    }

    fun setScanWholeDevice(enabled: Boolean) {
        update { it.copy(scanWholeDevice = enabled) }
    }

    /** Pins [dir] for supplemental scanning and quick browsing. Returns true if newly pinned. */
    fun pinFolder(dir: File): Boolean {
        val canon = canonicalPathOf(dir)
        var added = false
        update { current ->
            val alreadyPinned = current.pinnedFolders.any { canonicalPathOf(File(it)) == canon }
            added = !alreadyPinned
            current.copy(
                pinnedFolders = if (alreadyPinned) current.pinnedFolders else current.pinnedFolders + canon,
                excludedFolders = current.excludedFolders.filterNot { canonicalPathOf(File(it.path)) == canon },
            )
        }
        return added
    }

    fun unpinFolder(path: String) {
        val canon = canonicalPathOf(File(path))
        update { current ->
            current.copy(pinnedFolders = current.pinnedFolders.filterNot { canonicalPathOf(File(it)) == canon })
        }
    }

    fun hideExe(file: File, displayName: String, reason: HideReason, nowMs: Long = System.currentTimeMillis()) {
        hideExes(listOf(Triple(file, displayName, reason)), nowMs)
    }

    fun hideExes(entries: List<Triple<File, String, HideReason>>, nowMs: Long = System.currentTimeMillis()) {
        if (entries.isEmpty()) return
        update { current ->
            val byPath = LinkedHashMap<String, HiddenExeEntry>()
            for (existing in current.hiddenExes) {
                byPath[canonicalPathOf(File(existing.path))] = existing
            }
            for ((exeFile, label, reason) in entries) {
                val canon = canonicalPathOf(exeFile)
                byPath[canon] =
                    HiddenExeEntry(
                        path = canon,
                        displayName = label.ifBlank { exeFile.name },
                        reason = reason,
                        hiddenAt = nowMs,
                    )
            }
            current.copy(hiddenExes = byPath.values.sortedByDescending { it.hiddenAt })
        }
    }

    fun restoreExe(path: String) {
        val canon = canonicalPathOf(File(path))
        update { current ->
            current.copy(hiddenExes = current.hiddenExes.filterNot { canonicalPathOf(File(it.path)) == canon })
        }
    }

    fun restoreAllExes() {
        update { it.copy(hiddenExes = emptyList()) }
    }

    fun excludeFolder(dir: File, nowMs: Long = System.currentTimeMillis()) {
        val canon = canonicalPathOf(dir)
        update { current ->
            val rest = current.excludedFolders.filterNot { canonicalPathOf(File(it.path)) == canon }
            current.copy(
                pinnedFolders = current.pinnedFolders.filterNot { canonicalPathOf(File(it)) == canon },
                excludedFolders = listOf(ExcludedFolderEntry(canon, nowMs)) + rest,
            )
        }
    }

    fun restoreFolder(path: String) {
        val canon = canonicalPathOf(File(path))
        update { current ->
            current.copy(
                excludedFolders = current.excludedFolders.filterNot { canonicalPathOf(File(it.path)) == canon },
            )
        }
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
