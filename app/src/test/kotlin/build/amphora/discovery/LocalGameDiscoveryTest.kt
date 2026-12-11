package build.amphora.discovery

import build.amphora.game.ExeRole
import build.amphora.sdk.library.Game
import build.amphora.sdk.library.PeArch
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalGameDiscoveryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun touch(parent: File, rel: String, bytes: Int = 512 * 1024, content: String? = null): File {
        val f = File(parent, rel)
        f.parentFile?.mkdirs()
        if (content != null) {
            f.writeText(content)
        } else {
            f.writeBytes(ByteArray(bytes))
        }
        return f
    }

    private fun indexedOf(vararg files: File): List<IndexedExe> =
        files.map { IndexedExe(it, it.length(), it.lastModified() / 1000L) }

    @Test
    fun ranksUnityUnrealRpgMakerAndLocalizedBuildsAndFiltersNoise() = runBlocking {
        val sdcard = tmp.newFolder("sdcard")
        val gamesDir = File(sdcard, "Games").apply { mkdirs() }
        val downloadDir = File(sdcard, "Download").apply { mkdirs() }

        // 1. Unity game + crash handler noise + redist installer noise
        val hkDir = File(gamesDir, "Hollow Knight")
        val hkExe = touch(hkDir, "hollow_knight.exe", bytes = 600 * 1024)
        File(hkDir, "hollow_knight_Data").mkdirs()
        touch(hkDir, "UnityPlayer.dll", bytes = 4096)
        val hkCrash = touch(hkDir, "UnityCrashHandler64.exe", bytes = 1024 * 1024)
        val hkRedist = touch(hkDir, "_CommonRedist/vcredist/vc_redist.x64.exe", bytes = 2 * 1024 * 1024)

        // 2. Unreal Engine game with Shipping binary + launcher stub
        val ueDir = File(gamesDir, "MyActionRPG")
        File(ueDir, "Engine").mkdirs()
        val ueStub = touch(ueDir, "MyActionRPG.exe", bytes = 300 * 1024)
        val ueShip = touch(ueDir, "MyActionRPG/Binaries/Win64/MyActionRPG-Win64-Shipping.exe", bytes = 4 * 1024 * 1024)

        // 3. RPG Maker MV with System.json title + Config.exe utility
        val rpgDir = File(gamesDir, "rpg_folder_01")
        touch(rpgDir, "www/data/System.json", content = """{"gameTitle":"Starlight Tale"}""")
        val rpgMain = touch(rpgDir, "Game.exe", bytes = 1500 * 1024)
        val rpgCfg = touch(rpgDir, "Config.exe", bytes = 400 * 1024)

        // 4. Multi-exe Chinese patch + uninstaller noise
        val palDir = File(downloadDir, "仙剑奇侠传")
        val palChs = touch(palDir, "PAL_CHS.exe", bytes = 2 * 1024 * 1024)
        val palOrig = touch(palDir, "PAL.exe", bytes = 2 * 1024 * 1024)
        val palCfg = touch(palDir, "DoConfig.exe", bytes = 300 * 1024)
        val palUnins = touch(palDir, "unins000.exe", bytes = 800 * 1024)

        // 5. Loose executables directly in Download root -> must land in `others` individually
        val looseSetup = touch(downloadDir, "SomeApp_Setup_v2.exe", bytes = 3 * 1024 * 1024)
        val looseTool = touch(downloadDir, "QuickBench.exe", bytes = 500 * 1024)

        val result =
            LocalGameDiscovery.discover(
                state = DiscoveryState(seeded = true, scanWholeDevice = true),
                existingGames = emptyList(),
                privateAppDirs = emptyList(),
                sideloadDir = null,
                storageRootDirs = listOf(sdcard),
                queryIndex = {
                    indexedOf(
                        hkExe, hkCrash, hkRedist,
                        ueStub, ueShip,
                        rpgMain, rpgCfg,
                        palChs, palOrig, palCfg, palUnins,
                        looseSetup, looseTool,
                    )
                },
                inspect = { PeArch.X64 },
            )

        assertEquals(4, result.games.size)
        val byRoot = result.games.associateBy { it.rootDir.name }

        val hk = byRoot.getValue("Hollow Knight")
        assertEquals("hollow_knight.exe", hk.primaryExe.name)
        assertEquals(1, hk.exes.size) // crash handler and _CommonRedist filtered

        val ue = byRoot.getValue("MyActionRPG")
        assertEquals("MyActionRPG-Win64-Shipping.exe", ue.primaryExe.name)

        val rpg = byRoot.getValue("rpg_folder_01")
        assertEquals("Starlight Tale", rpg.title)
        assertEquals("Game.exe", rpg.primaryExe.name)
        assertEquals(ExeRole.Utility, rpg.exes.first { it.name == "Config.exe" }.role)

        val pal = byRoot.getValue("仙剑奇侠传")
        assertEquals("仙剑奇侠传", pal.title)
        assertEquals("PAL_CHS.exe", pal.primaryExe.name)
        assertEquals("CHS", pal.primaryExe.languageTag)
        assertFalse(pal.exes.any { it.name == "unins000.exe" })

        assertEquals(2, result.others.size)
        assertTrue(result.others.all { it.isLoose && !it.isConfidentGame })
    }

    @Test
    fun mergesParentChildGameLayoutsAndSkipsAlreadyInstalledGameFolders() = runBlocking {
        val sdcard = tmp.newFolder("sdcard")
        val gamesDir = File(sdcard, "Games").apply { mkdirs() }

        // Parent + child subdir (e.g. ffxiv/ffxivboot.exe + ffxiv/game/ffxiv_dx11.exe)
        val ffxivDir = File(gamesDir, "ffxiv")
        val boot = touch(ffxivDir, "ffxivboot.exe", bytes = 400 * 1024)
        val dx11 = touch(ffxivDir, "game/ffxiv_dx11.exe", bytes = 20 * 1024 * 1024)

        // Already-installed multi-exe folder (openra/RedAlert.exe installed, Dune2000.exe sibling)
        val openraDir = File(gamesDir, "openra")
        val ra = touch(openraDir, "RedAlert.exe", bytes = 500 * 1024)
        val dune = touch(openraDir, "Dune2000.exe", bytes = 500 * 1024)
        val installed =
            Game(
                id = "g-ra",
                title = "RedAlert",
                exePath = ra.canonicalPath,
                exeSha256 = "abc",
                exeSize = ra.length(),
                arch = PeArch.X64,
                addedAt = 1L,
            )

        val result =
            LocalGameDiscovery.discover(
                state = DiscoveryState(seeded = true, scanWholeDevice = true),
                existingGames = listOf(installed),
                privateAppDirs = emptyList(),
                sideloadDir = null,
                storageRootDirs = listOf(sdcard),
                queryIndex = { indexedOf(boot, dx11, ra, dune) },
                inspect = { PeArch.X64 },
            )

        assertEquals(1, result.games.size)
        val merged = result.games.single()
        assertEquals("ffxiv", merged.rootDir.name)
        assertEquals("ffxiv_dx11.exe", merged.primaryExe.name)
        assertEquals(2, merged.exes.size)
        assertTrue(result.others.isEmpty())
    }

    @Test
    fun supplementalScanFindsNomediaAndRespectsHiddenExcludedAndPeCache() = runBlocking {
        val sdcard = tmp.newFolder("sdcard")
        val pinned = File(sdcard, "Games").apply { mkdirs() }
        val nomediaGame = File(pinned, "FreshUnpack").apply { mkdirs() }
        touch(nomediaGame, ".nomedia", content = "")
        val freshExe = touch(nomediaGame, "FreshUnpack.exe", bytes = 1024 * 1024)

        val excludedDir = File(pinned, "TempTrash").apply { mkdirs() }
        val trashExe = touch(excludedDir, "TempTrash.exe", bytes = 1024 * 1024)

        val hiddenGame = File(pinned, "RemovedTitle").apply { mkdirs() }
        val hiddenExe = touch(hiddenGame, "RemovedTitle.exe", bytes = 1024 * 1024)

        // Deeply nested beyond PINNED_MAX_DEPTH (4) should NOT be crawled by supplemental scan
        val tooDeep = touch(pinned, "a/b/c/d/e/TooDeep.exe", bytes = 1024 * 1024)
        assertTrue(tooDeep.isFile)

        val store = DiscoveryStore(File(tmp.root, "library-discovery.json"))
        store.ensureSeeded(sdcard, emptyList())
        store.excludeFolder(excludedDir)
        store.hideExe(hiddenExe, "RemovedTitle", HideReason.RemovedGame)

        var inspectCalls = 0
        val cache = HashMap<String, PeCacheEntry>()

        // Empty queryIndex simulates MediaStore missing .nomedia / freshly unpacked archives
        val r1 =
            LocalGameDiscovery.discover(
                state = store.state.value,
                existingGames = emptyList(),
                privateAppDirs = emptyList(),
                sideloadDir = null,
                storageRootDirs = listOf(sdcard),
                queryIndex = { emptyList() },
                inspect = {
                    inspectCalls++
                    PeArch.X64
                },
                peCache = cache,
            )

        assertEquals(1, r1.games.size)
        assertEquals("FreshUnpack.exe", r1.games.single().primaryExe.name)
        assertEquals(1, inspectCalls)
        assertFalse(r1.games.any { it.primaryExe.file.canonicalPath == trashExe.canonicalPath })
        assertFalse(r1.games.any { it.primaryExe.file.canonicalPath == hiddenExe.canonicalPath })

        // Second pass with warm PE cache must not re-inspect unchanged files
        val r2 =
            LocalGameDiscovery.discover(
                state = store.state.value,
                existingGames = emptyList(),
                privateAppDirs = emptyList(),
                sideloadDir = null,
                storageRootDirs = listOf(sdcard),
                queryIndex = { emptyList() },
                inspect = {
                    inspectCalls++
                    PeArch.X64
                },
                peCache = cache,
            )
        assertEquals(1, r2.games.size)
        assertEquals(1, inspectCalls)

        // Restore hidden exe and excluded folder -> both reappear
        store.restoreExe(hiddenExe.canonicalPath)
        store.restoreFolder(excludedDir.canonicalPath)
        val r3 =
            LocalGameDiscovery.discover(
                state = store.state.value,
                existingGames = emptyList(),
                privateAppDirs = emptyList(),
                sideloadDir = null,
                storageRootDirs = listOf(sdcard),
                queryIndex = { emptyList() },
                inspect = { PeArch.X64 },
                peCache = cache,
            )
        assertEquals(3, r3.games.size)

        // Store persists across reload
        val reloaded = DiscoveryStore(File(tmp.root, "library-discovery.json"))
        assertTrue(reloaded.state.value.seeded)
        assertTrue(reloaded.state.value.hiddenExes.isEmpty())
        assertTrue(reloaded.state.value.excludedFolders.isEmpty())
    }
}
