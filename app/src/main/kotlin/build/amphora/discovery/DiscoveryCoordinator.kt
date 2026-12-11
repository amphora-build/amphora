package build.amphora.discovery

import android.app.Application
import android.util.Log
import build.amphora.files.StorageRoot
import build.amphora.files.StorageRoots
import build.amphora.plugin.host.PluginHost
import build.amphora.sdk.AmphoraLocale
import build.amphora.sdk.AmphoraSdk
import build.amphora.sdk.library.Game
import build.amphora.system.StorageAccess
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class DiscoverySnapshot(
    val scanning: Boolean = false,
    val hasScanned: Boolean = false,
    val games: List<DiscoveredGroup> = emptyList(),
    val others: List<DiscoveredGroup> = emptyList(),
    val unseenCount: Int = 0,
    val folderStats: Map<String, FolderScanStat> = emptyMap(),
    val timing: DiscoveryTiming? = null,
    val scannedAt: Long = 0L,
)

/**
 * Coordinates [DiscoveryStore] and [LocalGameDiscovery] across Home, Import, Folders, and Hidden
 * screens. Caches PE header inspections in memory and coalesces concurrent scans.
 */
class DiscoveryCoordinator(
    private val app: Application,
    private val sdk: AmphoraSdk,
    private val plugins: () -> PluginHost,
    private val scope: CoroutineScope,
) {
    val store: DiscoveryStore = DiscoveryStore(File(app.filesDir, "library-discovery.json"))
    val config: StateFlow<DiscoveryState> get() = store.state

    private val _snapshot = MutableStateFlow(DiscoverySnapshot())
    val snapshot: StateFlow<DiscoverySnapshot> = _snapshot.asStateFlow()

    private val peCache = ConcurrentHashMap<String, PeCacheEntry>()
    private val scanMutex = Mutex()
    private var lastScanFinishedAt = 0L

    /** Runs a scan if none ran within [minIntervalMs], safe to call on every screen resume. */
    fun refreshIfStale(minIntervalMs: Long = DEFAULT_STALE_MS) {
        val now = System.currentTimeMillis()
        if (_snapshot.value.hasScanned && now - lastScanFinishedAt < minIntervalMs) return
        refresh(force = false)
    }

    /** Triggers an asynchronous local discovery scan (coalescing concurrent calls). */
    fun refresh(force: Boolean = true) {
        scope.launch {
            runScan(force)
        }
    }

    suspend fun runScan(force: Boolean = true) {
        if (!force && _snapshot.value.hasScanned &&
            System.currentTimeMillis() - lastScanFinishedAt < DEFAULT_STALE_MS
        ) {
            return
        }
        scanMutex.withLock {
            if (!force && _snapshot.value.hasScanned &&
                System.currentTimeMillis() - lastScanFinishedAt < DEFAULT_STALE_MS
            ) {
                return
            }
            _snapshot.update { it.copy(scanning = true) }
            try {
                val hasStorage = StorageAccess.granted()
                val localized = AmphoraLocale.wrap(app)
                val roots = StorageRoots.list(localized, sdk.sideloadDir)
                val internalRoot = roots.firstOrNull { it.kind == StorageRoot.Kind.Internal }?.dir
                val existingGames = sdk.library.games.value.orEmpty()
                val managedIds = runCatching { plugins().managedGames.value.keys }.getOrDefault(emptySet())
                val localGames = existingGames.filterNot { it.id in managedIds }

                withContext(Dispatchers.IO) {
                    store.ensureSeeded(internalRoot, localGames)
                }

                val currentState = store.state.value
                val privateDirs =
                    listOfNotNull(
                        app.dataDir,
                        app.filesDir,
                        app.cacheDir,
                        app.noBackupFilesDir,
                    )
                val storageRootDirs =
                    roots.filter { it.kind != StorageRoot.Kind.Sideload }.map { it.dir }

                val result =
                    withContext(Dispatchers.IO) {
                        LocalGameDiscovery.discover(
                            state = if (hasStorage) currentState else currentState.copy(scanWholeDevice = false),
                            existingGames = existingGames,
                            privateAppDirs = privateDirs,
                            sideloadDir = sdk.sideloadDir,
                            storageRootDirs = storageRootDirs,
                            queryIndex = { if (hasStorage) MediaStoreExeQuery.query(app) else emptyList() },
                            inspect = { file -> sdk.library.inspect(file) },
                            peCache = peCache,
                        )
                    }
                val finishedAt = System.currentTimeMillis()
                lastScanFinishedAt = finishedAt
                val seen = store.state.value.seenRoots
                val unseen = result.games.count { it.rootCanonicalPath !in seen }
                _snapshot.value =
                    DiscoverySnapshot(
                        scanning = false,
                        hasScanned = true,
                        games = result.games,
                        others = result.others,
                        unseenCount = unseen,
                        folderStats = result.folderStats,
                        timing = result.timing,
                        scannedAt = finishedAt,
                    )
                Log.i(
                    TAG,
                    "scan games=${result.games.size} others=${result.others.size} unseen=$unseen " +
                        "index=${result.timing.indexQueryMs}ms supp=${result.timing.supplementalScanMs}ms " +
                        "total=${result.timing.totalMs}ms",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "local discovery scan failed", e)
                _snapshot.update { it.copy(scanning = false, hasScanned = true) }
            }
        }
    }

    /** Clears the home "Add ●N" badge once the user opens the Discover tab. */
    fun markCurrentGamesSeen() {
        val roots = _snapshot.value.games.map { it.rootCanonicalPath }
        if (roots.isNotEmpty()) {
            store.markRootsSeen(roots)
        }
        _snapshot.update { it.copy(unseenCount = 0) }
    }

    /** Hides every executable in a discovered group from future scans. */
    fun hideGroup(group: DiscoveredGroup, reason: HideReason = HideReason.Ignored) {
        val entries =
            if (group.isLoose) {
                listOf(Triple(group.primaryExe.file, group.title, reason))
            } else {
                group.exes.map { exe ->
                    val label = if (exe.canonicalPath == group.primaryExe.canonicalPath) group.title else exe.name
                    Triple(exe.file, label, reason)
                }
            }
        store.hideExes(entries)
        pruneSnapshot()
    }

    /** Records a single executable path as hidden (e.g. after removing a local game). */
    fun hideExe(file: File, displayName: String, reason: HideReason) {
        store.hideExe(file, displayName, reason)
        pruneSnapshot()
    }

    /** Clears a hidden exe entry if the user explicitly adds it back via browsing or external launch. */
    fun onExeExplicitlyAdded(file: File) {
        val canon = canonicalPathOf(file)
        if (store.state.value.hiddenExes.any { canonicalPathOf(File(it.path)) == canon }) {
            store.restoreExe(canon)
        }
        pruneSnapshot()
    }

    fun excludeFolder(dir: File) {
        store.excludeFolder(dir)
        pruneSnapshot()
    }

    fun pinFolder(dir: File): Boolean {
        val added = store.pinFolder(dir)
        refresh(force = true)
        return added
    }

    fun unpinFolder(path: String) {
        store.unpinFolder(path)
        refresh(force = true)
    }

    fun setScanWholeDevice(enabled: Boolean) {
        store.setScanWholeDevice(enabled)
        refresh(force = true)
    }

    fun restoreExe(path: String) {
        store.restoreExe(path)
        refresh(force = true)
    }

    fun restoreAllExes() {
        store.restoreAllExes()
        refresh(force = true)
    }

    fun restoreFolder(path: String) {
        store.restoreFolder(path)
        refresh(force = true)
    }

    fun restoreAllFolders() {
        store.restoreAllFolders()
        refresh(force = true)
    }

    /** Formats a raw filesystem path into a readable storage breadcrumb (e.g. `内部存储 / Games / Foo`). */
    fun friendlyPath(path: String, roots: List<StorageRoot>? = null): String {
        val list = roots ?: StorageRoots.list(AmphoraLocale.wrap(app), sdk.sideloadDir)
        val file = File(path)
        val root = StorageRoot.of(list, file) ?: return path
        val rel = file.path.removePrefix(root.dir.path).trimStart(File.separatorChar)
        return if (rel.isEmpty()) root.label else "${root.label} / ${rel.replace(File.separatorChar.toString(), " / ")}"
    }

    /** Synchronously drops newly hidden/excluded/installed entries from the live snapshot for 0 ms UI feedback. */
    private fun pruneSnapshot() {
        val state = store.state.value
        val hiddenPaths = state.hiddenExes.map { canonicalPathOf(File(it.path)) }.toSet()
        val excludedPrefixes = state.excludedFolders.map { canonicalPathOf(File(it.path)) }
        val installedExes = sdk.library.games.value.orEmpty().map { canonicalPathOf(File(it.exePath)) }.toSet()
        val seen = state.seenRoots

        fun keepGroup(group: DiscoveredGroup): Boolean {
            if (excludedPrefixes.any { isPathInside(group.rootCanonicalPath, it) }) return false
            if (group.exes.all { it.canonicalPath in hiddenPaths || it.canonicalPath in installedExes }) return false
            return true
        }

        _snapshot.update { snap ->
            val nextGames = snap.games.filter(::keepGroup)
            val nextOthers = snap.others.filter(::keepGroup)
            val pinnedCanons = state.pinnedFolders.map { canonicalPathOf(File(it)) }
            val nextStats =
                pinnedCanons.associateWith { pinned ->
                    FolderScanStat(
                        gameCount = nextGames.count { isPathInside(it.rootCanonicalPath, pinned) },
                        otherCount = nextOthers.count { isPathInside(it.primaryExe.canonicalPath, pinned) },
                    )
                }
            snap.copy(
                games = nextGames,
                others = nextOthers,
                unseenCount = nextGames.count { it.rootCanonicalPath !in seen },
                folderStats = nextStats,
            )
        }
    }

    private companion object {
        const val TAG = "AmphoraDiscovery"
        const val DEFAULT_STALE_MS = 30_000L
    }
}
