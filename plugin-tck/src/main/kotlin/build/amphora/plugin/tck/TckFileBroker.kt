package build.amphora.plugin.tck

import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import build.amphora.plugin.FileListPage
import build.amphora.plugin.FileStat
import build.amphora.plugin.IFileBroker
import build.amphora.plugin.PluginContract
import java.io.File
import java.io.FileNotFoundException

/**
 * Reference host-side [IFileBroker] over [root], enforcing the invariants of 17 §5.1 as strictly
 * as a production host:
 * - every call must come from [pluginUid] and fails with `SecurityException` after [revoke];
 * - paths are relative `/`-separated segments: empty segments, `.`, `..`, NUL, `\` and leading
 *   `/` are rejected (`IllegalArgumentException`), and symlink escapes are refused (`SecurityException`);
 * - lookups match case-insensitively and creation keeps the first spelling, so `Data/` and
 *   `data/` stay one directory;
 * - `open` with `MODE_CREATE` and `rename` create missing parent directories.
 *
 * Errors only use exception types Binder carries back to the plugin.
 */
public class TckFileBroker(
    /** The game root; created if missing. */
    public val root: File,
    /** The only UID allowed to call. */
    private val pluginUid: Int,
    /** Answers [allocatableBytes] like a host (`getAllocatableBytes`); null falls back to `usableSpace`. */
    private val storage: StorageManager? = null,
) : IFileBroker.Stub() {
    internal var callingUid: () -> Int = Binder::getCallingUid

    private val canonicalRoot: File = root.apply { mkdirs() }.canonicalFile

    @Volatile private var revoked = false

    /** Revokes the broker, as a host does with `CANCEL`: every later call throws `SecurityException`. */
    public fun revoke() {
        revoked = true
    }

    override fun open(relPath: String, mode: Int): ParcelFileDescriptor = guarded {
        val file = resolveNonRoot(relPath)
        if (mode and ParcelFileDescriptor.MODE_CREATE != 0) file.parentFile?.mkdirs()
        try {
            ParcelFileDescriptor.open(file, mode)
        } catch (e: FileNotFoundException) {
            throw IllegalStateException("Cannot open $relPath: ${e.message}")
        }
    }

    override fun rename(fromRel: String, toRel: String): Boolean = guarded {
        val from = resolveNonRoot(fromRel)
        val to = resolveNonRoot(toRel)
        if (!from.exists()) return@guarded false
        to.parentFile?.mkdirs()
        from.renameTo(to)
    }

    override fun delete(relPath: String, recursive: Boolean): Boolean = guarded {
        val file = resolveNonRoot(relPath)
        if (recursive) file.deleteRecursively() else file.delete()
    }

    override fun stat(relPath: String): FileStat? = guarded { resolve(relPath).takeIf(File::exists)?.let(::fileStat) }

    override fun list(relPath: String, pageToken: String?, pageSize: Int): FileListPage = guarded {
        require(pageSize >= 1) { "pageSize must be >= 1, was $pageSize" }
        val dir = resolve(relPath)
        require(dir.isDirectory) { "Not a directory: $relPath" }
        val children = dir.listFiles().orEmpty().sortedBy(File::getName)
        val start = pageToken?.toIntOrNull() ?: 0
        require(start in 0..children.size) { "Invalid page token $pageToken" }
        val end = minOf(children.size, start + pageSize.coerceAtMost(PluginContract.MAX_PAGE_SIZE))
        FileListPage().apply {
            entries = children.subList(start, end).map(::fileStat)
            nextPageToken = end.takeIf { it < children.size }?.toString()
        }
    }

    override fun allocatableBytes(): Long = guarded {
        storage?.let { runCatching { it.getAllocatableBytes(it.getUuidForPath(canonicalRoot)) }.getOrNull() }
            ?: canonicalRoot.usableSpace
    }

    /**
     * Maps [relPath] to a file below [root] (the root itself for `""`), reusing existing entries
     * whose names match case-insensitively. Throws `IllegalArgumentException` for malformed paths
     * and `SecurityException` for symlink escapes.
     */
    public fun resolve(relPath: String): File {
        var file = canonicalRoot
        for (segment in segments(relPath)) {
            val names = file.list().orEmpty()
            val name =
                names.firstOrNull { it == segment } ?: names.firstOrNull { it.equals(segment, ignoreCase = true) }
            file = File(file, name ?: segment)
        }
        val canonical = file.canonicalFile
        if (canonical != canonicalRoot && !canonical.path.startsWith(canonicalRoot.path + File.separator)) {
            throw SecurityException("$relPath escapes the game root")
        }
        return file
    }

    /** The on-disk relative path of [file] below [root]. */
    public fun relativePath(file: File): String = file.relativeTo(canonicalRoot).invariantSeparatorsPath

    /** Sibling names under [root] that differ only by case; must stay empty for a correct broker. */
    public fun caseCollisions(): List<String> = canonicalRoot.walkTopDown().filter(File::isDirectory).flatMap { dir ->
        dir.list().orEmpty().groupBy(String::lowercase).values.filter {
            it.size > 1
        }.map { relativePath(File(dir, it[0])) }
    }.toList()

    private fun resolveNonRoot(relPath: String): File {
        require(relPath.isNotEmpty()) { "Empty path" }
        return resolve(relPath)
    }

    private fun fileStat(file: File): FileStat = FileStat().apply {
        relPath = relativePath(file)
        sizeBytes = if (file.isFile) file.length() else 0
        mtimeMs = file.lastModified()
        isDir = file.isDirectory
    }

    private inline fun <T> guarded(block: () -> T): T {
        val uid = callingUid()
        if (uid != pluginUid) throw SecurityException("Caller uid $uid is not the plugin uid $pluginUid")
        if (revoked) throw SecurityException("File broker revoked")
        return block()
    }

    private companion object {
        fun segments(relPath: String): List<String> {
            if (relPath.isEmpty()) return emptyList()
            require(!relPath.startsWith("/")) { "Absolute path: $relPath" }
            require('\u0000' !in relPath && '\\' !in relPath) { "NUL or backslash in path: $relPath" }
            return relPath.split('/').onEach {
                require(it.isNotEmpty() && it != "." && it != "..") { "Bad segment '$it' in $relPath" }
            }
        }
    }
}
