package build.amphora.artwork

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LocalGameFingerprintTest {
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("amphora-fp-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `extracts Steam AppID from steam_appid txt and crack ini files`() {
        val dir = File(tempDir, "DysonSphere").apply { mkdirs() }
        val exe = File(dir, "DSPGAME.exe").apply { writeBytes(ByteArray(300)) }
        File(dir, "steam_appid.txt").writeText("1366540\n")

        val fp = LocalGameFingerprint.inspect(exe, dir, "DSPGAME")
        assertEquals(1366540L, fp.steamAppId)

        File(dir, "steam_appid.txt").delete()
        File(dir, "tenoke.ini").writeText("[TENOKE]\nAppId = 367520\n")
        val fp2 = LocalGameFingerprint.inspect(exe, dir, "Hollow Knight")
        assertEquals(367520L, fp2.steamAppId)
    }

    @Test
    fun `reads RPG Maker System json and Game ini titles for generic Game exe`() {
        val dir = File(tempDir, "rpgm-folder").apply { mkdirs() }
        val exe = File(dir, "Game.exe").apply { writeBytes(ByteArray(300)) }
        File(dir, "www/data").mkdirs()
        File(dir, "www/data/System.json").writeText("""{"gameTitle":"Omori","versionId":1}""")

        val fp = LocalGameFingerprint.inspect(exe, dir, "Game")
        assertEquals("Omori", fp.primaryQuery)

        File(dir, "www/data/System.json").delete()
        File(dir, "Game.ini").writeText("[Game]\nTitle=To the Moon\n")
        val fp2 = LocalGameFingerprint.inspect(exe, dir, "Game")
        assertEquals("To the Moon", fp2.primaryQuery)
    }

    @Test
    fun `reads GOG info and filters generic Galgame engine shell names back to folder name`() {
        val dir = File(tempDir, "【柚子社】魔女的夜宴 硬盘版").apply { mkdirs() }
        val exe = File(dir, "SiglusEngine.exe").apply { writeBytes(buildFakePeWithProduct("SiglusEngine")) }

        val fp = LocalGameFingerprint.inspect(exe, dir, "SiglusEngine")
        assertEquals("【柚子社】魔女的夜宴 硬盘版", fp.primaryQuery)
        assertFalse(fp.titleCandidates.any { it.equals("SiglusEngine", ignoreCase = true) })

        val gogDir = File(tempDir, "HollowKnightGog").apply { mkdirs() }
        val gogExe = File(gogDir, "Game.exe").apply { writeBytes(ByteArray(300)) }
        File(gogDir, "goggame-1308320804.info").writeText("""{"name":"Hollow Knight","gameId":"1308320804"}""")
        val gogFp = LocalGameFingerprint.inspect(gogExe, gogDir, "Game")
        assertEquals("Hollow Knight", gogFp.primaryQuery)
    }

    @Test
    fun `extracts UTF-16LE ProductName from PE version resource`() {
        val dir = File(tempDir, "RandomDir").apply { mkdirs() }
        val exe = File(dir, "Game.exe").apply { writeBytes(buildFakePeWithProduct("STEINS;GATE")) }

        val fp = LocalGameFingerprint.inspect(exe, dir, "Game")
        assertEquals("STEINS;GATE", fp.primaryQuery)
    }

    @Test
    fun `direct ID query parser recognizes Steam AppID, VNDB ID, and Bangumi ID`() {
        assertEquals(1366540L, ArtworkApiClient.parseDirectIdQuery("1366540")?.appId)
        assertEquals(1366540L, ArtworkApiClient.parseDirectIdQuery("steam:1366540")?.appId)
        assertEquals("v2002", ArtworkApiClient.parseDirectIdQuery("V2002")?.vndbId)
        assertEquals("v7771", ArtworkApiClient.parseDirectIdQuery("vndb:v7771")?.vndbId)
        assertEquals(54898L, ArtworkApiClient.parseDirectIdQuery("bgm:54898")?.bgmId)
        assertNull(ArtworkApiClient.parseDirectIdQuery("命运石之门"))
        assertTrue(ArtworkApiClient.parseDirectIdQuery("Hollow Knight") == null)
    }

    private fun buildFakePeWithProduct(productName: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ByteArray(320))
        out.write("ProductName\u0000".toByteArray(Charsets.UTF_16LE))
        out.write(ByteArray(2)) // 4-byte alignment padding
        out.write("$productName\u0000".toByteArray(Charsets.UTF_16LE))
        out.write(ByteArray(64))
        return out.toByteArray()
    }
}
