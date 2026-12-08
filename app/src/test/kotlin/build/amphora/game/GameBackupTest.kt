package build.amphora.game

import build.amphora.sdk.library.Game
import build.amphora.sdk.library.PeArch
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GameBackupTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun sampleGame(): Game = Game(
        id = "abc123def456",
        title = "Cave Story",
        exePath = "/storage/emulated/0/Games/CaveStory/Doukutsu.exe",
        exeSha256 = "0".repeat(64),
        exeSize = 1024L,
        arch = PeArch.X86,
        detectedAppId = null,
        addedAt = 1_700_000_000_000L,
        prefixId = "abc123def456",
    )

    @Test
    fun roundTripPreservesSavesAndSettings() {
        val userdata = temp.newFolder("userdata")
        val saveFile = File(userdata, "steamuser/Documents/MyGames/Profile.dat").apply {
            parentFile!!.mkdirs()
            writeText("slot1=hero;hp=99")
        }
        val nested = File(userdata, "steamuser/AppData/Roaming/config.ini").apply {
            parentFile!!.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        }
        val settings = mapOf("display.frameRate" to "60", "fex.tso" to "off")

        val zipBytes = ByteArrayOutputStream()
        val exported = GameBackup.exportToZip(sampleGame(), userdata, settings, zipBytes, nowMs = 1_700_000_000_000L)
        assertEquals(2, exported.files)
        assertEquals(saveFile.length() + nested.length(), exported.bytes)
        assertEquals(2, exported.settingsCount)

        // Wipe and restore into the same location.
        assertTrue(userdata.deleteRecursively())
        assertFalse(userdata.exists())

        val restored = GameBackup.importFromZip(ByteArrayInputStream(zipBytes.toByteArray()), userdata)
        assertEquals(2, restored.files)
        assertEquals(settings, restored.settings)
        assertEquals("slot1=hero;hp=99", File(userdata, "steamuser/Documents/MyGames/Profile.dat").readText())
        assertEquals(
            listOf<Byte>(1, 2, 3, 4, 5),
            File(userdata, "steamuser/AppData/Roaming/config.ini").readBytes().toList(),
        )
    }

    @Test
    fun exportSkipsSymlinks() {
        val userdata = temp.newFolder("userdata-links")
        val secret = temp.newFile("outside-secret.txt").apply { writeText("secret") }
        File(userdata, "real.sav").writeText("ok")
        Files.createSymbolicLink(File(userdata, "escape.sav").toPath(), secret.toPath())

        val zipBytes = ByteArrayOutputStream()
        val exported = GameBackup.exportToZip(sampleGame(), userdata, emptyMap(), zipBytes)
        assertEquals(1, exported.files)

        val restoreDir = File(temp.root, "restored-links")
        val imported = GameBackup.importFromZip(ByteArrayInputStream(zipBytes.toByteArray()), restoreDir)
        assertEquals(1, imported.files)
        assertTrue(File(restoreDir, "real.sav").isFile)
        assertFalse(File(restoreDir, "escape.sav").exists())
    }

    @Test
    fun importRejectsZipSlipWithoutDestroyingExistingSaves() {
        val userdata = temp.newFolder("existing-saves")
        File(userdata, "keep.sav").writeText("precious")

        val evilZip = ByteArrayOutputStream()
        ZipOutputStream(evilZip).use { z ->
            z.putNextEntry(ZipEntry("userdata/../../pwned.txt"))
            z.write("bad".toByteArray())
            z.closeEntry()
        }

        val error =
            runCatching {
                GameBackup.importFromZip(ByteArrayInputStream(evilZip.toByteArray()), userdata)
            }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals("precious", File(userdata, "keep.sav").readText())
        assertFalse(File(temp.root, "pwned.txt").exists())
    }

    @Test
    fun importRejectsNonBackupArchive() {
        val userdata = temp.newFolder("existing-saves-2")
        File(userdata, "keep.sav").writeText("still-here")

        val randomZip = ByteArrayOutputStream()
        ZipOutputStream(randomZip).use { z ->
            z.putNextEntry(ZipEntry("readme.txt"))
            z.write("hello".toByteArray())
            z.closeEntry()
        }

        val error =
            runCatching {
                GameBackup.importFromZip(ByteArrayInputStream(randomZip.toByteArray()), userdata)
            }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals("still-here", File(userdata, "keep.sav").readText())
    }

    @Test
    fun suggestArchiveNameSanitizesTitle() {
        assertEquals("cave-story-saves.zip", GameBackup.suggestArchiveName("Cave Story!"))
        assertEquals("game-saves.zip", GameBackup.suggestArchiveName("   ///  "))
    }
}
