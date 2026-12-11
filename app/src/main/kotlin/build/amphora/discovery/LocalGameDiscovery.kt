package build.amphora.discovery

import android.content.Context
import android.provider.MediaStore
import android.util.Log
import build.amphora.files.suggestGameTitle
import build.amphora.game.ExeRole
import build.amphora.game.GameExeScanner
import build.amphora.sdk.library.Game
import build.amphora.sdk.library.PeArch
import java.io.File
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** One `.exe` file returned by the system MediaStore index or a bounded folder supplemental scan. */
data class IndexedExe(val file: File, val sizeBytes: Long, val modifiedEpochSec: Long)

/** Cached PE header inspection keyed by `(sizeBytes, modifiedEpochSec)`. */
data class PeCacheEntry(val sizeBytes: Long, val modifiedEpochSec: Long, val arch: PeArch?)

/** One ranked PE executable belonging to a [DiscoveredGroup]. */
data class DiscoveredExe(
    val file: File,
    val canonicalPath: String,
    val relativePath: String,
    val sizeBytes: Long,
    val arch: PeArch,
    val role: ExeRole,
    val languageTag: String?,
    val score: Int,
    val isRecommended: Boolean,
) {
    val name: String get() = file.name
}

/** A discovered game directory (or a single loose executable in `others`). */
data class DiscoveredGroup(
    val rootDir: File,
    val rootCanonicalPath: String,
    val title: String,
    val exes: List<DiscoveredExe>,
    val primaryExe: DiscoveredExe,
    val confidence: Int,
    val isConfidentGame: Boolean,
    val isLoose: Boolean = false,
)

data class FolderScanStat(val gameCount: Int, val otherCount: Int)

data class DiscoveryTiming(val indexQueryMs: Long, val supplementalScanMs: Long, val totalMs: Long)

data class DiscoveryResult(
    val games: List<DiscoveredGroup>,
    val others: List<DiscoveredGroup>,
    val folderStats: Map<String, FolderScanStat>,
    val timing: DiscoveryTiming,
)

private const val TAG = "AmphoraDiscovery"

/**
 * Queries Android's indexed `MediaStore.Files` across all mounted external volumes in a single
 * SQLite pass (~20-50 ms on device) with zero recursive FUSE directory crawling.
 */
object MediaStoreExeQuery {
    private val projection =
        arrayOf(
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
        )

    private const val SELECTION = "${MediaStore.Files.FileColumns.DATA} LIKE '%.exe'"

    fun query(context: Context): List<IndexedExe> {
        val resolver = context.contentResolver
        val volumes =
            runCatching { MediaStore.getExternalVolumeNames(context) }
                .getOrElse { setOf(MediaStore.VOLUME_EXTERNAL) }
        val seen = LinkedHashSet<String>()
        val results = ArrayList<IndexedExe>()
        for (volume in volumes) {
            val uri = MediaStore.Files.getContentUri(volume)
            runCatching {
                resolver.query(uri, projection, SELECTION, null, null)?.use { cursor ->
                    val dataCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)
                    val sizeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
                    val modCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)
                    if (dataCol < 0) return@use
                    while (cursor.moveToNext()) {
                        val path = cursor.getString(dataCol) ?: continue
                        if (!path.endsWith(".exe", ignoreCase = true)) continue
                        if (!seen.add(path)) continue
                        val file = File(path)
                        val size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L
                        val mod = if (modCol >= 0) cursor.getLong(modCol) else 0L
                        results += IndexedExe(file = file, sizeBytes = size, modifiedEpochSec = mod)
                    }
                }
            }.onFailure { err ->
                Log.w(TAG, "MediaStore query failed for volume=$volume: ${err.message}")
            }
        }
        return results
    }
}

/**
 * Pure Kotlin local game discovery engine:
 * 1. Reads system index rows via injectable [queryIndex] (no speculative interface, D1).
 * 2. Performs bounded shallow BFS ONLY inside pinned folders (depth <= 4) and sideload dir
 *    (depth <= 2) to cover `.nomedia` and freshly unpacked archives.
 * 3. Deduplicates against existing library games, excluded folders, hidden executables, and
 *    installer/redist noise (reusing [GameExeScanner] classification).
 * 4. Groups by [Game.inferRoot], merges parent-child layouts (e.g. `ffxiv/` + `ffxiv/game/`),
 *    ranks primary executables, and separates confident games from collapsed "other programs".
 */
