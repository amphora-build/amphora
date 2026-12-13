package build.amphora.sdk.internal.engine

import build.amphora.sdk.internal.AmphoraLog
import build.amphora.sdk.internal.io.deleteTree
import build.amphora.sdk.internal.io.measureTree
import build.amphora.sdk.internal.io.readTextOrNull
import build.amphora.sdk.internal.io.writeTextAtomically
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

/** Called only during serialized launch preparation, never by preview or while Wine is running. */
internal object FexCacheManager {
    private const val CACHE = "fex-emu"
    private const val VERSION = ".amphora-fex-version"
    private const val LAST_USED = ".last-used"

    fun prepare(
        gameDir: File,
        version: String,
        quota: Long = minOf(2L shl 30, gameDir.totalSpace / 50),
        now: Long = System.currentTimeMillis(),
    ) {
        val root = requireNotNull(gameDir.parentFile)
        val active = File(gameDir, CACHE)
        require(!Files.isSymbolicLink(gameDir.toPath()) && !Files.isSymbolicLink(active.toPath()))
        val marker = File(active, VERSION)
        val previous = marker.readTextOrNull()
        if (previous != version) {
            if (active.exists()) deleteTree(active)
            writeTextAtomically(marker, version)
        }
        val touch = File(active, LAST_USED)
        if (!touch.exists()) touch.createNewFile()
        if (!Files.isSymbolicLink(touch.toPath())) touch.setLastModified(now)
        if (quota <= 0L) return

        // Only evict the translator subtree, not shader pools or the entire game cache.
        try {
            val entries = root.listFiles().orEmpty()
                .filter { Files.isDirectory(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
                .map { File(it, CACHE) }
                .filter { Files.isDirectory(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
                .associateWith { measureTree(it).bytes }
            var bytes = entries.values.sum()
            if (bytes <= quota) return
            for (dir in entries.keys.sortedBy { File(it, LAST_USED).lastModified() }) {
                if (dir == active) continue
                deleteTree(dir)
                bytes -= entries.getValue(dir)
                if (bytes <= quota * 4 / 5) break
            }
        } catch (e: IOException) {
            AmphoraLog.w("Could not trim FEX cache", e)
        }
    }
}
