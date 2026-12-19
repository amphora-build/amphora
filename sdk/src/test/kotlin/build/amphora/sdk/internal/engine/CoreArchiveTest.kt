package build.amphora.sdk.internal.engine

import build.amphora.core.ArchiveDigest
import build.amphora.core.ArchiveException
import build.amphora.core.CancelToken
import build.amphora.core.ExtractLimits
import build.amphora.core.ExtractObserver
import build.amphora.core.ExtractPhase
import build.amphora.core.ExtractProgress
import build.amphora.core.extractArchive
import build.amphora.sdk.internal.engine.TarWriter.Companion.MODE_EXEC
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

/**
 * amphora-core's extractor called through the UniFFI bindings on the JVM,
 * checked against [TarXz], which it is meant to replace (core S1).
 */
class CoreArchiveTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `extracts the same tree as TarXz`() = runTest {
        val archive =
            xz(
                TarWriter()
                    .dir("bin/")
                    .file("bin/wine", "loader", MODE_EXEC)
                    .file("lib/wine/aarch64-windows/ntdll.dll", ByteArray(300_000) { (it % 251).toByte() })
                    .file("share/fonts/msyh.ttc", "font")
                    .end(),
            )
        val kotlin = temp.newFolder("kotlin")
        val expected = TarXz.extract(archive, kotlin, maxFiles = 10, maxBytes = 1L shl 20) {}
        val progress = mutableListOf<ExtractProgress>()
        val rust = File(temp.root, "rust")

        val summary = extract(archive, rust, observer = observer { progress += it })

        assertEquals(expected.files.toULong(), summary.files)
        assertEquals(expected.bytes.toULong(), summary.bytes)
        assertEquals(snapshot(kotlin), snapshot(rust))
        val size = archive.length().toULong()
        assertEquals(ExtractProgress(ExtractPhase.VERIFY, size, size), progress.first())
        assertEquals(ExtractProgress(ExtractPhase.EXTRACT, size, size), progress.last())
    }

    @Test
    fun `maps rejected archives and digest mismatches to typed exceptions`() {
        val escaping = xz(TarWriter().file("../escape", "x").end())
        val rejected = assertThrows(ArchiveException.Rejected::class.java) { extract(escaping, File(temp.root, "a")) }
        assertEquals("../escape", rejected.entry)
        assertFalse(File(temp.root, "a").exists())

        val good = xz(TarWriter().file("a", "x").end())
        assertThrows(ArchiveException.DigestMismatch::class.java) {
            extract(good, File(temp.root, "b"), digest = ArchiveDigest("0".repeat(64), good.length().toULong()))
        }
    }

    @Test
    fun `a cancelled token stops the extraction and removes its output`() {
        val archive = xz(TarWriter().file("a", "x").end())
        val token = CancelToken().apply { cancel() }
        assertThrows(ArchiveException.Cancelled::class.java) { extract(archive, File(temp.root, "c"), cancel = token) }
        assertFalse(File(temp.root, "c").exists())
    }

    private fun extract(
        archive: File,
        dest: File,
        digest: ArchiveDigest = digestOf(archive),
        observer: ExtractObserver = observer {},
        cancel: CancelToken = CancelToken(),
    ) = extractArchive(archive.path, dest.path, digest, ExtractLimits(10u, 1uL shl 20), observer, cancel)

    private fun observer(onProgress: (ExtractProgress) -> Unit) = object : ExtractObserver {
        override fun onProgress(progress: ExtractProgress) = onProgress(progress)
    }

    private fun xz(tar: TarWriter): File {
        val file = temp.newFile()
        XZOutputStream(file.outputStream(), LZMA2Options()).use { it.write(tar.bytes()) }
        return file
    }

    private fun digestOf(file: File): ArchiveDigest {
        val sha = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
        return ArchiveDigest(sha.joinToString("") { "%02x".format(it) }, file.length().toULong())
    }

    /**
     * Relative path to content and owner permissions of every file, directories
     * included. Group and other bits of [TarXz] output follow the process umask
     * (077 on Android); amphora-core sets owner-only modes explicitly.
     */
    private fun snapshot(root: File): Map<String, String> = root.walkTopDown().filter { it != root }.associate { f ->
        val perms = Files.getPosixFilePermissions(f.toPath()).filter { it.name.startsWith("OWNER") }.sorted()
        f.relativeTo(root).path to if (f.isDirectory) "dir" else "${f.readBytes().contentHashCode()} $perms"
    }.also { assertTrue(it.isNotEmpty()) }
}
