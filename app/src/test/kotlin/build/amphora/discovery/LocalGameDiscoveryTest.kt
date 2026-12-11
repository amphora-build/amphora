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
        store.excludeFolder(excludedDir.canonicalPath)
        store.hideRoot(hiddenGame.canonicalPath, "RemovedTitle", HideReason.RemovedGame)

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
        store.restoreRoot(hiddenGame.canonicalPath)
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
        assertTrue(reloaded.state.value.hiddenRoots.isEmpty())
        assertTrue(reloaded.state.value.excludedFolders.isEmpty())
    }

    private suspend fun discoverIn(
        sdcard: File,
        vararg files: File,
        state: DiscoveryState = DiscoveryState(seeded = true, scanWholeDevice = true),
        existing: List<Game> = emptyList(),
    ) = LocalGameDiscovery.discover(
        state = state,
        existingGames = existing,
        privateAppDirs = emptyList(),
        sideloadDir = null,
        storageRootDirs = listOf(sdcard),
        queryIndex = { indexedOf(*files) },
        inspect = { PeArch.X64 },
    )

    private fun installed(exe: File) = Game(
        id = "g-${exe.nameWithoutExtension}",
        title = exe.nameWithoutExtension,
        exePath = exe.canonicalPath,
        exeSha256 = "abc",
        exeSize = exe.length(),
        arch = PeArch.X64,
        addedAt = 1L,
    )

    @Test
    fun aFolderOfGamesIsACollectionNotOneGame() = runBlocking {
        val sdcard = tmp.newFolder("sdcard")
        val shelf = File(sdcard, "Download/amphora-games")
        val loose = touch(shelf, "readme-tool.exe", bytes = 300 * 1024)
        val yarg = touch(shelf, "yarg/YARG.exe", bytes = 650 * 1024)
        touch(shelf, "yarg/YARG_Data/level0", bytes = 16)
        val osu = touch(shelf, "osu/osu!.exe", bytes = 3 * 1024 * 1024)
        val ultrakill = touch(shelf, "ULTRAKILL/ULTRAKILL.exe", bytes = 700 * 1024)
        touch(shelf, "ULTRAKILL/UnityPlayer.dll", bytes = 4096)

        // One sibling already in the library: the others must stay discoverable.
        val result = discoverIn(sdcard, loose, yarg, osu, ultrakill, existing = listOf(installed(ultrakill)))

        assertEquals(setOf("yarg", "osu"), result.games.map { it.rootDir.name }.toSet())
        val other = result.others.single()
        assertTrue(other.isLoose)
        assertEquals("readme-tool.exe", other.primaryExe.name)
    }

    @Test
    fun anEngineSubfolderMergesButASiblingGameDoesNot() = runBlocking {
        val sdcard = tmp.newFolder("sdcard")
        val parent = File(sdcard, "Games/Collection")
        val launcher = touch(parent, "Collection.exe", bytes = 900 * 1024)
        val bin = touch(parent, "bin/Collection-Win64-Shipping.exe", bytes = 6 * 1024 * 1024)
        val sibling = touch(parent, "Bonus Game/BonusGame.exe", bytes = 800 * 1024)
        touch(parent, "Bonus Game/UnityPlayer.dll", bytes = 4096)

        val result = discoverIn(sdcard, launcher, bin, sibling)

        val byRoot = result.games.associateBy { it.rootDir.name }
        assertEquals(setOf("Collection", "Bonus Game"), byRoot.keys)
        assertEquals(2, byRoot.getValue("Collection").exes.size)
        assertEquals(1, byRoot.getValue("Bonus Game").exes.size)
    }

    @Test
    fun installersWineSystemFoldersAndToolsStayOutOfGames() = runBlocking {
        val sdcard = tmp.newFolder("sdcard")
        val games = File(sdcard, "Games")
        val osuInstall = touch(games, "osu-setup/osu!install.exe", bytes = 3 * 1024 * 1024)
        val heaven = touch(games, "bench/installers/Unigine_Heaven-4.0.exe", bytes = 9 * 1024 * 1024)
        val loader = touch(games, "Tool/steamclient_loader_x64.exe", bytes = 2 * 1024 * 1024)
        val winExe = touch(sdcard, "Winlator/drive_c/windows/system32/notepad.exe", bytes = 1024 * 1024)
        val wow = touch(sdcard, "Prefix/syswow64/cmd.exe", bytes = 1024 * 1024)
        val programFiles = touch(sdcard, "Winlator/drive_c/Program Files/Celeste/Celeste.exe", bytes = 2 * 1024 * 1024)

        val result = discoverIn(sdcard, osuInstall, heaven, loader, winExe, wow, programFiles)

        assertEquals(listOf("Celeste.exe"), result.games.map { it.primaryExe.name })
        val otherNames = result.others.map { it.primaryExe.name }.toSet()
        assertEquals(setOf("osu!install.exe", "Unigine_Heaven-4.0.exe", "steamclient_loader_x64.exe"), otherNames)
    }

    @Test
    fun aHiddenGameFolderHidesEveryExeInsideIt() = runBlocking {
        val sdcard = tmp.newFolder("sdcard")
        val dir = File(sdcard, "Games/Dual")
        val a = touch(dir, "Dual.exe", bytes = 2 * 1024 * 1024)
        val b = touch(dir, "tools/DualEditor.exe", bytes = 2 * 1024 * 1024)
        val state =
            DiscoveryState(
                seeded = true,
                scanWholeDevice = true,
                hiddenRoots = listOf(HiddenRootEntry(dir.canonicalPath, "Dual")),
            )

        val result = discoverIn(sdcard, a, b, state = state)

        assertTrue(result.games.isEmpty())
        assertTrue(result.others.isEmpty())
    }

    @Test
    fun olderStoreFilesWithoutHiddenRootsStillLoad() {
        val file = File(tmp.root, "library-discovery.json")
        file.writeText(
            """{"seeded":true,"pinnedFolders":["/sdcard/Games"],"hiddenExes":[{"path":"/sdcard/a.exe","displayName":"A"}]}""",
        )
        val state = DiscoveryStore(file).state.value
        assertTrue(state.seeded)
        assertTrue(state.hiddenRoots.isEmpty())
        assertEquals("/sdcard/a.exe", state.hiddenExes.single().path)
        assertTrue(state.hides("/sdcard/a.exe"))
    }

    @Test
    fun legacyGameIniTitlesDecodeFromShiftJisAndGbk() {
        val japanese = "Title=ゆめにっき\r\n".toByteArray(charset("Shift_JIS"))
        val chinese = "Title=仙剑奇侠传\r\n".toByteArray(charset("GBK"))
        assertTrue(LocalGameDiscovery.decodeLegacyText(japanese).contains("ゆめにっき"))
        assertTrue(LocalGameDiscovery.decodeLegacyText(chinese).contains("仙剑奇侠传"))
        assertTrue(LocalGameDiscovery.decodeLegacyText("Title=Alpha".toByteArray()).contains("Alpha"))
    }
}
