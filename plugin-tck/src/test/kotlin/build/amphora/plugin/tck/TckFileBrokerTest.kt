package build.amphora.plugin.tck

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test

class TckFileBrokerTest {
    private val tmp: File = Files.createTempDirectory("tck").toFile().canonicalFile
    private val root = File(tmp, "game")
    private val broker = TckFileBroker(root, PLUGIN_UID).apply { callingUid = { PLUGIN_UID } }

    @After
    fun tearDown() {
        tmp.deleteRecursively()
    }

    @Test
    fun `malformed paths are rejected`() {
        listOf("/etc/passwd", "..", "a/../../b", "./a", "a//b", "a/", "a\u0000b", "a\\b", "a/./b").forEach { path ->
            assertThrows(path, IllegalArgumentException::class.java) { broker.resolve(path) }
            assertThrows(path, IllegalArgumentException::class.java) { broker.stat(path) }
        }
        assertThrows(IllegalArgumentException::class.java) { broker.delete("", true) }
        assertThrows(IllegalArgumentException::class.java) { broker.rename("", "x") }
        assertTrue(root.exists())
    }

    @Test
    fun `symlinks out of the root are refused`() {
        val outside = File(tmp, "outside").apply { mkdirs() }
        File(outside, "secret").writeText("x")
        Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())
        assertThrows(SecurityException::class.java) { broker.resolve("link") }
        assertThrows(SecurityException::class.java) { broker.stat("link/secret") }
        assertThrows(SecurityException::class.java) { broker.delete("link", true) }
        assertTrue(File(outside, "secret").exists())
    }

    @Test
    fun `lookups ignore case and keep the first spelling`() {
        File(root, "Data").mkdirs()
        File(root, "Data/alpha.txt").writeText("alpha")
        assertEquals(File(root, "Data/beta.txt").path, broker.resolve("data/beta.txt").path)
        assertEquals("Data/alpha.txt", broker.stat("DATA/ALPHA.TXT")!!.relPath)
        assertEquals(5L, broker.stat("data/Alpha.txt")!!.sizeBytes)
        assertNull(broker.stat("data/missing.txt"))
        assertTrue(broker.stat("")!!.isDir)
    }

    @Test
    fun `rename creates parents and matches the existing spelling`() {
        File(root, "Bin").mkdirs()
        File(root, "game.part").writeText("mz")
        assertTrue(broker.rename("game.part", "bin/Sub/game.exe"))
        assertEquals("Bin/Sub/game.exe", broker.stat("BIN/sub/GAME.EXE")!!.relPath)
        assertFalse(broker.rename("game.part", "again.exe"))
    }

    @Test
    fun `delete and paged list`() {
        File(root, "d/e").mkdirs()
        (1..5).forEach { File(root, "f$it").writeText("$it") }
        val first = broker.list("", null, 4)
        assertEquals(listOf("d", "f1", "f2", "f3"), first.entries.map { it.relPath })
        val second = broker.list("", first.nextPageToken, 4)
        assertEquals(listOf("f4", "f5"), second.entries.map { it.relPath })
        assertNull(second.nextPageToken)
        assertThrows(IllegalArgumentException::class.java) { broker.list("", null, 0) }
        assertThrows(IllegalArgumentException::class.java) { broker.list("f1", null, 10) }
        assertFalse(broker.delete("d", recursive = false))
        assertTrue(broker.delete("D", recursive = true))
        assertFalse(File(root, "d").exists())
    }

    @Test
    fun `other uids and revoked brokers are refused`() {
        broker.callingUid = { PLUGIN_UID + 1 }
        assertThrows(SecurityException::class.java) { broker.stat("") }
        assertThrows(SecurityException::class.java) { broker.allocatableBytes() }
        broker.callingUid = { PLUGIN_UID }
        assertTrue(broker.allocatableBytes() > 0)
        broker.revoke()
        assertThrows(SecurityException::class.java) { broker.stat("") }
        assertThrows(SecurityException::class.java) { broker.list("", null, 1) }
    }

    @Test
    fun `case collisions are reported`() {
        File(root, "Data").mkdirs()
        assumeFalse("case-insensitive file system", File(root, "data").exists())
        File(root, "data").mkdirs()
        assertEquals(1, broker.caseCollisions().size)
    }

    private companion object {
        const val PLUGIN_UID = 10_321
    }
}
