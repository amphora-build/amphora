package build.amphora.sdk.internal.session

import build.amphora.sdk.internal.container.WineRegistry
import build.amphora.sdk.session.LaunchRegistryEntry
import build.amphora.sdk.session.RegistryHive
import build.amphora.sdk.settings.ConfigEntry
import build.amphora.sdk.settings.EffectiveConfig
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LaunchExtrasTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `applyLaunchEntries writes eligible HKCU and HKLM keys and skips ineligible ones`() {
        val prefix = temp.newFolder("prefix")
        val header = "WINE REGISTRY Version 2\n;; All keys relative to \\\\User\\\\S-1-5-21\n"
        File(prefix, WineRegistry.REG_USER).writeText(header)
        File(prefix, WineRegistry.REG_SYSTEM).writeText("WINE REGISTRY Version 2\n")

        val warnings =
            WineRegistry.applyLaunchEntries(
                prefix,
                listOf(
                    LaunchRegistryEntry(
                        hive = RegistryHive.HKCU,
                        keyPath = """Software\Valve\Steam\ActiveProcess""",
                        valueName = "SteamClientDll64",
                        stringValue = """Z:\runtime\steamclient64.dll""",
                    ),
                    LaunchRegistryEntry(
                        hive = RegistryHive.HKCU,
                        keyPath = """Software\Valve\Steam\ActiveProcess""",
                        valueName = "pid",
                        dwordValue = 0,
                    ),
                    LaunchRegistryEntry(
                        hive = RegistryHive.HKLM,
                        keyPath = """Software\Wow6432Node\Valve\Steam""",
                    ),
                    LaunchRegistryEntry(
                        hive = RegistryHive.HKCU,
                        keyPath = """Software\Wine\DllOverrides""",
                        valueName = "evil",
                        stringValue = "native",
                    ),
                ),
            )

        assertEquals(1, warnings.size)
        assertTrue(warnings.single().contains("Software\\Wine\\DllOverrides"))

        val userReg = WineRegistry.parse(File(prefix, WineRegistry.REG_USER).readText())
        val active = userReg.sections.first { it.key == "software\\valve\\steam\\activeprocess" }
        assertTrue(active.values.containsKey("steamclientdll64"))
        assertTrue(active.values.containsKey("pid"))
        assertFalse(userReg.sections.any { it.key.contains("wine") })

        val sysReg = WineRegistry.parse(File(prefix, WineRegistry.REG_SYSTEM).readText())
        assertTrue(sysReg.sections.any { it.key == "software\\wow6432node\\valve\\steam" })
    }

    @Test
    fun `SessionLog header redacts sensitive env keys`() {
        val logFile = File(temp.root, "session.log")
        val spec =
            SessionSpec(
                id = "test-1",
                title = "Test",
                gameId = "g1",
                runtimeName = "rt",
                loader = "/loader",
                server = "/server",
                unixLibDir = "/lib",
                prefixDir = "/prefix",
                workingDir = "/work",
                command = listOf("Z:\\game.exe"),
                env = mapOf("PUBLIC_VAR" to "hello", "SECRET_PATH" to "Z:\\secret\\auth.bin"),
                desktopWidth = 1280,
                desktopHeight = 720,
                scale = "fit",
                dpi = 96,
                frameRate = "screen",
                logFile = logFile.path,
                recordFile = File(temp.root, "current.json").path,
                lockFile = File(temp.root, "lock").path,
                createdAt = 1L,
            )
        val config =
            EffectiveConfig(
                env = listOf(
                    ConfigEntry("PUBLIC_VAR", "hello", "launch"),
                    ConfigEntry("SECRET_PATH", "Z:\\secret\\auth.bin", "launch"),
                ),
                rejectedEnv = emptyList(),
                dllOverrides = emptyList(),
                resolution = "1280x720",
                customResolution = "",
                scale = "fit",
                dpi = 96,
                frameRate = "screen",
                args = emptyList(),
                steamAppId = null,
                inactive = emptyList(),
            )
        val log = SessionLog(logFile)
        log.start()
        log.header(spec, config, emptyList(), setOf("SECRET_PATH"))
        val content = logFile.readText()
        assertTrue(content.contains("env PUBLIC_VAR=hello"))
        assertTrue(content.contains("env SECRET_PATH=<redacted>"))
        assertFalse(content.contains("auth.bin"))
    }
}
