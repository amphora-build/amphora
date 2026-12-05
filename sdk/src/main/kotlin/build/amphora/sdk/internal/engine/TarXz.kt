package build.amphora.sdk.internal.engine

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.tukaani.xz.XZInputStream

/** Extraction of checksum-verified `.tar.xz` archives: the runtime and on-demand add-ons. */
internal object TarXz {
    /** Regular files [extract] wrote that counted against its limits, and their bytes. */
    data class Totals(val files: Int, val bytes: Long)

    /**
     * Extracts a checksum-verified `.tar.xz` into [into]: directories and regular
     * files only ([TarReader]); files are read-only and keep their execute bit.
     *
     * [mapPath] says where an entry goes under [into]; null skips a directory
     * entry (a stripped top-level directory), and it may throw to reject one.
     * Files for which [counts] is true count against [maxFiles] / [maxBytes]: an
     * archive that keeps going past what the recipe says is not the one it pins.
     * [onProgress] gets compressed bytes consumed.
     */
    suspend fun extract(
        archive: File,
        into: File,
        maxFiles: Int,
        maxBytes: Long,
        gnuLongNames: Boolean = false,
        mapPath: (path: String, type: TarEntryType) -> String? = { path, _ -> path },
        counts: (path: String) -> Boolean = { true },
        onProgress: (Long) -> Unit,
    ): Totals {
        val context = currentCoroutineContext()
        var files = 0
        var bytes = 0L
        val buffer = ByteArray(256 * 1024)
        CountingInputStream(BufferedInputStream(FileInputStream(archive), 1 shl 20), onProgress).use { raw ->
            XZInputStream(raw).use { xz ->
                val tar = TarReader(xz, gnuLongNames)
                while (true) {
                    context.ensureActive()
                    val entry = tar.next() ?: break
                    val path = mapPath(entry.path, entry.type) ?: continue
                    val dest = File(into, path)
                    when (entry.type) {
                        TarEntryType.Directory -> if (!dest.isDirectory &&
                            !dest.mkdirs()
                        ) {
                            throw IOException("cannot create ${entry.path}")
                        }
                        TarEntryType.File -> {
                            if (counts(path)) {
                                files++
                                bytes += entry.size
                                if (files > maxFiles ||
                                    bytes > maxBytes
                                ) {
                                    throw RuntimeMismatchException("archive is larger than the recipe says")
                                }
                            }
                            dest.parentFile?.let {
                                if (!it.isDirectory &&
                                    !it.mkdirs()
                                ) {
                                    throw IOException("cannot create $it")
                                }
                            }
                            FileOutputStream(dest).use { out ->
                                while (true) {
                                    val n = tar.data.read(buffer)
                                    if (n < 0) break
                                    out.write(buffer, 0, n)
                                }
                            }
                            // Installed files are read-only; Wine never writes into its own tree.
                            if (entry.executable) dest.setExecutable(true, true)
                            dest.setWritable(false, false)
                        }
                    }
                }
            }
        }
        return Totals(files, bytes)
    }
}

private class CountingInputStream(input: InputStream, private val onProgress: (Long) -> Unit) :
    FilterInputStream(input) {
    private var count = 0L

    override fun read(): Int = super.read().also { if (it >= 0) report(1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also {
        if (it >
            0
        ) {
            report(it.toLong())
        }
    }

    private fun report(n: Long) {
        count += n
        onProgress(count)
    }
}
