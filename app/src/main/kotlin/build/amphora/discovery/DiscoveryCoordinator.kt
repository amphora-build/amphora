package build.amphora.discovery

import android.app.Application
import android.util.Log
import build.amphora.AppGraph
import build.amphora.Message
import build.amphora.R
import build.amphora.files.StorageRoot
import build.amphora.files.StorageRoots
import build.amphora.plugin.host.PluginHost
import build.amphora.sdk.AmphoraLocale
import build.amphora.sdk.AmphoraSdk
import build.amphora.sdk.library.AddResult
import build.amphora.sdk.library.Game
import build.amphora.system.StorageAccess
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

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
 * screens. Runs at most one scan at a time (a request during a scan queues exactly one rescan),
 * keeps PE header inspections in `cacheDir/discovery-pe-cache.json`, and filters every published
 * snapshot against the latest hide/exclude state and library.
 */
class DiscoveryCoordinator(
    private val app: Application,
    private val sdk: AmphoraSdk,
    private val plugins: () -> PluginHost,
    private val scope: CoroutineScope,
) {
    val store: DiscoveryStore = DiscoveryStore(File(app.filesDir, "library-discovery.json"), scope)
    val config: StateFlow<DiscoveryState> get() = store.state

    private val _snapshot = MutableStateFlow(DiscoverySnapshot())
    val snapshot: StateFlow<DiscoverySnapshot> = _snapshot.asStateFlow()

    private val peCacheFile = File(app.cacheDir, "discovery-pe-cache.json")
    private val peCache = ConcurrentHashMap<String, PeCacheEntry>()
    private var peCacheLoaded = false

    private val scanning = AtomicBoolean(false)
    private val rescanRequested = AtomicBoolean(false)

    @Volatile private var lastScanFinishedAt = 0L

    /** Whether the last finished scan could read shared storage; a change makes it stale at once. */
    @Volatile private var scannedWithAccess = false

    /**
     * Scans unless one finished within [minIntervalMs] with the same storage access as now; safe
     * to call on every screen resume.
     */
    fun refreshIfStale(minIntervalMs: Long = DEFAULT_STALE_MS) {
        val fresh =
            _snapshot.value.hasScanned &&
                scannedWithAccess == StorageAccess.granted() &&
                System.currentTimeMillis() - lastScanFinishedAt < minIntervalMs
        if (!fresh) refresh()
    }

    /** Starts a scan, or queues one rescan behind the running one so it sees the newest state. */
    fun refresh() {
        rescanRequested.set(true)
        if (!scanning.compareAndSet(false, true)) return
        scope.launch {
            try {
                while (rescanRequested.getAndSet(false)) scanOnce()
            } finally {
                scanning.set(false)
            }
            // A request that landed between the loop's last check and the reset above.
            if (rescanRequested.get()) refresh()
        }
    }

    private suspend fun scanOnce() {
        _snapshot.update { it.copy(scanning = true) }
        try {
            val hasStorage = StorageAccess.granted()
            val roots = StorageRoots.list(AmphoraLocale.wrap(app), sdk.sideloadDir)
            val internalRoot = roots.firstOrNull { it.kind == StorageRoot.Kind.Internal }?.dir
            // Until the library has loaded, every installed game would look new.
            val existingGames = sdk.library.games.filterNotNull().first()
            val managedIds = runCatching { plugins().managedGames.value.keys }.getOrDefault(emptySet())
            val localGames = existingGames.filterNot { it.id in managedIds }
            val privateDirs = listOfNotNull(app.dataDir, app.filesDir, app.cacheDir, app.noBackupFilesDir)
            val storageRootDirs = roots.filter { it.kind != StorageRoot.Kind.Sideload }.map { it.dir }

            val result =
                withContext(Dispatchers.IO) {
                    store.ensureSeeded(internalRoot, localGames, privateDirs)
                    loadPeCache()
                    val before = peCache.toMap()
                    val state = store.state.value
                    LocalGameDiscovery
                        .discover(
                            state = if (hasStorage) state else state.copy(scanWholeDevice = false),
                            existingGames = existingGames,
                            privateAppDirs = privateDirs,
                            sideloadDir = sdk.sideloadDir,
                            storageRootDirs = storageRootDirs,
                            queryIndex = { if (hasStorage) MediaStoreExeQuery.query(app) else emptyList() },
                            inspect = { file -> sdk.library.inspect(file) },
                            peCache = peCache,
                        ).also { if (peCache != before) savePeCache() }
                }
            val finishedAt = System.currentTimeMillis()
            lastScanFinishedAt = finishedAt
            scannedWithAccess = hasStorage
            _snapshot.value =
                filtered(
                    DiscoverySnapshot(
                        scanning = false,
                        hasScanned = true,
                        games = result.games,
                        others = result.others,
                        folderStats = result.folderStats,
                        timing = result.timing,
                        scannedAt = finishedAt,
                    ),
                )
            Log.i(
                TAG,
                "scan games=${result.games.size} others=${result.others.size} " +
                    "unseen=${_snapshot.value.unseenCount} index=${result.timing.indexQueryMs}ms " +
                    "supp=${result.timing.supplementalScanMs}ms total=${result.timing.totalMs}ms",
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "local discovery scan failed", e)
            _snapshot.update { it.copy(scanning = false, hasScanned = true) }
        }
    }

    private fun loadPeCache() {
        if (peCacheLoaded) return
        peCacheLoaded = true
        runCatching {
            if (peCacheFile.isFile) {
                peCache.putAll(
                    cacheJson.decodeFromString(peCacheSerializer, peCacheFile.readText()),
                )
            }
        }.onFailure { Log.w(TAG, "PE cache unreadable, starting fresh: ${it.message}") }
    }

    private fun savePeCache() {
        val entries = peCache.entries.toList()
        val kept = if (entries.size > MAX_PE_CACHE) entries.takeLast(MAX_PE_CACHE) else entries
        runCatching {
            peCacheFile.parentFile?.mkdirs()
            val tmp = File(peCacheFile.parentFile, "${peCacheFile.name}.tmp")
            tmp.writeText(cacheJson.encodeToString(peCacheSerializer, kept.associate { it.key to it.value }))
            if (!tmp.renameTo(peCacheFile)) tmp.delete()
        }
    }

    /** Clears the home "Add ●N" badge once the user opens the Discover tab. */
    fun markCurrentGamesSeen() {
        val roots = _snapshot.value.games.map { it.rootCanonicalPath }
        if (roots.isNotEmpty()) store.markRootsSeen(roots)
        _snapshot.update { it.copy(unseenCount = 0) }
    }

    /** Hides a discovered game: its whole folder, or just the exe for a loose one. */
    fun hideGroup(group: DiscoveredGroup, reason: HideReason = HideReason.Ignored) {
        if (group.isLoose) {
            store.hideExe(group.primaryExe.canonicalPath, group.title, reason)
        } else {
            store.hideRoot(group.rootCanonicalPath, group.title, reason)
        }
        pruneSnapshot()
    }

    /** Undoes [hideGroup]. */
    fun restoreGroup(group: DiscoveredGroup) {
        if (group.isLoose) {
            store.restoreExe(
                group.primaryExe.canonicalPath,
            )
        } else {
            store.restoreRoot(group.rootCanonicalPath)
        }
        refresh()
    }

    /**
     * Keeps a just-removed local game out of discovery (it would otherwise reappear as "new"): its
     * folder, or only its exe when it sat loose in a shared folder such as `Download/`.
     */
    fun hideRemovedGame(game: Game) {
        val roots = StorageRoots.list(AmphoraLocale.wrap(app), sdk.sideloadDir)
        val storageCanons = roots.filter {
            it.kind != StorageRoot.Kind.Sideload
        }.map { canonicalPathOf(it.dir) }.toSet()
        val sideloadCanon = sdk.sideloadDir?.let(::canonicalPathOf)
        val dir = canonicalPathOf(game.directory)
        if (LocalGameDiscovery.isLooseContainerPath(dir, storageCanons, sideloadCanon)) {
            store.hideExe(canonicalPathOf(File(game.exePath)), game.title, HideReason.RemovedGame)
        } else {
            store.hideRoot(dir, game.title, HideReason.RemovedGame)
        }
        pruneSnapshot()
    }

    /**
     * Adds one discovered game with [exe] (default its primary): a game folder keeps its own folder
     * as drive D:, a loose exe gets the inferred one. An explicit add clears hides covering it.
     */
    suspend fun add(group: DiscoveredGroup, exe: DiscoveredExe = group.primaryExe): AddResult =
        sdk.library.add(exe.file, rootDir = if (group.isLoose) null else group.rootDir, title = group.title).also {
            if (it is AddResult.Added) onExeExplicitlyAdded(exe.file)
        }

    /**
     * Adds every [groups] entry in turn (the caller picks them: only confident games are ever
     * bulk-added), each with [exeOf]'s executable. The library's Discover panel and the import
     * screen share it, and [BatchAdd.message] words its outcome.
     */
    suspend fun addAll(
        groups: List<DiscoveredGroup>,
        exeOf: (DiscoveredGroup) -> DiscoveredExe = { it.primaryExe },
    ): BatchAdd {
        val added = ArrayList<Pair<DiscoveredGroup, Game>>()
        val already = ArrayList<Pair<DiscoveredGroup, Game>>()
        var failed = 0
        for (group in groups) {
            when (val res = add(group, exeOf(group))) {
                is AddResult.Added -> added += group to res.game
                is AddResult.AlreadyAdded -> already += group to res.game
                is AddResult.Rejected -> failed++
            }
        }
        return BatchAdd(added, already, failed)
    }

    /** Clears hide records covering an exe the user explicitly adds via browsing or external launch. */
    fun onExeExplicitlyAdded(file: File) {
        store.forgetHidesOf(canonicalPathOf(file))
        pruneSnapshot()
    }

    fun excludeFolder(canon: String) {
        store.excludeFolder(canon)
        pruneSnapshot()
    }

    fun pinFolder(dir: File): Boolean {
        val added = store.pinFolder(canonicalPathOf(dir))
        refresh()
        return added
    }

    fun unpinFolder(canon: String) {
        store.unpinFolder(canon)
        refresh()
    }

    fun setScanWholeDevice(enabled: Boolean) {
        store.setScanWholeDevice(enabled)
        refresh()
    }

    fun restoreExe(canon: String) {
        store.restoreExe(canon)
        refresh()
    }

    fun restoreRoot(canon: String) {
        store.restoreRoot(canon)
        refresh()
    }

    /** Unhides every hidden game folder and loose executable. */
    fun restoreAllHidden() {
        store.restoreAllHidden()
        refresh()
    }

    fun restoreFolder(canon: String) {
        store.restoreFolder(canon)
        refresh()
    }

    fun restoreAllFolders() {
        store.restoreAllFolders()
        refresh()
    }

    /** Formats a raw filesystem path into a readable storage breadcrumb (e.g. `内部存储 / Games / Foo`). */
    fun friendlyPath(path: String, roots: List<StorageRoot>? = null): String {
        val list = roots ?: StorageRoots.list(AmphoraLocale.wrap(app), sdk.sideloadDir)
        val file = File(path)
        val root = StorageRoot.of(list, file) ?: return path
        val rel = file.path.removePrefix(root.dir.path).trimStart(File.separatorChar)
        return if (rel.isEmpty()) root.label else "${root.label} / ${rel.replace(File.separatorChar.toString(), " / ")}"
    }

    /** Drops newly hidden/excluded/installed entries from the live snapshot for immediate UI feedback. */
    fun pruneSnapshot() {
        _snapshot.update(::filtered)
    }

    /** [snap] minus what the latest store state hides and what the library already holds. */
    private fun filtered(snap: DiscoverySnapshot): DiscoverySnapshot {
        val state = store.state.value
        val installed = sdk.library.games.value.orEmpty().map { it.exePath }.toSet()

        fun keep(group: DiscoveredGroup): Boolean {
            // Any of a game folder's exes in the library means the game is.
            if (group.exes.any { it.canonicalPath in installed }) return false
            if (!group.isLoose && state.hides(group.rootCanonicalPath)) return false
            return !group.exes.all { state.hides(it.canonicalPath) }
        }

        val games = snap.games.filter(::keep)
        val others = snap.others.filter(::keep)
        return snap.copy(
            games = games,
            others = others,
            unseenCount = games.count { it.rootCanonicalPath !in state.seenRoots },
            folderStats = LocalGameDiscovery.folderStats(state.pinnedFolders.distinct(), games, others),
        )
    }

    private companion object {
        const val TAG = "AmphoraDiscovery"
        const val DEFAULT_STALE_MS = 30_000L
        const val MAX_PE_CACHE = 5_000
        val cacheJson = Json { ignoreUnknownKeys = true }
        val peCacheSerializer = MapSerializer(String.serializer(), PeCacheEntry.serializer())
    }
}

