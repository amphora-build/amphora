package build.amphora.plugin.host

import android.os.ParcelFileDescriptor
import build.amphora.plugin.CloudSaveRoots
import build.amphora.plugin.host.internal.CloudConflictBackup
import build.amphora.plugin.host.internal.CloudSaveFileBroker
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CloudSaveFileBrokerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun newBroker(
        userdata: File = File(tmp.root, "userdata").apply { mkdirs() },
        gameDir: File = File(tmp.root, "game").apply { mkdirs() },
        runtimeDir: File = File(tmp.root, "runtime").apply { mkdirs() },
        backup: CloudConflictBackup? = null,
        uid: Int = 10001,
        callerUid: () -> Int = { uid },
    ): Pair<CloudSaveFileBroker, MutableList<Pair<File, Int>>> {
        val opened = mutableListOf<Pair<File, Int>>()
        val broker =
            CloudSaveFileBroker(
                roots = CloudSaveFileBroker.buildRoots(userdata, gameDir, runtimeDir),
                pluginUid = uid,
                callingUid = callerUid,
                opener = { f, mode ->
                    if (mode and ParcelFileDescriptor.MODE_CREATE != 0 && !f.exists()) {
                        f.writeText("")
                    }
                    opened += f to mode
                    ParcelFileDescriptor(null)
                },
                backup = backup,
            )
        return broker to opened
    }

    @Test
    fun `maps all 8 virtual roots and resolves case-insensitively`() {
        val userdata = tmp.newFolder("userdata")
        val gameDir = tmp.newFolder("game")
        val runtimeDir = tmp.newFolder("runtime")
        val (broker, opened) = newBroker(userdata, gameDir, runtimeDir)

        broker.open("appdata_locallow/Studio/Game/Slot1.dsv", WRITE_CREATE)
        val created = opened.single().first
        assertEquals(
            File(userdata, "steamuser/AppData/LocalLow/Studio/Game/Slot1.dsv").canonicalFile,
            created.canonicalFile,
        )
        created.writeText("save-payload")

        // Case-insensitive stat resolves the file under the virtual root on both Linux and macOS.
        val stat = broker.stat("appdata_locallow/studio/game/slot1.dsv")
        assertNotNull(stat)
        assertEquals("appdata_locallow/studio/game/slot1.dsv", stat!!.relPath.lowercase())
        assertEquals(12L, stat.sizeBytes)

        // Root listing lists existing virtual roots only.
        val rootListing = broker.list("", null, 50)
        val rootNames = rootListing.entries.map { it.relPath }
        assertTrue(CloudSaveRoots.APPDATA_LOCALLOW in rootNames)
        assertTrue(CloudSaveRoots.GAME in rootNames)
        assertTrue(CloudSaveRoots.RUNTIME in rootNames)
        assertFalse(CloudSaveRoots.SAVED_GAMES in rootNames)
    }

    @Test
    fun `blocks unknown roots, traversal, symlink escapes, cross-root rename, and root deletion`() {
        val userdata = tmp.newFolder("userdata")
        val gameDir = tmp.newFolder("game")
        val runtimeDir = tmp.newFolder("runtime")
        val outside = tmp.newFile("secret.txt").apply { writeText("secret") }
        val (broker, _) = newBroker(userdata, gameDir, runtimeDir)

        assertThrows(SecurityException::class.java) { broker.stat("unknown_root/a.sav") }
        assertThrows(IllegalArgumentException::class.java) { broker.stat("documents/../secret.txt") }
        assertThrows(IllegalArgumentException::class.java) { broker.open("documents", WRITE_CREATE) }
        assertThrows(SecurityException::class.java) { broker.delete("documents", true) }
        assertThrows(SecurityException::class.java) {
            broker.rename("documents/a.sav", "appdata_local/a.sav")
        }

        val docsDir = File(userdata, "steamuser/Documents").apply { mkdirs() }
        Files.createSymbolicLink(File(docsDir, "escape").toPath(), outside.toPath())
        assertThrows(SecurityException::class.java) { broker.stat("documents/escape") }
    }

    @Test
    fun `blocks modifying or deleting executable files under game root while allowing save files`() {
        val gameDir = tmp.newFolder("game")
        File(gameDir, "game.exe").writeText("MZ")
        File(gameDir, "steam_api64.dll").writeText("MZ")
        File(gameDir, "saves").mkdirs()
        File(gameDir, "saves/slot0.sav").writeText("old")
        val (broker, _) = newBroker(gameDir = gameDir)

        // Reading game.exe is allowed if needed, but write/create/rename/delete are blocked.
        assertNotNull(broker.stat("game/game.exe"))
        assertThrows(SecurityException::class.java) { broker.open("game/game.exe", WRITE_CREATE) }
        assertThrows(SecurityException::class.java) { broker.open("game/Game.EXE", WRITE_CREATE) }
        assertThrows(SecurityException::class.java) { broker.open("game/injected.dll", WRITE_CREATE) }
        assertThrows(SecurityException::class.java) { broker.delete("game/steam_api64.dll", false) }
        assertThrows(SecurityException::class.java) { broker.rename("game/saves/slot0.sav", "game/pwn.bat") }
        assertThrows(SecurityException::class.java) {
            File(gameDir, "bin").mkdirs()
            File(gameDir, "bin/helper.dll").writeText("MZ")
            broker.delete("game/bin", true)
        }

        // Normal save file writes and renames under game/ work cleanly.
        broker.open("game/saves/slot0.sav.part", WRITE_CREATE)
        assertTrue(broker.rename("game/saves/slot0.sav.part", "game/saves/slot0.sav"))
        assertTrue(broker.delete("game/saves/slot0.sav", false))
    }

    @Test
    fun `backs up overwritten and deleted saves and keeps at most 3 snapshots`() {
        val userdata = tmp.newFolder("userdata")
        val backupRoot = File(userdata, ".amphora-cloud-conflict")
        val saveFile = File(userdata, "steamuser/Documents/MyGame/save1.dat").apply {
            parentFile?.mkdirs()
            writeText("original-save-v1")
        }

        var clock = 1_700_000_000_000L
        val backup1 = CloudConflictBackup(backupRoot, clock = { clock })
        val (broker1, _) = newBroker(userdata = userdata, backup = backup1)

        // Creating a brand-new .part file must NOT create a backup snapshot yet.
        broker1.open("documents/MyGame/save1.dat.part", WRITE_CREATE)
        assertNull(backup1.snapshotDir)

        // Renaming .part over existing save1.dat MUST back up original-save-v1 first.
        File(userdata, "steamuser/Documents/MyGame/save1.dat.part").writeText("remote-save-v2")
        assertTrue(broker1.rename("documents/MyGame/save1.dat.part", "documents/MyGame/save1.dat"))
        val snap1 = backup1.snapshotDir
        assertNotNull(snap1)
        assertEquals("original-save-v1", File(snap1, "documents/MyGame/save1.dat").readText())
        assertEquals("remote-save-v2", saveFile.readText())

        // Create 3 more snapshots across later syncs -> total retained snapshots capped at 3.
        for (i in 2..4) {
            clock += 60_000L
            saveFile.writeText("v$i")
            val b = CloudConflictBackup(backupRoot, clock = { clock })
            val (br, _) = newBroker(userdata = userdata, backup = b)
            assertTrue(br.delete("documents/MyGame/save1.dat", false))
            assertNotNull(b.snapshotDir)
        }
        val remaining = backupRoot.listFiles().orEmpty().filter { it.isDirectory }
        assertEquals(3, remaining.size)
    }

    @Test
    fun `revocation and wrong uid reject all operations`() {
        var caller = 10001
        val (broker, _) = newBroker(uid = 10001, callerUid = { caller })
        assertNotNull(broker.stat(""))

        caller = 10002
        assertThrows(SecurityException::class.java) { broker.stat("") }

        caller = 10001
        broker.revoke()
        assertThrows(SecurityException::class.java) { broker.stat("") }
    }
}
