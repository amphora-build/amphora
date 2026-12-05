package build.amphora.plugin.host.internal

import android.os.Binder
import android.os.ParcelFileDescriptor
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

/**
 * The host's side of `IFileBroker` for one install: a capability on [rootDir] (the game directory)
 * handed to the plugin whose UID is [pluginUid] (17 §5.1).
 *
 * Every call first fails with [SecurityException] once [revoke]d or when the Binder caller is not
 * the plugin; paths go through [SandboxPath] (no escapes, case-insensitive and case-preserving).
 * I/O failures cross Binder as [IllegalStateException], malformed requests as [IllegalArgumentException].
 */
internal class HostFileBroker(
    rootDir: File,
    private val pluginUid: Int,
    private val callingUid: () -> Int = Binder::getCallingUid,
    private val opener: (File, Int) -> ParcelFileDescriptor = ParcelFileDescriptor::open,
    private val allocatable: (File) -> Long = File::getUsableSpace,
) : IFileBroker.Stub() {
    private val sandbox = SandboxPath(rootDir)

    @Volatile
    var revoked: Boolean = false
        private set

    /** Cuts the plugin off: every later call throws [SecurityException]. */
    fun revoke() {
        revoked = true
    }

    override fun open(relPath: String, mode: Int): ParcelFileDescriptor = guarded {
        require(mode and ALLOWED_MODES.inv() == 0) { "Unsupported mode bits 0x${Integer.toHexString(mode)}" }
        val segments = sandbox.parse(relPath)
        val file =
            if (mode and ParcelFileDescriptor.MODE_CREATE != 0) {
                sandbox.resolveForCreate(segments)
            } else {
                sandbox.resolveExisting(segments) ?: throw FileNotFoundException("No such file: $relPath")
            }
        require(!file.isDirectory) { "Is a directory: $relPath" }
        opener(file, mode)
    }

    override fun rename(fromRel: String, toRel: String): Boolean = guarded {
        val fromSegments = sandbox.parse(fromRel)
        val toSegments = sandbox.parse(toRel)
        val from = sandbox.resolveExisting(fromSegments) ?: return@guarded false
        var to = sandbox.resolveForCreate(toSegments)
        // A case-only rename resolves the target to the source itself: rename to the new spelling.
        if (exists(to) && Files.isSameFile(from.toPath(), to.toPath())) to = File(to.parentFile, toSegments.last())
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
            true
        } catch (_: IOException) {
            false
        }
    }

    override fun delete(relPath: String, recursive: Boolean): Boolean = guarded {
        val file = sandbox.resolveExisting(sandbox.parse(relPath)) ?: return@guarded false
        val path = file.toPath()
        val link = Files.isSymbolicLink(path)
        if (!link && file.canonicalFile == sandbox.root) throw SecurityException("Cannot delete the game root")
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
        sandbox.resolveExisting(sandbox.parse(relPath, allowRoot = true))?.let(::statOf)
    }

    override fun list(relPath: String, pageToken: String?, pageSize: Int): FileListPage = guarded {
        require(pageSize >= 1) { "pageSize must be >= 1, was $pageSize" }
        val dir = sandbox.resolveExisting(sandbox.parse(relPath, allowRoot = true))
            ?: throw FileNotFoundException("No such directory: $relPath")
        require(dir.isDirectory) { "Not a directory: $relPath" }
        val limit = pageSize.coerceAtMost(PluginContract.MAX_PAGE_SIZE)
        val budget = PluginContract.MAX_PAGE_BYTES - ParcelSize.PAGE_OVERHEAD
        // The token is the last name returned: stable while the directory changes between pages.
        val names = dir.list().orEmpty().sorted().filter { pageToken == null || it > pageToken }
        val entries = ArrayList<FileStat>(minOf(limit, names.size))
        var bytes = 0
        for (name in names) {
            if (entries.size == limit) break
            val stat = statOf(File(dir, name))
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

    override fun allocatableBytes(): Long = guarded { allocatable(sandbox.root) }

    private fun statOf(file: File): FileStat = FileStat().apply {
        relPath = sandbox.relative(file)
        isDir = file.isDirectory
        sizeBytes = if (isDir) 0 else file.length()
        mtimeMs = file.lastModified()
    }

    private inline fun <T> guarded(block: () -> T): T {
        if (revoked) throw SecurityException("FileBroker revoked")
        val uid = callingUid()
        if (uid != pluginUid) throw SecurityException("FileBroker caller uid $uid is not the plugin")
        return try {
            block()
        } catch (e: IOException) {
            // Binder only carries a few runtime exception types.
            throw IllegalStateException(e.message ?: e.javaClass.simpleName, e)
        }
    }

    private companion object {
        const val ALLOWED_MODES =
            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or
                ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_APPEND
    }
}
