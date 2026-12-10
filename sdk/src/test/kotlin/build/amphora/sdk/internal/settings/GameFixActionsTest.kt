package build.amphora.sdk.internal.settings

import build.amphora.sdk.engine.FixMatch
import build.amphora.sdk.engine.Recipe
import build.amphora.sdk.internal.AmphoraJson
import build.amphora.sdk.library.Game
import build.amphora.sdk.library.PeArch
import build.amphora.sdk.session.RegistryHive
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GameFixActionsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `recipe parser ignores optional action fields while parseRecipeRules extracts them`() {
        val raw =
            """
            {
              "format": 1,
              "id": "test-actions",
              "runtime": {
                "name": "amphora-wine-test",
                "url": "https://example.invalid/amphora-wine-test.tar.xz",
                "sha256": "${"a".repeat(64)}",
                "size": 10,
                "files": 1,
                "bytes": 10
              },
              "components": ["wine"],
              "fixes": [
                {
                  "match": { "steamAppId": 250900 },
                  "values": {},
                  "registry": [
                    { "hive": "HKCU", "keyPath": "Software\\Nicalis\\Isaac", "valueName": "VSync", "dwordValue": 0 }
                  ],
                  "iniPatches": [
                    { "path": "users:Documents/My Games/Isaac/options.ini", "section": "Options", "key": "Fullscreen", "value": "1" }
                  ],
                  "exeRewrite": { "from": "Launcher.exe", "to": "Binaries/Game.exe" },
                  "addons": ["d3dcompiler_47"],
                  "reason": "Test declarative actions",
                  "source": "unit test"
                }
              ]
            }
            """.trimIndent()

        // Public Recipe decoder stays backwards-compatible (ignoreUnknownKeys).
        val recipe = AmphoraJson.decodeFromString(Recipe.serializer(), raw)
        assertEquals(1, recipe.fixes.size)
        assertEquals(emptyMap<String, String>(), recipe.fixes.single().values)

        val rules = GameFixActions.parseRecipeRules(raw)
        assertEquals(1, rules.size)
        val rule = rules.single()
        assertEquals(1, rule.registry.size)
        assertEquals(RegistryHive.HKCU, rule.registry.single().hive)
        assertEquals(0, rule.registry.single().dwordValue)
        assertEquals(1, rule.iniPatches.size)
        assertEquals(FixExeRewrite("Launcher.exe", "Binaries/Game.exe"), rule.exeRewrite)
        assertEquals(listOf("d3dcompiler_47"), rule.addons)
    }

    @Test
    fun `applyIniPatches preserves comments and CRLF and honors onlyIfMissing`() {
        val gameDir = tmp.newFolder("game")
        val prefixDir = tmp.newFolder("prefix")
        val iniFile = File(gameDir, "Config/game.ini").apply {
            parentFile!!.mkdirs()
            writeText("; existing comment\r\n[Render]\r\nWidth=1280\r\nFullscreen=0\r\n")
        }

        val patches =
            listOf(
                // Key already exists and onlyIfMissing = true -> untouched
                FixIniPatch("game:Config/game.ini", "Render", "Fullscreen", "1", onlyIfMissing = true),
                // Missing key in existing section -> appended inside [Render]
                FixIniPatch("game:Config/game.ini", "Render", "VSync", "0", onlyIfMissing = true),
                // Missing section -> appended at end
                FixIniPatch("game:Config/game.ini", "Audio", "Driver", "aaudio", onlyIfMissing = true),
                // Traversal attempt -> rejected with warning
                FixIniPatch("game:../escape.ini", "Bad", "K", "V"),
            )

        val (applied, warnings) = GameFixActions.applyIniPatches(gameDir, prefixDir, patches)
        assertEquals(2, applied)
        assertEquals(1, warnings.size)
        assertTrue(warnings.single().contains("unsafe INI patch path"))

        val content = iniFile.readText()
        assertEquals(
            "; existing comment\r\n[Render]\r\nWidth=1280\r\nFullscreen=0\r\nVSync=0\r\n\r\n[Audio]\r\nDriver=aaudio\r\n",
            content,
        )

        // Force overwrite when onlyIfMissing = false.
        val (applied2, warnings2) =
            GameFixActions.applyIniPatches(
                gameDir,
                prefixDir,
                listOf(FixIniPatch("game:Config/game.ini", "render", "fullscreen", "1", onlyIfMissing = false)),
            )
        assertEquals(1, applied2)
        assertTrue(warnings2.isEmpty())
        assertTrue(iniFile.readText().contains("fullscreen=1\r\n"))
    }

    @Test
    fun `resolveExeRewrite rewrites matching launcher when target exists and blocks traversal`() {
        val gameDir = tmp.newFolder("game2")
        val launcher = File(gameDir, "Launcher.exe").apply { writeText("MZ") }
        val realGame = File(gameDir, "Binaries/Win64/Game.exe").apply {
            parentFile!!.mkdirs()
            writeText("MZ")
        }
        val outside = File(tmp.root, "Evil.exe").apply { writeText("MZ") }

        val validRule =
            GameFixRule(
                match = FixMatch(steamAppId = 100),
                exeRewrite = FixExeRewrite("launcher.exe", "Binaries/Win64/Game.exe"),
                reason = "Skip broken launcher",
                source = "test",
            )
        val resolved = GameFixActions.resolveExeRewrite(launcher, listOf(validRule))
        assertEquals(realGame.canonicalFile, resolved?.first)

        // Missing target does not rewrite.
        val missingRule =
            GameFixRule(
                match = FixMatch(steamAppId = 100),
                exeRewrite = FixExeRewrite("Launcher.exe", "Binaries/DoesNotExist.exe"),
                reason = "Missing",
                source = "test",
            )
        assertNull(GameFixActions.resolveExeRewrite(launcher, listOf(missingRule)))

        // Traversal is rejected.
        val evilRule =
            GameFixRule(
                match = FixMatch(steamAppId = 100),
                exeRewrite = FixExeRewrite("Launcher.exe", "../${outside.name}"),
                reason = "Traversal",
                source = "test",
            )
        assertNull(GameFixActions.resolveExeRewrite(launcher, listOf(evilRule)))
    }

    @Test
    fun `FixActionStore matches bundled and OTA rules by appId and exeName`() {
        val game =
            Game(
                id = "g1",
                title = "Sample",
                exePath = "/storage/emulated/0/Games/Sample/Launcher.exe",
                exeSha256 = "0".repeat(64),
                exeSize = 10,
                arch = PeArch.X64,
                addedAt = 0,
                detectedAppId = 42,
            )
        val store =
            FixActionStore(
                listOf(
                    GameFixRule(
                        match = FixMatch(steamAppId = 42),
                        addons = listOf("d3dcompiler_47"),
                        reason = "Bundled",
                        source = "recipe",
                    ),
                ),
            )
        store.updateExtra(
            listOf(
                GameFixRule(
                    match = FixMatch(exeName = "launcher.exe"),
                    exeRewrite = FixExeRewrite("Launcher.exe", "Game.exe"),
                    reason = "OTA",
                    source = "ota",
                ),
            ),
        )
        val matched = store.matching(game, 42)
        assertEquals(2, matched.size)
        assertEquals(listOf("d3dcompiler_47"), matched[0].addons)
        assertEquals("Game.exe", matched[1].exeRewrite?.to)
    }
}