object LocalGameDiscovery {
    private const val PINNED_MAX_DEPTH = 4
    private const val PINNED_MAX_ENTRIES = 800
    private const val SIDELOAD_MAX_DEPTH = 2
    private const val SIDELOAD_MAX_ENTRIES = 200
    private const val CONFIDENT_SCORE_THRESHOLD = 18
    private const val MIN_STANDALONE_GAME_BYTES = 256 * 1024L

    private val json = Json { ignoreUnknownKeys = true }
    private val gameIniTitleRe = Regex("""(?i)^\s*title\s*=\s*(.+?)\s*$""")
    private val installerHintRe =
        Regex(
            """(?i)(?:^|[\s._\-()\[\]])(setup|install|installer|patch|update|updater|crack|keygen|redist|prereq)(?=$|[\s._\-()\[\]]|\d)""",
        )

    private val looseContainerNames =
        setOf(
            "0",
            "sdcard",
            "emulated",
            "storage",
            "download",
            "downloads",
            "games",
            "pcgames",
            "pc_games",
            "win_games",
            "documents",
            "desktop",
            "dcim",
            "movies",
            "music",
            "pictures",
            "sideload",
            "amphora",
        )

    private val noiseDirSegments =
        setOf(
            "_commonredist",
            "redist",
            "directx",
            "__installer",
            "dotnet",
            "vcredist",
            "__macosx",
            "node_modules",
            ".git",
        )

    private val supplementalSkipDirs =
        noiseDirSegments +
            setOf(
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
                "android",
                "dcim",
                "pictures",
                "music",
                "podcasts",
                "ringtones",
                "alarms",
                "notifications",
            )

    private val gameRuntimeDllHints =
        listOf(
            "unityplayer.dll",
            "gameassembly.dll",
            "steam_api.dll",
            "steam_api64.dll",
            "sdl2.dll",
            "fmod.dll",
            "fmod64.dll",
            "d3dx9",
            "xinput",
            "mono-2.0",
            "nw.dll",
            "ffmpeg.dll",
            "bink2w64.dll",
            "physx",
        )

    private val gameMarkerFiles =
        setOf(
            "steam_appid.txt",
            "game.ini",
            "game.rgssad",
            "game.rgss2a",
            "game.rgss3a",
            "data.xp3",
            "data.win",
            "package.json",
        )

    private val gameMarkerDirs =
        setOf(
            "renpy",
            "engine",
            "www",
            "content",
            "data",
            "mods",
        )

