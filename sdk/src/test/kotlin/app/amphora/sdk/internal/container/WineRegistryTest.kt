package app.amphora.sdk.internal.container

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WineRegistryTest {
    @Test
    fun `parse reads the preamble, sections, options, and every value form`() {
        val file =
            WineRegistry.parse(
                """
                |WINE REGISTRY Version 2
                |;; All keys relative to \\Machine
                |
                |#arch=win64
                |[Software\\Wine] 1700000000
                |#time=1dc9a1c8a2c3bb0
                |#class="some class"
                |"Version"="11.0"
                |@="the default"
                |"Count"=dword:0000002a
                |"Binary"=hex:de,ad,be,ef
                |"Data"=hex(25):01,02,03
                |"Path"=str(2):"%SystemRoot%\\inf"
                |"Multi"=str(7):"one\0two"
                |"Names"=str:"plain"
                |
                """.trimMargin(),
            )

        assertEquals(
            listOf("WINE REGISTRY Version 2", ";; All keys relative to \\\\Machine", "", "#arch=win64"),
            file.preamble,
        )
        val section = section(file, "Software\\Wine")!!
        assertEquals(listOf("Software", "Wine"), section.components)
        assertEquals(1700000000L, section.stamp)
        assertEquals(listOf("#time=1dc9a1c8a2c3bb0", "#class=\"some class\""), section.options)
        assertEquals(sz("11.0"), value(section, "Version"))
        assertEquals(sz("the default"), value(section, ""))
        assertEquals(dword(0x2a), value(section, "Count"))
        assertEquals(hex(3, 0xde, 0xad, 0xbe, 0xef), value(section, "Binary"))
        assertEquals(hex(0x25, 0x01, 0x02, 0x03), value(section, "Data"))
        assertEquals(expandSz("%SystemRoot%\\inf"), value(section, "Path"))
        assertEquals(multiSz("one\u0000two"), value(section, "Multi"))
        assertEquals(sz("plain"), value(section, "Names"))
    }

    @Test
    fun `parse resolves escapes in names, strings, and section paths`() {
        val file =
            WineRegistry.parse(
                """
                |WINE REGISTRY Version 2
                |[Software\\Vendor\\A \"Quoted\" Key] 1
                |"Serial \"Key\""="C:\\Games\\SF6"
                |"Hex"="\x41\x0042\q"
                |"Octal"="a\0b\101"
                |"Newline"="a\nb"
                |
                """.trimMargin(),
            )

        val section = section(file, "Software\\Vendor\\A \"Quoted\" Key")!!
        assertEquals("C:\\Games\\SF6", stringOf(value(section, "Serial \"Key\"")))
        assertEquals("ABq", stringOf(value(section, "Hex")))
        assertEquals("a\u0000bA", stringOf(value(section, "Octal")))
        assertEquals("a\nb", stringOf(value(section, "Newline")))
    }

    @Test
    fun `parse folds hex continuations, skips malformed lines, and merges repeated sections`() {
        val file =
            WineRegistry.parse(
                """
                |WINE REGISTRY Version 2
                |[Software\\Capcom\\SF6] 1
                |"Blob"=hex:01,02,03,\
                |  04,05,06,\
                |07
                |"Big"=hex(7):25,00,53,\
                |  00,00,00
                |"broken"="unterminated
                |not a line at all
                |[SOFTWARE\\CAPCOM\\sf6] 2
                |"Later"="yes"
                |
                """.trimMargin(),
            )

        val sections = file.sections
        assertEquals(1, sections.size)
        val section = section(file, "software\\capcom\\SF6")!!
        assertEquals("the second header merges into the first section", 1L, section.stamp)
        assertEquals(hex(3, 1, 2, 3, 4, 5, 6, 7), value(section, "Blob"))
        assertEquals(hex(7, 0x25, 0, 0x53, 0, 0, 0), value(section, "Big"))
        assertNull(value(section, "broken"))
        assertEquals(sz("yes"), value(section, "Later"))
    }

    @Test
    fun `value names match case-insensitively and the later one wins`() {
        val file =
            WineRegistry.parse(
                """
                |WINE REGISTRY Version 2
                |[Software\\Capcom] 1
                |"Mode"="first"
                |"MODE"="second"
                |
                """.trimMargin(),
            )

        val section = section(file, "Software\\Capcom")!!
        assertEquals(1, section.values.size)
        assertEquals("the later value keeps the later name", "MODE", section.values["mode"]!!.name)
        assertEquals(sz("second"), value(section, "mode"))
    }

    @Test
    fun `a file without the version header is not a registry`() {
        assertThrows(WineRegistry.FormatException::class.java) { WineRegistry.parse("REGEDIT4\n") }
        assertThrows(WineRegistry.FormatException::class.java) { WineRegistry.parse("garbage") }
        assertThrows(WineRegistry.FormatException::class.java) { WineRegistry.parse("") }
    }

    @Test
    fun `eligibility covers Software vendor keys but never Wine, OS, or recipe subtrees`() {
        val eligible =
            listOf(
                "Software",
                "Software\\Capcom\\SF6",
                "Software\\Microsoft\\Xbox\\Games",
                "Software\\Wow6432Node\\Unigine\\Heaven",
            )
        val excluded =
            listOf(
                "Software\\Wine",
                "Software\\Wine\\Drivers",
                "Software\\Classes",
                "Software\\Classes\\CLSID\\{abc}",
                "Software\\Microsoft\\Windows NT\\CurrentVersion",
                "Software\\Microsoft\\Windows NT\\CurrentVersion\\ProfileList",
                "Software\\Microsoft\\Windows\\CurrentVersion\\Fonts",
                "Software\\Microsoft\\Windows\\CurrentVersion\\FontSubstitutes",
                "Software\\Microsoft\\Windows\\CurrentVersion\\ThemeManager",
                "Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\Shell Folders",
                "Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\User Shell Folders",
                "Software\\Microsoft\\Windows\\CurrentVersion\\Installer",
                "Software\\Microsoft\\Windows\\CurrentVersion\\Installer\\Products\\{abc}",
                "Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall",
                "Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\MyGame",
                "Software\\Microsoft\\Windows\\CurrentVersion\\SharedDLLs",
                "Software\\Microsoft\\.NETFramework",
                "Software\\Microsoft\\.NETFramework\\v4.0.30319",
                "Software\\Microsoft\\NET Framework Setup",
                "Software\\Microsoft\\NET Framework Setup\\NDP\\v4",
                "Software\\Microsoft\\XNA\\Framework",
                "Software\\Mono",
                "Software\\Mono\\mono",
                "Software\\Microsoft\\Direct3D",
                "Software\\Microsoft\\DirectX",
                "Software\\Khronos",
                "Software\\Policies",
                "Software\\RegisteredApplications",
                "Software\\Clients",
                "Software\\ODBC",
                "Software\\Wow6432Node\\Wine",
                "Software\\Wow6432Node\\Classes",
                "Software\\Wow6432Node\\Microsoft\\Windows NT\\CurrentVersion",
                "Software\\Wow6432Node\\Microsoft\\Windows\\CurrentVersion\\Installer\\Products\\{abc}",
                "Software\\Wow6432Node\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\MyGame",
                "Software\\Wow6432Node\\Microsoft\\.NETFramework",
                "Software\\Wow6432Node\\Microsoft\\XNA\\Framework",
                "Software\\Wow6432Node\\Mono",
                "System\\CurrentControlSet",
                "Environment",
                "Control Panel\\Desktop",
            )
        for (path in eligible) assertTrue(path, WineRegistry.isEligible(path.split("\\")))
        for (path in excluded) assertFalse(path, WineRegistry.isEligible(path.split("\\")))
    }

    @Test
    fun `diff carries added and modified values only, and never Wine or OS keys`() {
        val baseline =
            WineRegistry.parse(
                """
                |WINE REGISTRY Version 2
                |[Software\\Wine] 1
                |"Version"="11.0"
                |[Software\\Capcom\\SF6] 1
                |"Renderer"="dx11"
                |"Language"="en"
                |[Software\\Microsoft\\Windows NT\\CurrentVersion] 1
                |"ProductName"="Windows"
                |
                """.trimMargin(),
            )
        val current =
            WineRegistry.parse(
                """
                |WINE REGISTRY Version 2
                |[Software\\Wine] 2
                |"Version"="11.0-patched"
                |[Software\\Capcom\\SF6] 2
                |"Renderer"="vulkan"
                |"Language"="en"
                |"Installed"="yes"
                |@="1.0.7"
                |[Software\\Bethesda\\Starfield] 2
                |"Profile"=dword:00000003
                |[Software\\Microsoft\\Windows NT\\CurrentVersion] 2
                |"ProductName"="Hacked"
                |[Software\\Classes\\CLSID\\{abc}] 2
                |@="noise"
                |[System\\CurrentControlSet] 2
                |"X"="y"
                |
                """.trimMargin(),
            )

        val patch = WineRegistry.diff(WineRegistry.scopeOf(baseline), current)

        assertEquals(2, patch.sections.size)
        val sf6 = patch.sections[0]
        assertEquals(listOf("Software", "Capcom", "SF6"), sf6.components)
        assertEquals(setOf("Renderer", "Installed", ""), sf6.values.values.mapTo(HashSet()) { it.name })
        assertEquals(sz("vulkan"), value(sf6, "renderer"))
        assertEquals(sz("yes"), value(sf6, "installed"))
        assertEquals(sz("1.0.7"), value(sf6, ""))
        assertNull("unchanged values are not carried", value(sf6, "language"))
        val starfield = patch.sections[1]
        assertEquals(listOf("Software", "Bethesda", "Starfield"), starfield.components)
        assertEquals(dword(3), value(starfield, "Profile"))
    }

    @Test
    fun `diff never carries MSI, NET, XNA or Mono state, only vendor keys`() {
        val baseline =
            WineRegistry.parse(
                """
                |WINE REGISTRY Version 2
                |[Software\\Capcom\\SF6] 1
                |"Renderer"="dx11"
                |
                """.trimMargin(),
            )
        // What a stale prefix looks like after winemono-support.msi ran in it,
        // plus the game's own writes; a rebuilt prefix re-runs the MSI, so its
        // product state must not be replayed over gone files.
        val current =
            WineRegistry.parse(
                """
                |WINE REGISTRY Version 2
                |[Software\\Capcom\\SF6] 2
                |"Renderer"="vulkan"
                |[Software\\Capcom\\DMC5] 2
                |"Serial"="ABCD-1234"
                |[Software\\Microsoft\\Windows\\CurrentVersion\\Installer\\Products\\{mono}] 2
                |"ProductName"="Wine Mono Support"
                |[Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\{mono}] 2
                |"DisplayName"="Wine Mono Support"
                |[Software\\Microsoft\\Windows\\CurrentVersion\\SharedDLLs] 2
                |"C:\\windows\\mono\\mono-2.0\\support\\winemono-support.msi"=dword:00000001
                |[Software\\Microsoft\\.NETFramework] 2
                |"InstallRoot"="C:\\windows\\Microsoft.NET\\Framework\\"
                |[Software\\Microsoft\\NET Framework Setup\\NDP\\v4\\Full] 2
                |"Install"=dword:00000001
                |[Software\\Microsoft\\XNA\\Framework] 2
                |"Installed"="1"
                |[Software\\Mono] 2
                |"x"="y"
                |[Software\\Wow6432Node\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\{mono}] 2
                |"DisplayName"="Wine Mono Support"
                |[Software\\Wow6432Node\\Unigine\\Heaven] 2
                |"Preset"="high"
                |
                """.trimMargin(),
            )

        val patch = WineRegistry.diff(WineRegistry.scopeOf(baseline), current)

        assertEquals(
            listOf(
                "software\\capcom\\sf6",
                "software\\capcom\\dmc5",
                "software\\wow6432node\\unigine\\heaven",
            ),
            patch.sections.map { it.components.joinToString("\\").lowercase() },
        )
        assertEquals(sz("vulkan"), value(patch.sections[0], "renderer"))
        assertEquals(sz("ABCD-1234"), value(patch.sections[1], "serial"))
        assertEquals(sz("high"), value(patch.sections[2], "preset"))
    }

    @Test
    fun `fallback keeps vendor sections absent from the new template, no Microsoft or template noise`() {
        val newTemplate =
            WineRegistry.parse(
                """
                |WINE REGISTRY Version 2
                |[Software\\Capcom\\SF6] 3
                |"Renderer"="dx12"
                |[Software\\Microsoft\\Windows NT\\CurrentVersion] 3
                |"ProductName"="Windows"
                |[Software\\Wine] 3
                |"Version"="12.0"
                |
                """.trimMargin(),
            )
        val oldCurrent =
            WineRegistry.parse(
                """
                |WINE REGISTRY Version 2
                |[Software\\Capcom\\SF6] 1
                |"Renderer"="vulkan"
                |"Installed"="yes"
                |[Software\\Capcom\\SF6\\DLC] 1
                |"Id"=dword:0000002a
                |[Software\\Wow6432Node\\Unigine\\Heaven] 1
                |"Preset"="high"
                |[Software\\Microsoft\\Xbox\\Games] 1
                |"Id"="1"
                |[Software\\Microsoft\\Windows NT\\CurrentVersion] 1
                |"ProductName"="Old"
                |[Software\\Wine\\Private] 1
                |"x"="y"
                |
                """.trimMargin(),
            )

        val patch = WineRegistry.diffFallback(newTemplate, oldCurrent)

        assertEquals(
            "sections in the new template, Microsoft vendors, and Wine keys are noise",
            listOf("software\\capcom\\sf6\\dlc", "software\\wow6432node\\unigine\\heaven"),
            patch.sections.map { it.components.joinToString("\\").lowercase() },
        )
        assertEquals(dword(0x2a), value(patch.sections[0], "id"))
        assertEquals(sz("high"), value(patch.sections[1], "preset"))
    }

    @Test
    fun `applying a patch merges sections in place and appends new ones as valid v2 text`() {
        val template =
            WineRegistry.parse(
                """
                |WINE REGISTRY Version 2
                |;; All keys relative to \\Machine
                |
                |#arch=win64
                |[Software\\Wine] 100
                |#time=1dc9a1c8a2c3bb0
                |"Version"="12.0"
                |[Software\\Capcom\\SF6] 100
                |"Renderer"="dx12"
                |"Language"="en"
                |
                """.trimMargin(),
            )
        val patch =
            WineRegistry.RegistryPatch(
                listOf(
                    patchSection("Software\\capcom\\SF6", "Renderer" to sz("vulkan"), "DLC" to sz("yes")),
                    patchSection("Software\\Bethesda\\Starfield", "profile" to dword(3)),
                ),
            )

        val text = WineRegistry.applyPatch(WineRegistry.emit(template), patch)
        val applied = WineRegistry.parse(text)

        assertEquals("the template's preamble is preserved", template.preamble, applied.preamble)
        val sf6 = section(applied, "software\\capcom\\sf6")!!
        assertEquals(sz("vulkan"), value(sf6, "renderer"))
        assertEquals(sz("yes"), value(sf6, "dlc"))
        assertEquals("the template's name casing stays", "Renderer", sf6.values["renderer"]!!.name)
        assertEquals(
            "values are updated in place, additions appended",
            listOf("renderer", "language", "dlc"),
            sf6.values.keys.toList(),
        )
        assertEquals(sz("en"), value(sf6, "language"))
        val starfield = section(applied, "Software\\Bethesda\\Starfield")!!
        assertEquals(dword(3), value(starfield, "profile"))
        assertEquals("a new section gets a #time", 1, starfield.options.size)
        assertTrue(starfield.options[0].startsWith("#time="))
        assertNotNull(starfield.stamp)
        val wine = section(applied, "Software\\Wine")!!
        assertEquals(sz("12.0"), value(wine, "version"))
        assertEquals(listOf("#time=1dc9a1c8a2c3bb0"), wine.options)
    }

    @Test
    fun `the baseline round-trips the eligible scope and rejects corruption`() {
        val file =
            WineRegistry.parse(
                """
                |WINE REGISTRY Version 2
                |[Software\\Wine] 1
                |"Version"="11.0"
                |[Software\\Capcom\\SF6] 1
                |"Renderer"="dx11"
                |@="default"
                |
                """.trimMargin(),
            )

        val json = WineRegistry.encodeBaseline(user = file, system = null)
        val baseline = WineRegistry.decodeBaseline(json)

        assertEquals(emptyMap<String, Any>(), baseline.system)
        val scope = baseline.scope(WineRegistry.REG_USER)!!
        assertEquals(setOf("software\\capcom\\sf6"), scope.keys)
        assertEquals(mapOf("renderer" to sz("dx11"), "" to sz("default")), scope["software\\capcom\\sf6"])
        assertNull(baseline.scope("userdef.reg"))

        assertThrows(WineRegistry.FormatException::class.java) { WineRegistry.decodeBaseline("{corrupt") }
        assertThrows(WineRegistry.FormatException::class.java) {
            WineRegistry.decodeBaseline("""{"format":2,"user":{},"system":{}}""")
        }
        assertThrows(WineRegistry.FormatException::class.java) {
            WineRegistry.decodeBaseline("""{"format":1,"user":{"s":{"n":"bad"}},"system":{}}""")
        }
    }

    @Test
    fun `emit produces what wineserver produces`() {
        val text =
            """
            |WINE REGISTRY Version 2
            |;; All keys relative to \\Machine
            |
            |#arch=win64
            |[Software\\Capcom\\SF6] 1700000000
            |#time=1dc9a1c8a2c3bb0
            |"InstallDir"="D:\\Games\\SF6"
            |@="default"
            |"Count"=dword:0000002a
            |"Path"=str(2):"%SystemRoot%\\inf"
            |"Blob"=hex:01,02,03,04,05,06,07,08,09,0a,0b,0c,0d,0e,0f,10,11,12,13,14,15,16,17,\
            |  18,19,1a
            |
            """.trimMargin()

        val reparsed = WineRegistry.parse(WineRegistry.emit(WineRegistry.parse(text)))
        val section = section(reparsed, "Software\\Capcom\\SF6")!!
        assertEquals(sz("D:\\Games\\SF6"), value(section, "installdir"))
        assertEquals(dword(0x2a), value(section, "count"))
        assertEquals(expandSz("%SystemRoot%\\inf"), value(section, "path"))
        assertEquals(hex(3, *(1..0x1a).toList().toIntArray()), value(section, "blob"))
    }

    private fun patchSection(path: String, vararg values: Pair<String, WineRegistry.RegistryValue>) =
        WineRegistry.RegistrySection(
            path.split("\\"),
            null,
            ArrayList(),
            LinkedHashMap(
                values.associate { (name, value) -> name.lowercase() to WineRegistry.NamedValue(name, value) },
            ),
        )

    private fun section(file: WineRegistry.RegistryFile, path: String) =
        file.sections.find { it.components.joinToString("\\").equals(path, ignoreCase = true) }

    private fun value(section: WineRegistry.RegistrySection?, name: String) =
        section?.values?.get(name.lowercase())?.value

    /** The decoded text of a string-typed value, without its trailing NUL. */
    private fun stringOf(value: WineRegistry.RegistryValue?): String? =
        value?.data?.toString(Charsets.UTF_16LE)?.removeSuffix("\u0000")

    private fun sz(text: String) = WineRegistry.RegistryValue(1, (text + "\u0000").toByteArray(Charsets.UTF_16LE))

    private fun expandSz(text: String) = WineRegistry.RegistryValue(2, (text + "\u0000").toByteArray(Charsets.UTF_16LE))

    private fun multiSz(text: String) = WineRegistry.RegistryValue(7, (text + "\u0000").toByteArray(Charsets.UTF_16LE))

    private fun dword(value: Long) = WineRegistry.RegistryValue(
        4,
        byteArrayOf(
            (value and 0xff).toByte(),
            ((value shr 8) and 0xff).toByte(),
            ((value shr 16) and 0xff).toByte(),
            ((value shr 24) and 0xff).toByte(),
        ),
    )

    private fun hex(type: Int, vararg bytes: Int) =
        WineRegistry.RegistryValue(type, ByteArray(bytes.size) { bytes[it].toByte() })
}
