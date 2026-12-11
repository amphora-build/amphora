package build.amphora.plugin.host.internal

import android.os.Binder
import android.os.ParcelFileDescriptor
import build.amphora.plugin.CloudSaveRoots
import build.amphora.plugin.FileListPage
import build.amphora.plugin.FileStat
import build.amphora.plugin.IFileBroker
import build.amphora.plugin.PluginContract
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Host-enforced safety net for cloud save overwrites and deletes (19-CLOUD-SYNC-DESIGN I2).
 *
 * Lazily creates `<backupRoot>/<yyyyMMdd-HHmmss-SSS>/` on the first real mutation of an existing
 * file, copies each affected file at most once per sync, and keeps at most [maxSnapshots] snapshots
 * under [backupRoot] so disk usage stays bounded.
 */
internal class CloudConflictBackup(
    private val backupRoot: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxSnapshots: Int = MAX_SNAPSHOTS,
) {
    private val lock = Any()
    private val backedUp = HashSet<String>()

    @Volatile
    var snapshotDir: File? = null
        private set

    fun backupIfExists(rootName: String, subRelPath: String, existing: File) {
        if (!exists(existing)) return
        if (shouldSkipBackup(rootName, subRelPath)) return
        synchronized(lock) {
            if (Files.isSymbolicLink(existing.toPath())) return
            if (existing.isDirectory) {
                backupDirectoryLocked(rootName, subRelPath, existing)
            } else if (existing.isFile) {
                backupFileLocked(rootName, subRelPath, existing)
            }
        }
    }

    private fun backupDirectoryLocked(rootName: String, baseRel: String, dir: File) {
        val children = dir.listFiles().orEmpty()
        for (child in children) {
            val childRel = if (baseRel.isEmpty()) child.name else "$baseRel/${child.name}"
            if (Files.isSymbolicLink(child.toPath())) continue
            if (child.isDirectory) {
                backupDirectoryLocked(rootName, childRel, child)
            } else if (child.isFile) {
                backupFileLocked(rootName, childRel, child)
            }
        }
    }

    private fun backupFileLocked(rootName: String, subRelPath: String, file: File) {
        val key = "$rootName/${subRelPath.lowercase(Locale.ROOT)}"
        if (!backedUp.add(key)) return
        val dir = ensureSnapshotDirLocked()
        val dest = File(File(dir, rootName), subRelPath)
        val parent = dest.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs()) {
            throw IOException("Cannot create cloud conflict backup parent: $parent")
        }
        Files.copy(file.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun ensureSnapshotDirLocked(): File {
        snapshotDir?.let { return it }
        if (!backupRoot.isDirectory && !backupRoot.mkdirs()) {
            throw IOException("Cannot create cloud conflict backup root: $backupRoot")
        }
        val stamp =
            SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .format(Date(clock()))
        var candidate = File(backupRoot, stamp)
        var suffix = 1
        while (exists(candidate)) {
            candidate = File(backupRoot, "$stamp-$suffix")
            suffix++
        }
        if (!candidate.mkdirs()) throw IOException("Cannot create cloud conflict snapshot dir: $candidate")
        pruneOldSnapshotsLocked(keep = candidate.name)
        snapshotDir = candidate
        return candidate
    }

    private fun pruneOldSnapshotsLocked(keep: String) {
        val dirs =
            backupRoot
                .listFiles()
                .orEmpty()
                .filter { it.isDirectory }
                .sortedBy { it.name }
        val excess = dirs.size - maxSnapshots
        if (excess <= 0) return
        var removed = 0
        for (old in dirs) {
            if (removed >= excess) break
            if (old.name == keep) continue
            runCatching { deleteTree(old) }
            removed++
        }
    }

    companion object {
        const val MAX_SNAPSHOTS: Int = 3

        private fun shouldSkipBackup(rootName: String, subRelPath: String): Boolean {
            val lower = subRelPath.lowercase(Locale.ROOT)
            if (lower.endsWith(".part") || lower.endsWith(".tmp") || lower.endsWith(".amphora-sync.part")) {
                return true
            }
            if (rootName == CloudSaveRoots.RUNTIME && lower.endsWith("/remotecache.vdf")) {
                return true
            }
            return false
        }
    }
}

/**
 * Multi-root `IFileBroker` capability for cloud save synchronization (19-CLOUD-SYNC-DESIGN §3.2).
 *
 * Exposes the 8 generic virtual roots in [CloudSaveRoots.ALL] without revealing host paths or
 * embedding store-specific rules. Enforces:
 * - UID and revocation checks identical to [HostFileBroker];
 * - per-root [SandboxPath] traversal and symlink escape protection (case-insensitive, case-preserving);
 * - no cross-root renames and no deletion of any virtual root itself;
 * - executable/script extension write and delete block under [CloudSaveRoots.GAME];
 * - optional automatic pre-mutation backup through [backup].
 */
internal class CloudSaveFileBroker(
    private val roots: Map<String, File>,
    private val pluginUid: Int,
    private val callingUid: () -> Int = Binder::getCallingUid,
    private val opener: (File, Int) -> ParcelFileDescriptor = ParcelFileDescriptor::open,
    private val allocatable: (File) -> Long = File::getUsableSpace,
    private val backup: CloudConflictBackup? = null,
) : IFileBroker.Stub() {
    private val sandboxes: Map<String, SandboxPath> = roots.mapValues { (_, dir) -> SandboxPath(dir) }

    @Volatile
    var revoked: Boolean = false
        private set

    fun revoke() {
        revoked = true
    }

    override fun open(relPath: String, mode: Int): ParcelFileDescriptor = guarded {
        require(mode and ALLOWED_MODES.inv() == 0) { "Unsupported mode bits 0x${Integer.toHexString(mode)}" }
        val (rootName, subSegments) = parseSubPath(relPath, allowRootSelf = false)
        val isMutating = (mode and MUTATING_MODES) != 0
        if (isMutating && rootName == CloudSaveRoots.GAME) {
            rejectProtectedGameFile(subSegments.last(), relPath)
        }
        val rootDir = roots.getValue(rootName)
        val sandbox = sandboxes.getValue(rootName)
        val file =
            if (mode and ParcelFileDescriptor.MODE_CREATE != 0) {
                ensureRootDir(rootDir)
                sandbox.resolveForCreate(subSegments)
            } else {
                if (!rootDir.isDirectory) throw FileNotFoundException("No such file: $relPath")
                sandbox.resolveExisting(subSegments) ?: throw FileNotFoundException("No such file: $relPath")
            }
        require(!file.isDirectory) { "Is a directory: $relPath" }
        if (isMutating && exists(file)) {
            backup?.backupIfExists(rootName, sandbox.relative(file), file)
        }
        opener(file, mode)
    }

    override fun rename(fromRel: String, toRel: String): Boolean = guarded {
        val (fromRoot, fromSub) = parseSubPath(fromRel, allowRootSelf = false)
        val (toRoot, toSub) = parseSubPath(toRel, allowRootSelf = false)
        if (fromRoot != toRoot) throw SecurityException("Cross-root rename not allowed: $fromRel -> $toRel")
        if (fromRoot == CloudSaveRoots.GAME) {
            rejectProtectedGameFile(fromSub.last(), fromRel)
            rejectProtectedGameFile(toSub.last(), toRel)
        }
        val rootDir = roots.getValue(fromRoot)
        if (!rootDir.isDirectory) return@guarded false
        val sandbox = sandboxes.getValue(fromRoot)
        val from = sandbox.resolveExisting(fromSub) ?: return@guarded false
        var to = sandbox.resolveForCreate(toSub)
        val sameFile = exists(to) && Files.isSameFile(from.toPath(), to.toPath())
        if (sameFile) {
            to = File(to.parentFile, toSub.last())
        } else if (exists(to)) {
            backup?.backupIfExists(toRoot, sandbox.relative(to), to)
        }
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
            true
        } catch (_: IOException) {
            try {
                Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
                true
            } catch (_: IOException) {
                false
            }
        }
    }

    override fun delete(relPath: String, recursive: Boolean): Boolean = guarded {
        val (rootName, subSegments) = parseSubPath(relPath, allowRootSelf = true)
        if (subSegments.isEmpty()) throw SecurityException("Cannot delete virtual root: $rootName")
        if (rootName == CloudSaveRoots.GAME) {
            rejectProtectedGameFile(subSegments.last(), relPath)
        }
        val rootDir = roots.getValue(rootName)
        if (!rootDir.isDirectory) return@guarded false
        val sandbox = sandboxes.getValue(rootName)
        val file = sandbox.resolveExisting(subSegments) ?: return@guarded false
        val path = file.toPath()
        val link = Files.isSymbolicLink(path)
        if (!link && file.canonicalFile == sandbox.root) throw SecurityException("Cannot delete virtual root")
        if (rootName == CloudSaveRoots.GAME && recursive && !link &&
            Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
        ) {
            rejectProtectedGameTree(file)
        }
        if (!link) {
            backup?.backupIfExists(rootName, sandbox.relative(file), file)
        }
        if (recursive && !link && Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            deleteTree(file)
        } else {
            try {
                Files.delete(path)
                true
            } catch (_: IOException) {
                false
            }
        }
    }

    override fun stat(relPath: String): FileStat? = guarded {
        if (relPath.isEmpty()) {
            return@guarded FileStat().apply {
                this.relPath = ""
                isDir = true
                sizeBytes = 0L
                mtimeMs = 0L
            }
        }
        val (rootName, subSegments) = parseSubPath(relPath, allowRootSelf = true)
        val rootDir = roots.getValue(rootName)
        if (!rootDir.isDirectory) return@guarded null
        if (subSegments.isEmpty()) {
            return@guarded FileStat().apply {
                this.relPath = rootName
                isDir = true
                sizeBytes = 0L
                mtimeMs = rootDir.lastModified()
            }
        }
        val sandbox = sandboxes.getValue(rootName)
        val file = sandbox.resolveExisting(subSegments) ?: return@guarded null
        statOf(rootName, sandbox, file)
    }

    override fun list(relPath: String, pageToken: String?, pageSize: Int): FileListPage = guarded {
        require(pageSize >= 1) { "pageSize must be >= 1, was $pageSize" }
        val limit = pageSize.coerceAtMost(PluginContract.MAX_PAGE_SIZE)
        val budget = PluginContract.MAX_PAGE_BYTES - ParcelSize.PAGE_OVERHEAD
        if (relPath.isEmpty()) {
            val names =
                roots.keys
                    .filter { roots.getValue(it).isDirectory }
                    .sorted()
                    .filter { pageToken == null || it > pageToken }
            val entries = ArrayList<FileStat>(minOf(limit, names.size))
            var bytes = 0
            for (name in names) {
                if (entries.size == limit) break
                val stat = FileStat().apply {
                    this.relPath = name
                    isDir = true
                    sizeBytes = 0L
                    mtimeMs = roots.getValue(name).lastModified()
                }
                val size = ParcelSize.fileStat(stat)
                if (entries.isNotEmpty() && bytes + size > budget) break
                entries += stat
                bytes += size
            }
            return@guarded FileListPage().apply {
                this.entries = entries
                nextPageToken = if (entries.size < names.size) names[entries.size - 1] else null
            }
        }
        val (rootName, subSegments) = parseSubPath(relPath, allowRootSelf = true)
        val rootDir = roots.getValue(rootName)
        if (!rootDir.isDirectory) throw FileNotFoundException("No such directory: $relPath")
        val sandbox = sandboxes.getValue(rootName)
        val dir =
            if (subSegments.isEmpty()) {
                rootDir
            } else {
                sandbox.resolveExisting(subSegments) ?: throw FileNotFoundException("No such directory: $relPath")
            }
        require(dir.isDirectory) { "Not a directory: $relPath" }
        val names = dir.list().orEmpty().sorted().filter { pageToken == null || it > pageToken }
        val entries = ArrayList<FileStat>(minOf(limit, names.size))
        var bytes = 0
        for (name in names) {
            if (entries.size == limit) break
            val stat = statOf(rootName, sandbox, File(dir, name))
            val size = ParcelSize.fileStat(stat)
            if (entries.isNotEmpty() && bytes + size > budget) break
            entries += stat
            bytes += size
        }
        FileListPage().apply {
            this.entries = entries
            nextPageToken = if (entries.size < names.size) names[entries.size - 1] else null
        }
    }

    override fun allocatableBytes(): Long = guarded {
        val probe = roots.values.firstOrNull { it.isDirectory }
            ?: roots.values.firstOrNull()?.parentFile
            ?: return@guarded 0L
        allocatable(probe)
    }

    private fun parseSubPath(relPath: String, allowRootSelf: Boolean): Pair<String, List<String>> {
        require(relPath.isNotEmpty()) { "Empty path" }
        require('\u0000' !in relPath) { "NUL in path" }
        require('\\' !in relPath) { "Backslash in path: $relPath" }
        require(!relPath.startsWith('/')) { "Absolute path: $relPath" }
        val segments = relPath.split('/')
        for (segment in segments) {
            require(segment.isNotEmpty() && segment != "." && segment != "..") { "Invalid path: $relPath" }
        }
        val rootName = segments.first()
        if (rootName !in roots) {
            throw SecurityException("Unknown cloud save root '$rootName' in path: $relPath")
        }
        val sub = segments.drop(1)
        if (!allowRootSelf && sub.isEmpty()) {
            throw IllegalArgumentException("Path must target an entry under '$rootName': $relPath")
        }
        return rootName to sub
    }

    private fun ensureRootDir(rootDir: File) {
        if (!rootDir.isDirectory && !rootDir.mkdirs()) {
            throw IOException("Cannot create cloud save root directory: $rootDir")
        }
    }

    private fun statOf(rootName: String, sandbox: SandboxPath, file: File): FileStat = FileStat().apply {
        val sub = sandbox.relative(file)
        relPath = if (sub.isEmpty()) rootName else "$rootName/$sub"
        isDir = file.isDirectory
        sizeBytes = if (isDir) 0L else file.length()
        mtimeMs = file.lastModified()
    }

    private fun rejectProtectedGameFile(fileName: String, relPath: String) {
        val lower = fileName.lowercase(Locale.ROOT)
        val dot = lower.lastIndexOf('.')
        if (dot > 0 && lower.substring(dot) in BLOCKED_GAME_EXTENSIONS) {
            throw SecurityException("Cannot modify protected executable file under game/ root: $relPath")
        }
    }

    private fun rejectProtectedGameTree(dir: File) {
        val stack = ArrayDeque<File>()
        stack.addLast(dir)
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            for (child in cur.listFiles().orEmpty()) {
                if (Files.isSymbolicLink(child.toPath())) continue
                if (child.isDirectory) {
                    stack.addLast(child)
                } else {
                    rejectProtectedGameFile(child.name, child.name)
                }
            }
        }
    }

    private inline fun <T> guarded(block: () -> T): T {
        if (revoked) throw SecurityException("FileBroker revoked")
        val uid = callingUid()
        if (uid != pluginUid) throw SecurityException("FileBroker caller uid $uid is not the plugin")
        return try {
            block()
        } catch (e: IOException) {
            throw IllegalStateException(e.message ?: e.javaClass.simpleName, e)
        }
    }

    companion object {
        const val WINE_USER_NAME: String = "steamuser"

        private const val ALLOWED_MODES =
            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or
                ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_APPEND

        private const val MUTATING_MODES =
            ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_READ_WRITE or
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or
                ParcelFileDescriptor.MODE_APPEND

        internal val BLOCKED_GAME_EXTENSIONS: Set<String> = setOf(
            ".exe",
            ".dll",
            ".so",
            ".sys",
            ".bat",
            ".cmd",
            ".ps1",
            ".msi",
            ".scr",
            ".com",
            ".vbs",
            ".jar",
            ".ocx",
            ".cpl",
            ".drv",
        )

        /** Builds the canonical 8-root map from a prefix's `userdata` dir, game dir, and plugin runtime dir. */
        fun buildRoots(userdataDir: File, gameDir: File, runtimeDir: File): Map<String, File> {
            val steamUser = File(userdataDir, WINE_USER_NAME)
            val appData = File(steamUser, "AppData")
            return linkedMapOf(
                CloudSaveRoots.DOCUMENTS to File(steamUser, "Documents"),
                CloudSaveRoots.APPDATA_LOCAL to File(appData, "Local"),
                CloudSaveRoots.APPDATA_LOCALLOW to File(appData, "LocalLow"),
                CloudSaveRoots.APPDATA_ROAMING to File(appData, "Roaming"),
                CloudSaveRoots.SAVED_GAMES to File(steamUser, "Saved Games"),
                CloudSaveRoots.PUBLIC_DOCUMENTS to File(File(userdataDir, "Public"), "Documents"),
                CloudSaveRoots.GAME to gameDir,
                CloudSaveRoots.RUNTIME to runtimeDir,
            )
        }
    }
}