    suspend fun discover(
        state: DiscoveryState,
        existingGames: List<Game>,
        privateAppDirs: List<File>,
        sideloadDir: File?,
        storageRootDirs: List<File>,
        queryIndex: () -> List<IndexedExe>,
        inspect: suspend (File) -> PeArch?,
        peCache: MutableMap<String, PeCacheEntry> = HashMap(),
    ): DiscoveryResult {
        val totalStart = System.nanoTime()

        val privatePrefixes = privateAppDirs.map(::canonicalPathOf)
        val excludedPrefixes = state.excludedFolders.map { canonicalPathOf(File(it.path)) }
        val hiddenPaths = state.hiddenExes.map { canonicalPathOf(File(it.path)) }.toSet()
        val pinnedCanons = state.pinnedFolders.map { canonicalPathOf(File(it)) }.distinct()
        val storageCanons = storageRootDirs.map(::canonicalPathOf).toSet()
        val sideloadCanon = sideloadDir?.let(::canonicalPathOf)

        val existingExePaths = existingGames.map { canonicalPathOf(File(it.exePath)) }.toSet()
        val existingRoots =
            existingGames
                .map { canonicalPathOf(it.directory) }
                .filterNot { isLooseContainerPath(it, storageCanons, sideloadCanon) }
                .toSet()

        // 1. System MediaStore index (only when scanWholeDevice is enabled).
        val indexStart = System.nanoTime()
        val rawByCanon = LinkedHashMap<String, IndexedExe>()
        if (state.scanWholeDevice) {
            for (row in queryIndex()) {
                val canon = canonicalPathOf(row.file)
                rawByCanon[canon] = row
            }
        }
        val indexQueryMs = (System.nanoTime() - indexStart) / 1_000_000L

        // 2. Bounded shallow supplemental scan ONLY for pinned folders (+ sideload dir).
        val suppStart = System.nanoTime()
        for (pinned in pinnedCanons) {
            if (excludedPrefixes.any { isPathInside(pinned, it) }) continue
            val dir = File(pinned)
            if (dir.isDirectory) {
                scanBounded(dir, PINNED_MAX_DEPTH, PINNED_MAX_ENTRIES, excludedPrefixes, rawByCanon)
            }
        }
        if (sideloadDir != null && sideloadDir.isDirectory && sideloadCanon != null) {
            if (excludedPrefixes.none { isPathInside(sideloadCanon, it) }) {
                scanBounded(sideloadDir, SIDELOAD_MAX_DEPTH, SIDELOAD_MAX_ENTRIES, excludedPrefixes, rawByCanon)
            }
        }
        val supplementalScanMs = (System.nanoTime() - suppStart) / 1_000_000L

        // 3. Filter candidates and run cached PE inspection.
        data class VerifiedExe(
            val file: File,
            val canon: String,
            val rootDir: File,
            val rootCanon: String,
            val sizeBytes: Long,
            val arch: PeArch,
        )

        val verified = ArrayList<VerifiedExe>()
        for ((canon, row) in rawByCanon) {
            if (privatePrefixes.any { isPathInside(canon, it) }) continue
            if (excludedPrefixes.any { isPathInside(canon, it) }) continue
            if (!state.scanWholeDevice) {
                val insidePinned = pinnedCanons.any { isPathInside(canon, it) }
                val insideSideload = sideloadCanon != null && isPathInside(canon, sideloadCanon)
                if (!insidePinned && !insideSideload) continue
            }
            if (canon in hiddenPaths) continue
            if (canon in existingExePaths) continue

            val file = row.file
            if (!file.isFile) continue
            if (GameExeScanner.isNoiseExe(file.nameWithoutExtension)) continue
            if (hasNoiseDirSegment(file)) continue

            val inferredRoot = Game.inferRoot(file)
            val rootCanon = canonicalPathOf(inferredRoot)
            if (rootCanon in existingRoots) continue

            val size = if (row.sizeBytes > 0L) row.sizeBytes else file.length()
            val mod = if (row.modifiedEpochSec > 0L) row.modifiedEpochSec else file.lastModified() / 1000L
            val arch = inspectCached(file, canon, size, mod, peCache, inspect) ?: continue

            verified +=
                VerifiedExe(
                    file = file,
                    canon = canon,
                    rootDir = inferredRoot,
                    rootCanon = rootCanon,
                    sizeBytes = size,
                    arch = arch,
                )
        }

        // 4. Separate loose executables in generic containers from dedicated game directories.
        val looseExes = ArrayList<VerifiedExe>()
        val groupedByRoot = LinkedHashMap<String, MutableList<VerifiedExe>>()
        for (item in verified) {
            if (isLooseContainerPath(item.rootCanon, storageCanons, sideloadCanon)) {
                looseExes += item
            } else {
                groupedByRoot.getOrPut(item.rootCanon) { ArrayList() }.add(item)
            }
        }

        // 5. Merge parent-child game directories (e.g. `ffxiv/` + `ffxiv/game/`, depth <= 2)
        //    so split launcher + engine-subdir layouts present as one single game card.
        val sortedRoots = groupedByRoot.keys.sortedBy { it.count { c -> c == File.separatorChar } }
        val mergedByRoot = LinkedHashMap<String, MutableList<VerifiedExe>>()
        for (root in sortedRoots) {
            val items = groupedByRoot[root].orEmpty()
            val ancestor =
                mergedByRoot.keys.firstOrNull { candidateParent ->
                    isPathInside(root, candidateParent) &&
                        relativeDepth(root, candidateParent) in 1..2
                }
            if (ancestor != null) {
                mergedByRoot[ancestor]?.addAll(items)
            } else {
                mergedByRoot[root] = items.toMutableList()
            }
        }

        // Drop any merged root that actually belongs to an already-installed game (e.g. child was installed).
        val existingParentMatch =
            existingGames
                .map { canonicalPathOf(it.directory) }
                .filterNot { isLooseContainerPath(it, storageCanons, sideloadCanon) }
        mergedByRoot.keys.removeAll { root ->
            existingParentMatch.any { owned ->
                owned == root || (isPathInside(owned, root) && relativeDepth(owned, root) in 1..2)
            }
        }

        // 6. Score executables within each group and classify confident games vs others.
        val games = ArrayList<DiscoveredGroup>()
        val others = ArrayList<DiscoveredGroup>()

        for ((rootCanon, entries) in mergedByRoot) {
            val rootDir = File(rootCanon)
            val rootChildrenLower =
                rootDir.listFiles()?.map { it.name.lowercase(Locale.ROOT) }?.toSet().orEmpty()
            val scored =
                entries.map { entry ->
                    val rel =
                        entry.canon
                            .removePrefix(rootCanon)
                            .trimStart(File.separatorChar)
                            .ifEmpty { entry.file.name }
                    val role = GameExeScanner.classifyRole(entry.file.nameWithoutExtension)
                    val lang = GameExeScanner.detectLanguageTag(entry.file.nameWithoutExtension)
                    val score =
                        scoreCandidate(
                            file = entry.file,
                            relativePath = rel,
                            rootDir = rootDir,
                            rootChildrenLower = rootChildrenLower,
                            sizeBytes = entry.sizeBytes,
                            role = role,
                            languageTag = lang,
                        )
                    DiscoveredExe(
                        file = entry.file,
                        canonicalPath = entry.canon,
                        relativePath = rel,
                        sizeBytes = entry.sizeBytes,
                        arch = entry.arch,
                        role = role,
                        languageTag = lang,
                        score = score,
                        isRecommended = false,
                    )
                }.sortedWith(
                    compareByDescending<DiscoveredExe> { it.score }
                        .thenBy { it.role.ordinal }
                        .thenBy { it.relativePath.count { c -> c == File.separatorChar } }
                        .thenByDescending { it.sizeBytes }
                        .thenBy { it.name.lowercase(Locale.ROOT) },
                )
            if (scored.isEmpty()) continue
            val ranked = scored.mapIndexed { index, exe -> exe.copy(isRecommended = index == 0) }
            val best = ranked.first()
            val looksInstaller = installerHintRe.containsMatchIn(best.file.nameWithoutExtension)
            val hasStructureSignal = best.score >= CONFIDENT_SCORE_THRESHOLD
            val standaloneBigGame =
                best.role == ExeRole.Primary &&
                    !looksInstaller &&
                    best.sizeBytes >= MIN_STANDALONE_GAME_BYTES
            val confident =
                best.role == ExeRole.Primary &&
                    !looksInstaller &&
                    (hasStructureSignal || standaloneBigGame)
            val group =
                DiscoveredGroup(
                    rootDir = rootDir,
                    rootCanonicalPath = rootCanon,
                    title = inferGroupTitle(best.file, rootDir),
                    exes = ranked,
                    primaryExe = best,
                    confidence = best.score,
                    isConfidentGame = confident,
                    isLoose = false,
                )
            if (confident) games += group else others += group
        }

        // Loose executables in generic storage containers always land in `others`.
        for (entry in looseExes) {
            val role = GameExeScanner.classifyRole(entry.file.nameWithoutExtension)
            val lang = GameExeScanner.detectLanguageTag(entry.file.nameWithoutExtension)
            val exe =
                DiscoveredExe(
                    file = entry.file,
                    canonicalPath = entry.canon,
                    relativePath = entry.file.name,
                    sizeBytes = entry.sizeBytes,
                    arch = entry.arch,
                    role = role,
                    languageTag = lang,
                    score = 0,
                    isRecommended = true,
                )
            others +=
                DiscoveredGroup(
                    rootDir = entry.file.parentFile ?: entry.rootDir,
                    rootCanonicalPath = entry.canon,
                    title = suggestGameTitle(entry.file),
                    exes = listOf(exe),
                    primaryExe = exe,
                    confidence = 0,
                    isConfidentGame = false,
                    isLoose = true,
                )
        }

        games.sortWith(
            compareByDescending<DiscoveredGroup> {
                it.confidence
            }.thenBy { it.title.lowercase(Locale.ROOT) },
        )
        others.sortBy { it.title.lowercase(Locale.ROOT) }

        // 7. Compute per-pinned-folder counts for the Folders tab.
        val folderStats =
            pinnedCanons.associateWith { pinned ->
                FolderScanStat(
                    gameCount = games.count { isPathInside(it.rootCanonicalPath, pinned) },
                    otherCount = others.count { isPathInside(it.primaryExe.canonicalPath, pinned) },
                )
            }

        val totalMs = (System.nanoTime() - totalStart) / 1_000_000L
        return DiscoveryResult(
            games = games,
            others = others,
            folderStats = folderStats,
            timing = DiscoveryTiming(indexQueryMs, supplementalScanMs, totalMs),
        )
    }