/** What [DiscoveryCoordinator.addAll] did: newly added, already in the library, and refused. */
data class BatchAdd(
    val added: List<Pair<DiscoveredGroup, Game>>,
    val already: List<Pair<DiscoveredGroup, Game>>,
    val failed: Int,
) {
    /** Announces the outcome with an undo for what was added; nothing at all when nothing happened. */
    fun announce(graph: AppGraph, onUndone: (List<Pair<DiscoveredGroup, Game>>) -> Unit = {}) {
        val text =
            when {
                added.isEmpty() && failed == 0 -> return
                added.isEmpty() -> graph.plural(R.plurals.import_msg_add_all_failed, failed, failed)
                failed > 0 -> graph.plural(R.plurals.import_msg_added_some, added.size, added.size, failed)
                else -> graph.plural(R.plurals.import_msg_added_all, added.size, added.size)
            }
        graph.messages.show(
            text = text,
            tone = if (failed > 0) Message.Tone.Warn else Message.Tone.Ok,
            actionLabel = if (added.isEmpty()) null else graph.string(R.string.btn_undo_count, added.size),
            onAction = {
                graph.scope.launch {
                    added.forEach { (_, game) -> graph.sdk.library.remove(game.id) }
                    onUndone(added)
                    graph.discovery.refresh()
                }
            },
        )
    }
}
