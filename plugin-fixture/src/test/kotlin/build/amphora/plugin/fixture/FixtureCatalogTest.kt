package build.amphora.plugin.fixture

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FixtureCatalogTest {
    private val games = FixtureCatalog.builtIn

    @Test
    fun `pages of two cover the catalog and end with a null token`() {
        val first = FixtureCatalog.page(games, null, 2)
        assertEquals(listOf("case-demo", "slow-demo"), first.games.map { it.sourceGameId })
        assertEquals("2", first.nextPageToken)
        val second = FixtureCatalog.page(games, first.nextPageToken, 2)
        assertEquals(listOf("anticheat-demo"), second.games.map { it.sourceGameId })
        assertNull(second.nextPageToken)
        val all = FixtureCatalog.page(games, null, 100)
        assertEquals(3, all.games.size)
        assertNull(all.nextPageToken)
    }

    @Test
    fun `bad page tokens are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { FixtureCatalog.page(games, "x", 2) }
        assertThrows(IllegalArgumentException::class.java) { FixtureCatalog.page(games, "99", 2) }
        assertThrows(IllegalArgumentException::class.java) { FixtureCatalog.page(games, "-1", 2) }
    }

    @Test
    fun `list entries are light and details carry the variant`() {
        val summaries = FixtureCatalog.page(games, null, 100).games
        assertTrue(summaries.all { it.variants.isEmpty() })
        games.filter { it.unsupportedReason == null }.forEach { game ->
            val variant = game.detail().variants.single()
            assertEquals(FixtureGame.VARIANT_ID, variant.id)
            assertEquals(game.buildToken, variant.buildToken)
            assertTrue(variant.isDefault)
            assertEquals(480L, game.detail().steamAppId)
        }
        val unsupported = games.single { it.unsupportedReason != null }.detail()
        assertTrue(unsupported.variants.isEmpty())
        assertEquals(2, games.count { it.unsupportedReason == null })
    }

    @Test
    fun `case demo spans both spellings of its data directory`() {
        val paths = games.first().files.map { it.first }
        assertTrue("Data/alpha.txt" in paths && "data/beta.txt" in paths && "bin/demo.exe" in paths)
    }

    @Test
    fun `http index lines resolve against the base url`() {
        val index = listOf(
            "# comment",
            "",
            "game1\tGame One\tzips/one.zip\tGame.exe\tv1\t1234",
            "game2\tTwo\ttwo.zip\tbin/Two.exe\tv2",
        ).joinToString("\n")
        val parsed = FixtureCatalog.parseIndex(index, "http://192.168.1.2:8000/games/")
        assertEquals(listOf("game1", "game2"), parsed.map { it.id })
        assertEquals("http://192.168.1.2:8000/games/zips/one.zip", parsed[0].zipUrl)
        assertEquals(1234L, parsed[0].sizeBytes)
        assertEquals("bin/Two.exe", parsed[1].exe)
        assertEquals("v2", parsed[1].detail().variants.single().buildToken)
        assertThrows(IllegalArgumentException::class.java) { FixtureCatalog.parseIndex("only\ttwo", "http://h/") }
    }

    @Test
    fun `pe stub is an x64 PE with its entry point inside the text section`() {
        val pe = ByteBuffer.wrap(peStub()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x5A4D, pe.getShort(0).toInt())
        val peOffset = pe.getInt(0x3C)
        assertEquals(0x00004550, pe.getInt(peOffset))
        assertEquals(0x8664, pe.getShort(peOffset + 4).toInt() and 0xFFFF)
        assertEquals(0x20B, pe.getShort(peOffset + 24).toInt())
        assertEquals(0x1000, pe.getInt(peOffset + 24 + 16))
        assertArrayEquals(byteArrayOf(0x31, 0xC0.toByte(), 0xC3.toByte()), peStub().copyOfRange(0x200, 0x203))
    }

    @Test
    fun `png chunks carry valid crcs and end with IEND`() {
        val bytes = png(0x11223344, paddingBytes = 1000)
        val b = ByteBuffer.wrap(bytes)
        b.position(8)
        val types = mutableListOf<String>()
        while (b.hasRemaining()) {
            val length = b.int
            val typeAndData = ByteArray(4 + length).also(b::get)
            assertEquals(CRC32().apply { update(typeAndData) }.value.toInt(), b.int)
            types += String(typeAndData, 0, 4)
        }
        assertEquals(listOf("IHDR", "amPh", "IDAT", "IEND"), types)
    }
}