    private fun scanBounded(
        root: File,
        maxDepth: Int,
        maxEntries: Int,
        excludedPrefixes: List<String>,
        out: MutableMap<String, IndexedExe>,
    ) {
        val queue = ArrayDeque<Pair<File, Int>>()
        queue.add(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < maxEntries) {
            val (dir, depth) = queue.removeFirst()
            val children = dir.listFiles() ?: continue
            for (child in children) {
                visited++
                if (visited > maxEntries) break
                val name = child.name
                if (name.startsWith('.')) continue
                if (child.isDirectory) {
                    if (depth >= maxDepth) continue
                    val lower = name.lowercase(Locale.ROOT)
                    if (lower in supplementalSkipDirs) continue
                    val childCanon = canonicalPathOf(child)
                    if (excludedPrefixes.any { isPathInside(childCanon, it) }) continue
                    queue.add(child to (depth + 1))
                } else if (child.isFile && name.endsWith(".exe", ignoreCase = true)) {
                    val canon = canonicalPathOf(child)
                    if (canon !in out) {
                        out[canon] =
                            IndexedExe(
                                file = child,
                                sizeBytes = child.length(),
                                modifiedEpochSec = child.lastModified() / 1000L,
                            )
                    }
                }
            }
        }
    }

    private suspend fun inspectCached(
        file: File,
        canon: String,
        size: Long,
        mod: Long,
        peCache: MutableMap<String, PeCacheEntry>,
        inspect: suspend (File) -> PeArch?,
    ): PeArch? {
        val cached = peCache[canon]
        if (cached != null && cached.sizeBytes == size && cached.modifiedEpochSec == mod) {
            return cached.arch
        }
        val arch = inspect(file)
        peCache[canon] = PeCacheEntry(sizeBytes = size, modifiedEpochSec = mod, arch = arch)
        return arch
    }

