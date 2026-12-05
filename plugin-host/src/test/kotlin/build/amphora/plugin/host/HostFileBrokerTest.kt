package build.amphora.plugin.host

import android.os.ParcelFileDescriptor
import build.amphora.plugin.PluginContract
import build.amphora.plugin.host.internal.HostFileBroker
import build.amphora.plugin.host.internal.ParcelSize
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HostFileBrokerTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var root: File
    private lateinit var outside: File
    private val opener = RecordingOpener()
    private var caller = PLUGIN_UID
    private lateinit var broker: HostFileBroker

    @Before
    fun setUp() {
        root = tmp.newFolder("game")
        outside = tmp.newFolder("outside")
        File(outside, "secret.txt").writeText("secret")
        broker = HostFileBroker(root, PLUGIN_UID, callingUid = { caller }, opener = opener, allocatable = { 42L })
    }

    /** Creates [rel] through the broker and writes [text] into the file it opened. */
    private fun write(rel: String, text: String = rel) {
        broker.open(rel, WRITE_CREATE)
        opener.opened.last().writeText(text)
    }

    @Test
    fun `malformed paths are rejected by every method`() {
        val bad = listOf("../x", "/etc/passwd", "a/../b", "a\\b", "a\u0000b", "", "a//b", "./a", "a/", "..", ".")
        for (path in bad) {
            assertThrows(path, IllegalArgumentException::class.java) { broker.open(path, WRITE_CREATE) }
            assertThrows(path, IllegalArgumentException::class.java) { broker.rename(path, "ok") }
            assertThrows(path, IllegalArgumentException::class.java) { broker.rename("ok", path) }
            assertThrows(path, IllegalArgumentException::class.java) { broker.delete(path, true) }
            if (path.isNotEmpty()) {
                assertThrows(path, IllegalArgumentException::class.java) { broker.stat(path) }
                assertThrows(path, IllegalArgumentException::class.java) { broker.list(path, null, 10) }
            }
        }
        assertTrue(opener.opened.isEmpty())
        assertEquals(
            listOf("outside/secret.txt"),
            tmp.root.walk().filter {
                it.isFile
            }.map { it.relativeTo(tmp.root).path }.toList(),
        )
    }

    @Test
    fun `symlinks escaping the root are refused and never followed`() {
        Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())
        assertThrows(SecurityException::class.java) {
            broker.open("link/secret.txt", ParcelFileDescriptor.MODE_READ_ONLY)
        }
        assertThrows(SecurityException::class.java) { broker.open("link/new.txt", WRITE_CREATE) }
        assertThrows(SecurityException::class.java) { broker.stat("link/secret.txt") }
        assertThrows(SecurityException::class.java) { broker.delete("link/secret.txt", false) }
        assertThrows(SecurityException::class.java) { broker.rename("link/secret.txt", "stolen.txt") }
        assertThrows(SecurityException::class.java) { broker.list("link", null, 10) }
        assertFalse(File(outside, "new.txt").exists())

        // A tree holding an escaping link is deleted without touching the link's target.
        File(root, "dir").mkdir()
        Files.createSymbolicLink(File(root, "dir/out").toPath(), outside.toPath())
        assertTrue(broker.delete("dir", true))
        assertFalse(File(root, "dir").exists())
        assertEquals("secret", File(outside, "secret.txt").readText())
    }

    @Test
    fun `symlinks inside the root are allowed`() {
        write("real/a.txt", "alpha")
        Files.createSymbolicLink(File(root, "alias").toPath(), File(root, "real").toPath())
        assertEquals(5L, broker.stat("alias/a.txt")?.sizeBytes)
    }

    @Test
    fun `matching is case-insensitive and creation keeps the first spelling`() {
        write("Data/Alpha.txt", "alpha")
        write("data/beta.txt", "beta")
        assertEquals(listOf("Data"), root.list()!!.toList())
        assertEquals(listOf("Alpha.txt", "beta.txt"), File(root, "Data").list()!!.sorted())

        val stat = broker.stat("DATA/alpha.txt")!!
        assertEquals(5L, stat.sizeBytes)
        assertFalse(stat.isDir)

        assertTrue(broker.rename("data/alpha.txt", "DATA/gamma.txt"))
        assertEquals(listOf("beta.txt", "gamma.txt"), File(root, "Data").list()!!.sorted())
        assertEquals("alpha", File(root, "Data/gamma.txt").readText())

        // Reopening an existing file in another case reuses it instead of creating a twin.
        broker.open("DATA/BETA.TXT", ParcelFileDescriptor.MODE_READ_ONLY)
        assertEquals("beta", opener.opened.last().readText())
        write("DATA/Beta.TXT", "beta2")
        assertEquals(listOf("beta.txt", "gamma.txt"), File(root, "Data").list()!!.sorted())

        // A case-only rename takes the new spelling.
        assertTrue(broker.rename("data/beta.txt", "Data/BETA.txt"))
        assertEquals(listOf("BETA.txt", "gamma.txt"), File(root, "Data").list()!!.sorted())
    }

    @Test
    fun `open with MODE_CREATE and rename imply mkdir -p`() {
        write("a/b/c/d.bin")
        assertTrue(File(root, "a/b/c/d.bin").isFile)

        write("x.part", "payload")
        assertTrue(broker.rename("x.part", "new/dir/x.bin"))
        assertEquals("payload", File(root, "new/dir/x.bin").readText())
        assertFalse(File(root, "x.part").exists())

        // Without MODE_CREATE nothing is created.
        assertThrows(IllegalStateException::class.java) {
            broker.open("missing/file.bin", ParcelFileDescriptor.MODE_READ_ONLY)
        }
        assertFalse(File(root, "missing").exists())
        assertFalse(broker.rename("missing.bin", "elsewhere.bin"))
        assertThrows(IllegalArgumentException::class.java) { broker.open("a/b", ParcelFileDescriptor.MODE_READ_ONLY) }
    }

    @Test
    fun `delete honours recursive and never deletes the root`() {
        write("dir/sub/f.txt")
        write("file.txt")
        assertFalse(broker.delete("dir", false))
        assertTrue(File(root, "dir/sub/f.txt").exists())
        assertTrue(broker.delete("DIR", true))
        assertFalse(File(root, "dir").exists())
        assertTrue(broker.delete("file.txt", false))
        assertFalse(broker.delete("file.txt", false))
        assertThrows(IllegalArgumentException::class.java) { broker.delete("", true) }
        assertTrue(root.isDirectory)
    }

    @Test
    fun `stat and allocatableBytes`() {
        val rootStat = broker.stat("")!!
        assertTrue(rootStat.isDir)
        assertEquals("", rootStat.relPath)
        assertNull(broker.stat("nope"))
        assertEquals(42L, broker.allocatableBytes())
        assertThrows(IllegalArgumentException::class.java) { broker.open("f", 0x00000001 or WRITE_CREATE) }
    }

    @Test
    fun `calls from another uid are rejected`() {
        write("f.txt")
        caller = OTHER_UID
        assertThrows(SecurityException::class.java) { broker.open("f.txt", ParcelFileDescriptor.MODE_READ_ONLY) }
        assertThrows(SecurityException::class.java) { broker.rename("f.txt", "g.txt") }
        assertThrows(SecurityException::class.java) { broker.delete("f.txt", false) }
        assertThrows(SecurityException::class.java) { broker.stat("f.txt") }
        assertThrows(SecurityException::class.java) { broker.list("", null, 10) }
        assertThrows(SecurityException::class.java) { broker.allocatableBytes() }
        assertTrue(File(root, "f.txt").exists())
    }

    @Test
    fun `revoke cuts off every method at once`() {
        write("f.txt")
        broker.revoke()
        assertTrue(broker.revoked)
        val revoked = listOf(
            { broker.open("f.txt", ParcelFileDescriptor.MODE_READ_ONLY) },
            { broker.open("g.txt", WRITE_CREATE) },
            { broker.rename("f.txt", "g.txt") },
            { broker.delete("f.txt", false) },
            { broker.stat("f.txt") },
            { broker.list("", null, 10) },
            { broker.allocatableBytes() },
        )
        for (call in revoked) {
            val e = assertThrows(SecurityException::class.java) { call() }
            assertEquals("FileBroker revoked", e.message)
        }
        assertTrue(File(root, "f.txt").exists())
        assertFalse(File(root, "g.txt").exists())
    }

    @Test
    fun `list pages respect pageSize and follow tokens`() {
        File(root, "d").mkdir()
        repeat(250) { File(root, "d/f%03d".format(it)).createNewFile() }
        val pages = collectPages("d", pageSize = 100)
        assertEquals(listOf(100, 100, 50), pages.map { it.size })
        assertEquals((0 until 250).map { "d/f%03d".format(it) }, pages.flatten())

        // pageSize above the cap is clamped; below 1 is an error.
        assertEquals(PluginContract.MAX_PAGE_SIZE, broker.list("d", null, 1000).entries.size)
        assertThrows(IllegalArgumentException::class.java) { broker.list("d", null, 0) }
        assertThrows(IllegalStateException::class.java) { broker.list("nope", null, 10) }
    }

    @Test
    fun `list pages stay within the 64 KB budget`() {
        val dirRel = "a".repeat(200) + "/" + "b".repeat(200)
        val dir = File(root, dirRel).apply { mkdirs() }
        val names = (0 until 120).map { "%03d".format(it) + "n".repeat(197) }
        names.forEach { File(dir, it).createNewFile() }

        val all = mutableListOf<String>()
        var token: String? = null
        var pages = 0
        do {
            val page = broker.list(dirRel, token, PluginContract.MAX_PAGE_SIZE)
            val entries = page.entries
            assertTrue(entries.size < PluginContract.MAX_PAGE_SIZE)
            assertTrue(entries.sumOf(ParcelSize::fileStat) <= PluginContract.MAX_PAGE_BYTES - ParcelSize.PAGE_OVERHEAD)
            all += entries.map { it.relPath }
            token = page.nextPageToken
            pages++
        } while (token != null)
        assertTrue(pages >= 3)
        assertEquals(names.map { "$dirRel/$it" }, all)
    }

    private fun collectPages(rel: String, pageSize: Int): List<List<String>> {
        val pages = mutableListOf<List<String>>()
        var token: String? = null
        do {
            val page = broker.list(rel, token, pageSize)
            pages += page.entries.map { it.relPath }
            token = page.nextPageToken
        } while (token != null)
        return pages
    }
}
