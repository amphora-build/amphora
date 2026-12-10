package build.amphora.sdk.container

import build.amphora.sdk.internal.container.InstallScriptParser
import build.amphora.sdk.session.RegistryHive
import java.io.File
import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InstallScriptParserTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun parsesRegistryStringDwordAndInstallDirExpansion() {
        val vdf =
            """
            // Comment line
            "InstallScript"
            {
                "Registry"
                {
                    "HKEY_LOCAL_MACHINE\\SOFTWARE\\Wow6432Node\\Bethesda Softworks\\Skyrim"
                    {
                        "string"
                        {
                            "Installed Path" "%INSTALLDIR%\\"
                            "Language" "English"
                            "CDKey" "%CDKEY%"
                        }
                        "dword"
                        {
                            "Installed" "1"
                            "Flags" "0x10"
                        }
                    }
                    "HKEY_CURRENT_USER\Software\Studio\TestGame"
                    {
                        "string"
                        {
                            "ToolsDir" "%INSTALLDIR%\tools\bin"
                            "(Default)" "enabled"
                        }
                    }
                    "HKEY_LOCAL_MACHINE\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\Game"
                    {
                        "string"
                        {
                            "DisplayName" "ShouldBeSkippedAsIneligible"
                        }
                    }
                }
            }
            """.trimIndent()

        val result = InstallScriptParser.parseText(vdf, """D:\Games\Skyrim""")
        assertEquals(6, result.registryEntries.size)

        val byKey = result.registryEntries.associateBy { "${it.hive}|${it.keyPath}|${it.valueName}" }
        assertEquals(
            """D:\Games\Skyrim\""",
            byKey["HKLM|SOFTWARE\\Wow6432Node\\Bethesda Softworks\\Skyrim|Installed Path"]?.stringValue,
        )
        assertEquals(
            "English",
            byKey["HKLM|SOFTWARE\\Wow6432Node\\Bethesda Softworks\\Skyrim|Language"]?.stringValue,
        )
        // %CDKEY% must be skipped rather than written literally.
        assertEquals(null, byKey["HKLM|SOFTWARE\\Wow6432Node\\Bethesda Softworks\\Skyrim|CDKey"])
        assertEquals(
            1,
            byKey["HKLM|SOFTWARE\\Wow6432Node\\Bethesda Softworks\\Skyrim|Installed"]?.dwordValue,
        )
        assertEquals(
            16,
            byKey["HKLM|SOFTWARE\\Wow6432Node\\Bethesda Softworks\\Skyrim|Flags"]?.dwordValue,
        )
        // Unescaped single backslashes before \t must not turn into tabs.
        assertEquals(
            """D:\Games\Skyrim\tools\bin""",
            byKey["HKCU|Software\\Studio\\TestGame|ToolsDir"]?.stringValue,
        )
        assertEquals(
            "enabled",
            byKey["HKCU|Software\\Studio\\TestGame|"]?.stringValue,
        )
    }

    @Test
    fun detectsRedistributablesFromRunProcess() {
        val vdf =
            """
            "InstallScript"
            {
                "Run Process"
                {
                    "DirectX"
                    {
                        "process 1" "%INSTALLDIR%\\_CommonRedist\\DirectX\\Jun2010\\DXSETUP.exe"
                        "command 1" "/silent"
                    }
                    "VCRedist 2019"
                    {
                        "process 1" "%INSTALLDIR%\\_CommonRedist\\vcredist\\2019\\VC_redist.x64.exe"
                        "command 1" "/install /quiet /norestart"
                    }
                    "VCRedist 2013"
                    {
                        "process 1" "%INSTALLDIR%\\redist\\vcredist_x64_2013.exe"
                    }
                    "VCRedist 2010"
                    {
                        "process 1" "%INSTALLDIR%\\redist\\vcredist_2010_x86.exe"
                    }
                }
            }
            """.trimIndent()

        val result = InstallScriptParser.parseText(vdf, """D:\Games\Demo""")
        assertEquals(
            listOf("directx_jun2010", "vcrun2022", "vcrun2013", "vcrun2010"),
            result.redistSlugs,
        )
    }

    @Test
    fun decodesUtf16LeInstallScriptFromDisk() {
        val gameDir = tmp.newFolder("game")
        val exeDir = File(gameDir, "bin").apply { mkdirs() }
        val script = File(gameDir, "22380_install.vdf")
        val content =
            """
            "InstallScript"
            {
                "Registry"
                {
                    "HKEY_LOCAL_MACHINE\SOFTWARE\Bethesda Softworks\FalloutNV"
                    {
                        "string"
                        {
                            "Installed Path" "%INSTALLDIR%"
                        }
                    }
                }
            }
            """.trimIndent()
        val utf16Bytes =
            byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + content.toByteArray(Charset.forName("UTF-16LE"))
        script.writeBytes(utf16Bytes)

        val result = InstallScriptParser.parseGameDir(gameDir, exeDir, """D:\Games\FNV""")
        assertEquals(1, result.files.size)
        assertEquals(1, result.registryEntries.size)
        val entry = result.registryEntries.single()
        assertEquals(RegistryHive.HKLM, entry.hive)
        assertEquals("""SOFTWARE\Bethesda Softworks\FalloutNV""", entry.keyPath)
        assertEquals("""D:\Games\FNV""", entry.stringValue)
    }

    @Test
    fun emptyKeyBlockEmitsKeyOnlyPresenceEntry() {
        val vdf =
            """
            "InstallScript"
            {
                "Registry"
                {
                    "HKEY_CURRENT_USER\Software\Indies\PresenceFlag"
                    {
                    }
                }
            }
            """.trimIndent()

        val result = InstallScriptParser.parseText(vdf, """D:\Games\Flag""")
        assertEquals(1, result.registryEntries.size)
        val entry = result.registryEntries.single()
        assertEquals(RegistryHive.HKCU, entry.hive)
        assertEquals("""Software\Indies\PresenceFlag""", entry.keyPath)
        assertTrue(entry.valueName == null && entry.stringValue == null && entry.dwordValue == null)
    }
}