    private fun scoreCandidate(
        file: File,
        relativePath: String,
        rootDir: File,
        rootChildrenLower: Set<String>,
        sizeBytes: Long,
        role: ExeRole,
        languageTag: String?,
    ): Int {
        var score = 0
        val stem = file.nameWithoutExtension
        val stemLower = stem.lowercase(Locale.ROOT)
        val relLower = relativePath.lowercase(Locale.ROOT)
        val exeDir = file.parentFile
        val siblingNamesLower =
            if (exeDir == null || exeDir == rootDir) {
                rootChildrenLower
            } else {
                exeDir.listFiles()?.map { it.name.lowercase(Locale.ROOT) }?.toSet().orEmpty()
            }

        if (role == ExeRole.Utility) score -= 60
        if (installerHintRe.containsMatchIn(stem)) score -= 50

        // Unity signals: `<stem>_Data/` or `UnityPlayer.dll`.
        if ("${stemLower}_data" in siblingNamesLower || "unityplayer.dll" in siblingNamesLower) {
            score += 50
        }

        // Unreal Engine Shipping binary signal.
        if (relLower.contains("binaries/") && stemLower.contains("shipping")) {
            score += 50
        } else if ("engine" in rootChildrenLower && relLower.contains("binaries/")) {
            score += 35
        }

        // Store / VN / RPG Maker / Godot structural markers.
        val hasMarker =
            siblingNamesLower.any { it in gameMarkerFiles || it.startsWith("goggame-") } ||
                rootChildrenLower.any { it in gameMarkerFiles || it in gameMarkerDirs }
        if (hasMarker) score += 30

        // Game runtime DLLs beside the executable.
        if (siblingNamesLower.any { dll -> gameRuntimeDllHints.any { hint -> dll.startsWith(hint) } }) {
            score += 18
        }

        // Token similarity with the game root directory name.
        val folderTokens = tokenize(rootDir.name)
        val exeTokens = tokenize(stem)
        if (folderTokens.isNotEmpty() && exeTokens.isNotEmpty()) {
            val overlap = folderTokens.intersect(exeTokens).size
            if (overlap > 0) {
                score +=
                    if (overlap == folderTokens.size || stemLower == rootDir.name.lowercase(Locale.ROOT)) 35 else 24
            }
        }

        // Localized Chinese build hint (e.g. `PAL_CHS.exe`, `游戏汉化版.exe`).
        if (languageTag != null && role == ExeRole.Primary) score += 20

        // Depth inside root: top-level or 1-level subdir preferred over deeply nested helpers.
        val depth = relativePath.count { it == File.separatorChar }
        score +=
            when (depth) {
                0 -> 12
                1 -> 6
                else -> 0
            }

        // Size signal.
        score +=
            when {
                sizeBytes >= 2 * 1024 * 1024L -> 15
                sizeBytes >= 512 * 1024L -> 8
                sizeBytes < 100 * 1024L -> -10
                else -> 0
            }

        return score
    }

