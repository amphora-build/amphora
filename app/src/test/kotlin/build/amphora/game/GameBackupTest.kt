package build.amphora.game

import build.amphora.sdk.container.PrefixRegistrySnapshot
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
import org.junit.Assert.assertThrows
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
    fun rejectsTruncationAndIncompleteManifestsBeforeSwap() {
        val userdata = temp.newFolder("original")
        val save = File(userdata, "keep.sav").apply { writeText("keep") }
        fun archive(manifest: String, withFile: Boolean = true): ByteArray {
            val bytes = ByteArrayOutputStream()
            ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(manifest.encodeToByteArray())
                zip.closeEntry()
                if (withFile) {
                    zip.putNextEntry(ZipEntry("userdata/save"))
                    zip.write("ok".encodeToByteArray())
                    zip.closeEntry()
                }
            }
            return bytes.toByteArray()
        }
        val legacy = archive("""{"format":1}""")
        val manifestOnly = archive("""{"format":1}""", false)
        for (broken in listOf(
            legacy.copyOf(legacy.size - 22),
            manifestOnly.copyOf(manifestOnly.size - 22),
            manifestOnly,
            archive("""{"format":1,"fileCount":2,"totalBytes":2}"""),
            archive("""{"format":1,"fileCount":1,"totalBytes":3}"""),
            archive("""{"format":2,"fileCount":1,"totalBytes":2,"filesSha256":"wrong"}"""),
        )) {
            assertThrows(IOException::class.java) {
                GameBackup.importFromZip(broken.inputStream(), userdata) { error("must not reach swap") }
            }
            assertEquals("keep", save.readText())
            assertEquals(listOf("original"), temp.root.list()!!.toList())
        }
        GameBackup.importFromZip(legacy.inputStream(), userdata)
        assertEquals("ok", File(userdata, "save").readText())
    }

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

        val restoreDir = temp.newFolder("restored-links")
        val outside = temp.newFolder("outside")
        val keep = File(outside, "keep").apply { writeText("original") }
        Files.createSymbolicLink(File(restoreDir, "linked").toPath(), outside.toPath())
        val imported = GameBackup.importFromZip(ByteArrayInputStream(zipBytes.toByteArray()), restoreDir)
        assertEquals("original", keep.readText())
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

    @Test
    fun importRejectsOversizedArchiveWithoutDestroyingExistingSaves() {
        val userdata = temp.newFolder("existing-saves-size")
        File(userdata, "keep.sav").writeText("intact")

        val bigZip = ByteArrayOutputStream()
        ZipOutputStream(bigZip).use { z ->
            z.putNextEntry(ZipEntry("userdata/huge.bin"))
            z.write(ByteArray(2048) { 7 })
            z.closeEntry()
        }

        val error =
            runCatching {
                GameBackup.importFromZip(
                    ByteArrayInputStream(bigZip.toByteArray()),
                    userdata,
                    maxRestoreBytes = 1024L,
                )
            }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals("intact", File(userdata, "keep.sav").readText())
    }

    @Test
    fun importRejectsNonPositiveAndFutureManifestFormatVersions() {
        val userdata = temp.newFolder("existing-saves-fmt")
        File(userdata, "keep.sav").writeText("safe")

        for (badFormat in listOf(0, -1, GameBackupManifest.FORMAT + 1)) {
            val zipBytes = ByteArrayOutputStream()
            ZipOutputStream(zipBytes).use { z ->
                z.putNextEntry(ZipEntry("manifest.json"))
                z.write("""{"format":$badFormat}""".toByteArray())
                z.closeEntry()
                z.putNextEntry(ZipEntry("userdata/a.sav"))
                z.write("x".toByteArray())
                z.closeEntry()
            }
            val error =
                runCatching {
                    GameBackup.importFromZip(ByteArrayInputStream(zipBytes.toByteArray()), userdata)
                }.exceptionOrNull()
            assertTrue("format $badFormat must fail", error is IOException)
        }
        assertEquals("safe", File(userdata, "keep.sav").readText())
    }

    @Test
    fun importAbortsBeforeSwapWhenSessionBecomesBusy() {
        val userdata = temp.newFolder("existing-saves-busy")
        File(userdata, "keep.sav").writeText("untouched")

        val zipBytes = ByteArrayOutputStream()
        ZipOutputStream(zipBytes).use { z ->
            z.putNextEntry(ZipEntry("manifest.json"))
            z.write("""{"format":1}""".encodeToByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry("userdata/new.sav"))
            z.write("incoming".toByteArray())
            z.closeEntry()
        }

        val error =
            runCatching {
                GameBackup.importFromZip(
                    ByteArrayInputStream(zipBytes.toByteArray()),
                    userdata,
                    beforeSwap = { throw IOException("session active") },
                )
            }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals("session active", error?.message)
        assertEquals("untouched", File(userdata, "keep.sav").readText())
        assertFalse(File(userdata, "new.sav").exists())
    }

    @Test
    fun exportSkipsCloudConflictDirAndSweepRemovesStaleStagingEntries() {
        val userdataRoot = temp.newFolder("userdata-root")
        val userdata = File(userdataRoot, "p1").apply { mkdirs() }
        File(userdata, "save.dat").writeText("good")
        val conflictDir = File(userdata, ".amphora-cloud-conflict").apply { mkdirs() }
        File(conflictDir, "conflict.dat").writeText("skip-me")

        val game =
            Game(
                id = "g1",
                title = "Sample",
                exePath = "/games/sample.exe",
                exeSha256 = "00".repeat(32),
                exeSize = 1L,
                arch = build.amphora.sdk.library.PeArch.X64,
                addedAt = 0L,
            )
        val out = ByteArrayOutputStream()
        val exported = GameBackup.exportToZip(game, userdata, emptyMap(), out)
        assertEquals(1, exported.files)

        val staleRestore = File(userdataRoot, ".p1.restore-123").apply {
            mkdirs()
            File(this, "partial").writeText("x")
        }
        val stalePrev = File(userdataRoot, ".p1.prev-123").apply { mkdirs() }
        val staleArchive = File(userdataRoot, ".p1.archive-123.zip").apply { writeText("z") }
        GameBackup.sweepStaging(userdataRoot)
        assertFalse(staleRestore.exists())
        assertFalse(stalePrev.exists())
        assertFalse(staleArchive.exists())
        assertTrue(File(userdata, "save.dat").isFile)
    }

    @Test
    fun roundTripPreservesRegistrySnapshotAndRejectsTamperedRegistry() {
        val userdata = temp.newFolder("userdata-reg")
        File(userdata, "slot1.sav").writeText("save-body")
        val regSnapshot = PrefixRegistrySnapshot(
            userReg = "WINE REGISTRY Version 2\n\n[Software\\\\Unity\\\\MyGame] 1700000000\n\"Score\"=dword:0000002a\n",
        )

        val zipBytes = ByteArrayOutputStream()
        val exported =
            GameBackup.exportToZip(
                sampleGame(),
                userdata,
                mapOf("display.frameRate" to "60"),
                zipBytes,
                nowMs = 1_700_000_000_000L,
                registry = regSnapshot,
            )
        assertEquals(1, exported.files)
        assertTrue(exported.hasRegistry)

        val restoreDir = temp.newFolder("restored-reg")
        val restored = GameBackup.importFromZip(ByteArrayInputStream(zipBytes.toByteArray()), restoreDir)
        assertEquals(1, restored.files)
        assertEquals(regSnapshot.userReg, restored.registry.userReg)
        assertEquals(null, restored.registry.systemReg)

        // Registry-only backup (e.g. Unity PlayerPrefs game with 0 userdata files) succeeds without wiping existing userdata.
        val emptyUserdata = temp.newFolder("empty-userdata")
        val regOnlyZip = ByteArrayOutputStream()
        val regOnlyExported = GameBackup.exportToZip(
            sampleGame(),
            emptyUserdata,
            emptyMap(),
            regOnlyZip,
            registry = regSnapshot,
        )
        assertEquals(0, regOnlyExported.files)
        assertTrue(regOnlyExported.hasRegistry)

        val existingUserdata = temp.newFolder("existing-reg-only")
        File(existingUserdata, "keep.txt").writeText("keep")
        val regOnlyRestored = GameBackup.importFromZip(ByteArrayInputStream(regOnlyZip.toByteArray()), existingUserdata)
        assertEquals(0, regOnlyRestored.files)
        assertEquals(regSnapshot.userReg, regOnlyRestored.registry.userReg)
        assertEquals("keep", File(existingUserdata, "keep.txt").readText())

        // Tampered registrySha256 is rejected before touching target.
        val tamperedZip = ByteArrayOutputStream()
        ZipOutputStream(tamperedZip).use { z ->
            z.putNextEntry(ZipEntry("registry/user.reg"))
            z.write(regSnapshot.userReg!!.encodeToByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry("manifest.json"))
            val manifestJson =
                """{"format":2,"fileCount":0,"totalBytes":0,""" +
                    """"filesSha256":"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",""" +
                    """"registrySha256":"deadbeef"}"""
            z.write(manifestJson.encodeToByteArray())
            z.closeEntry()
        }
        assertThrows(IOException::class.java) {
            GameBackup.importFromZip(ByteArrayInputStream(tamperedZip.toByteArray()), existingUserdata)
        }
    }

    @Test
    fun goldenFixtureV2MatchesCrossPlatformRustDigests() {
        val userdata = temp.newFolder("userdata-golden")
        File(userdata, "steamuser/AppData/Local/Studio/Game/config.ini").apply {
            parentFile!!.mkdirs()
            writeBytes("fps=60\nlang=zh_CN\n".encodeToByteArray())
        }
        File(userdata, "steamuser/Documents/My Games/Save/slot01.bin").apply {
            parentFile!!.mkdirs()
            writeBytes(
                byteArrayOf(0, 1, 2) + "amphora-golden-v2".encodeToByteArray() + byteArrayOf(0xff.toByte()),
            )
        }
        val expectedRegPatch =
            "WINE REGISTRY Version 2\n\n" +
                "[Software\\\\Studio\\\\Caf\\xe9] 1700000001\n" +
                "\"Volume\"=dword:00000064\n" +
                "\"Title\"=\"\\x4e2d\\x6587\\nLine2\\t\\a\\0010\\x00e9a\"\n" +
                "\"Blob\"=hex:00,01,02,03,04,05,06,07,08,09,0a,0b,0c,0d,0e,0f,10,11,12,13,14,15,\\\n" +
                "  16,17,18,19,1a,1b,1c,1d,1e,1f\n\n" +
                "[Software\\\\Microsoft\\\\Microsoft Games\\\\Halo] 1700000001\n" +
                "@=\"ok\"\n"

        val zipBytes = ByteArrayOutputStream()
        val exported = GameBackup.exportToZip(
            sampleGame(),
            userdata,
            emptyMap(),
            zipBytes,
            nowMs = 1_700_000_000_000L,
            registry = PrefixRegistrySnapshot(userReg = expectedRegPatch),
        )
        assertEquals(2, exported.files)
        assertTrue(exported.hasRegistry)

        val zipFile = temp.newFile("golden-kotlin.zip").apply { writeBytes(zipBytes.toByteArray()) }
        java.util.zip.ZipFile(zipFile).use { zip ->
            val manifestText = zip.getInputStream(zip.getEntry("manifest.json")).readBytes().decodeToString()
            assertTrue(
                "filesSha256 must match Rust golden vector",
                manifestText.contains(
                    "\"filesSha256\": \"d398d257e41b5951a553675a064956b2758b21bb2dc3933f5452fb25f71a9976\"",
                ),
            )
            assertTrue(
                "registrySha256 must match Rust golden vector",
                manifestText.contains(
                    "\"registrySha256\": \"1f53f2139c340c70661bcaf4a19783288de8166a5b701c9f91a92c56964ee526\"",
                ),
            )
        }
    }

    @Test
    fun sweepStagingRecoversPrevWhenTargetUserdataIsMissing() {
        val root = temp.newFolder("sweep-recover")
        val prev = File(root, ".p1.prev-1700000000000-1").apply { mkdirs() }
        File(prev, "steamuser/save.dat").apply {
            parentFile!!.mkdirs()
            writeText("original-save")
        }
        val restore = File(root, ".p1.restore-1700000000000-1").apply { mkdirs() }
        File(restore, "partial.dat").writeText("partial")
        val archive = File(root, ".p1.archive-1700000000000-1.zip").apply { writeText("zip") }

        GameBackup.sweepStaging(root)

        val restored = File(root, "p1")
        assertTrue(restored.isDirectory)
        assertEquals("original-save", File(restored, "steamuser/save.dat").readText())
        assertFalse(prev.exists())
        assertFalse(restore.exists())
        assertFalse(archive.exists())
    }

    @Test
    fun sweepStagingRecoversNewestPrevByNumericTimestampAndCleansOlder() {
        val root = temp.newFolder("sweep-newest")
        val oldest = File(root, ".p1.prev-90").apply {
            mkdirs()
            File(this, "v.txt").writeText("90")
        }
        val older = File(root, ".p1.prev-100").apply {
            mkdirs()
            File(this, "v.txt").writeText("100")
        }
        val newer = File(root, ".p1.prev-1700000000000-2").apply {
            mkdirs()
            File(this, "v.txt").writeText("s2")
        }
        val newest = File(root, ".p1.prev-1700000000000-10").apply {
            mkdirs()
            File(this, "v.txt").writeText("s10")
        }

        GameBackup.sweepStaging(root)

        assertEquals("s10", File(root, "p1/v.txt").readText())
        assertFalse(oldest.exists())
        assertFalse(older.exists())
        assertFalse(newer.exists())
        assertFalse(newest.exists())
    }

    @Test
    fun sweepStagingHandlesDottedPrefixIdsAndIgnoresMalformedOrSymlinkPrev() {
        val root = temp.newFolder("sweep-dotted")
        val dottedPrev = File(root, ".com.studio.game.v2.prev-1700000000000-1").apply { mkdirs() }
        File(dottedPrev, "slot.sav").writeText("dotted")
        val unrelated = File(root, ".keep-me").apply { mkdirs() }
        val outside = temp.newFolder("outside-dir")
        val symlinkPrev = File(root, ".p2.prev-999")
        java.nio.file.Files.createSymbolicLink(symlinkPrev.toPath(), outside.toPath())
        val malformedPrev = File(root, "..prev-100").apply { mkdirs() }

        GameBackup.sweepStaging(root)

        assertEquals("dotted", File(root, "com.studio.game.v2/slot.sav").readText())
        assertTrue("unrelated dotdir must remain", unrelated.isDirectory)
        assertFalse("symlink must not be promoted", File(root, "p2").exists())
        assertFalse(
            "symlink entry should be cleaned",
            java.nio.file.Files.exists(symlinkPrev.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS),
        )
        assertTrue("outside target of symlink must remain intact", outside.isDirectory)
        assertFalse("malformed prev should be cleaned", malformedPrev.exists())
    }

    @Test
    fun beginImportKeepsPrevUntilCommitAndRollbackRestoresOriginalSaves() {
        val src = temp.newFolder("src-two-phase")
        File(src, "steamuser/new.sav").apply {
            parentFile!!.mkdirs()
            writeText("new-data")
        }
        val zipBytes = ByteArrayOutputStream()
        GameBackup.exportToZip(sampleGame(), src, emptyMap(), zipBytes)

        val root = temp.newFolder("root-two-phase")
        val target = File(root, "p1").apply { mkdirs() }
        File(target, "steamuser/old.sav").apply {
            parentFile!!.mkdirs()
            writeText("old-data")
        }

        // Rollback case: .prev-* stays alive until rollback restores old saves.
        val pendingRollback = GameBackup.beginImport(ByteArrayInputStream(zipBytes.toByteArray()), target)
        assertTrue(root.listFiles()!!.any { it.name.startsWith(".p1.prev-") })
        assertEquals("new-data", File(target, "steamuser/new.sav").readText())
        pendingRollback.rollback()
        assertEquals("old-data", File(target, "steamuser/old.sav").readText())
        assertFalse(File(target, "steamuser/new.sav").exists())
        assertTrue(root.listFiles()!!.none { it.name.startsWith(".p1.prev-") || it.name.startsWith(".p1.restore-") })

        // Commit case: .prev-* removed and new saves remain.
        val pendingCommit = GameBackup.beginImport(ByteArrayInputStream(zipBytes.toByteArray()), target)
        assertTrue(root.listFiles()!!.any { it.name.startsWith(".p1.prev-") })
        pendingCommit.commit()
        assertEquals("new-data", File(target, "steamuser/new.sav").readText())
        assertTrue(root.listFiles()!!.none { it.name.startsWith(".p1.prev-") })
    }

    @Test
    fun beginImportRollbackRemovesFreshTargetWhenNoPriorSavesExisted() {
        val src = temp.newFolder("src-fresh")
        File(src, "steamuser/save.dat").apply {
            parentFile!!.mkdirs()
            writeText("fresh")
        }
        val zipBytes = ByteArrayOutputStream()
        GameBackup.exportToZip(sampleGame(), src, emptyMap(), zipBytes)

        val root = temp.newFolder("root-fresh")
        val target = File(root, "p-new")
        val pending = GameBackup.beginImport(ByteArrayInputStream(zipBytes.toByteArray()), target)
        assertTrue(target.isDirectory)
        pending.rollback()
        assertFalse(target.exists())
        assertTrue(root.listFiles()!!.isEmpty())
    }

    @Test
    fun sweepStagingRecoversMidRollbackCrashState() {
        val root = temp.newFolder("sweep-mid-rollback")
        val prev = File(root, ".p1.prev-1700000000000-1").apply { mkdirs() }
        File(prev, "save.dat").writeText("good-old")
        val discarded = File(root, ".p1.restore-rollback-1700000000000-2").apply { mkdirs() }
        File(discarded, "save.dat").writeText("bad-new")

        GameBackup.sweepStaging(root)

        assertEquals("good-old", File(root, "p1/save.dat").readText())
        assertFalse(prev.exists())
        assertFalse(discarded.exists())
    }

    @Test
    fun importRejectsInvalidUtf8InRegistryBeforeSwap() {
        val badBytes = byteArrayOf(0x80.toByte(), 0x81.toByte(), 0xff.toByte())
        val regDigest = java.security.MessageDigest.getInstance("SHA-256").apply {
            update("registry/user.reg".encodeToByteArray())
            update(0.toByte())
            update(java.security.MessageDigest.getInstance("SHA-256").digest(badBytes))
        }.digest().joinToString("") { "%02x".format(it) }
        val zipBytes = ByteArrayOutputStream()
        ZipOutputStream(zipBytes).use { z ->
            z.putNextEntry(ZipEntry("registry/user.reg"))
            z.write(badBytes)
            z.closeEntry()
            z.putNextEntry(ZipEntry("manifest.json"))
            val manifest =
                """{"format":2,"fileCount":0,"totalBytes":0,""" +
                    """"filesSha256":"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",""" +
                    """"registrySha256":"$regDigest"}"""
            z.write(manifest.encodeToByteArray())
            z.closeEntry()
        }
        val target = temp.newFolder("target-bad-utf8")
        File(target, "keep.sav").writeText("keep")
        assertThrows(IOException::class.java) {
            GameBackup.importFromZip(ByteArrayInputStream(zipBytes.toByteArray()), target)
        }
        assertEquals("keep", File(target, "keep.sav").readText())
    }
}