    /** Fast metadata-first title inference without heavy tail-byte PE scanning. */
    internal fun inferGroupTitle(primaryExe: File, rootDir: File): String {
        readQuickDirTitle(rootDir)?.let { return it }
        primaryExe.parentFile?.takeIf { it != rootDir }?.let { dir ->
            readQuickDirTitle(dir)?.let { return it }
        }
        val rootName = rootDir.name.trim()
        val genericDirs =
            looseContainerNames + setOf("bin", "bin32", "bin64", "binaries", "win32", "win64", "x64", "x86", "game")
        val suggestedFromExe = suggestGameTitle(primaryExe)
        val stemLower = primaryExe.nameWithoutExtension.lowercase(Locale.ROOT)
        val genericStem =
            stemLower in setOf("game", "main", "start", "play", "client", "app", "nw", "siglusengine", "bgi", "krkr")
        return if (genericStem && rootName.isNotEmpty() && rootName.lowercase(Locale.ROOT) !in genericDirs) {
            cleanFolderDisplayName(rootName)
        } else if (rootName.isNotEmpty() &&
            rootName.lowercase(Locale.ROOT) !in genericDirs &&
            rootName.any { Character.isIdeographic(it.code) } &&
            !suggestedFromExe.any { Character.isIdeographic(it.code) }
        ) {
            // Preserve Chinese/Japanese folder title when the executable itself has an ASCII engine/short name.
            cleanFolderDisplayName(rootName)
        } else {
            suggestedFromExe
        }
    }

    private fun readQuickDirTitle(dir: File): String? {
        // RPG Maker MV / MZ: www/data/System.json or data/System.json
        for (rel in listOf("www/data/System.json", "data/System.json")) {
            val f = File(dir, rel)
            if (f.isFile && f.length() in 2L..65_536L) {
                val title =
                    runCatching {
                        (json.parseToJsonElement(f.readText()) as? JsonObject)
                            ?.get("gameTitle")
                            ?.jsonPrimitive
                            ?.contentOrNull
                            ?.trim()
                    }.getOrNull()
                if (!title.isNullOrBlank() && title.length in 2..120) return title
            }
        }
        // RPG Maker XP/VX/Ace: Game.ini
        val ini = File(dir, "Game.ini")
        if (ini.isFile && ini.length() in 4L..16_384L) {
            val title =
                runCatching {
                    ini.readLines().firstNotNullOfOrNull { line ->
                        gameIniTitleRe.find(line)?.groupValues?.getOrNull(1)?.trim()
                    }
                }.getOrNull()
            if (!title.isNullOrBlank() && title.length in 2..120) return title
        }
        return null
    }

    private fun cleanFolderDisplayName(raw: String): String {
        val cleaned = raw.trim()
        if (cleaned.any { Character.isIdeographic(it.code) } || cleaned.contains(' ')) return cleaned
        return cleaned
            .split('_', '-')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { word ->
                if (word.any { it.isUpperCase() }) word else word.replaceFirstChar { it.uppercaseChar() }
            }.ifEmpty { cleaned }
    }

    private fun isLooseContainerPath(canonDir: String, storageCanons: Set<String>, sideloadCanon: String?): Boolean {
        if (canonDir == "/" || canonDir in storageCanons || canonDir == sideloadCanon) return true
        val name = File(canonDir).name.lowercase(Locale.ROOT)
        return name in looseContainerNames
    }

    private fun hasNoiseDirSegment(file: File): Boolean {
        var cur = file.parentFile
        var hops = 0
        while (cur != null && hops < 6) {
            if (cur.name.lowercase(Locale.ROOT) in noiseDirSegments) return true
            cur = cur.parentFile
            hops++
        }
        return false
    }

    private fun relativeDepth(child: String, parent: String): Int {
        val rel = child.removePrefix(parent).trimStart(File.separatorChar)
        if (rel.isEmpty()) return 0
        return rel.count { it == File.separatorChar } + 1
    }

    private fun tokenize(name: String): Set<String> = name.lowercase(Locale.ROOT)
        .split(Regex("""[\s._\-()\[\]]+"""))
        .filter { it.length >= 2 && it !in STOP_TOKENS }
        .toSet()

    private val STOP_TOKENS = setOf("the", "of", "and", "win64", "win32", "x64", "x86", "shipping", "game", "demo")
}
