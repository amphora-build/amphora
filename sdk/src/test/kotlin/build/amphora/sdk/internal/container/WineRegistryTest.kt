package build.amphora.sdk.internal.container

import build.amphora.sdk.internal.container.WineRegistry.RegistryFile
import build.amphora.sdk.internal.container.WineRegistry.RegistryPatch
import build.amphora.sdk.internal.container.WineRegistry.RegistrySection
import build.amphora.sdk.internal.container.WineRegistry.RegistryValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WineRegistryTest {
    // ----- parse -----

    @Test
    fun `parse reads the preamble, sections, options, and every value form`() {
        val file = WineRegistry.parse(
            """
            |WINE REGISTRY Version 2
            |;; All keys relative to \\Machine
            |
            |#arch=win64
            |
            |[Software\\Vendor\\Game] 1700000000
            |#time=1dc9a1c8a2c3bb0
            |#class="some class"
            |"Version"="11.0"
            |@="the default"
            |"Count"=dword:0000002a
            |"Max"=dword:ffffffff
            |"Binary"=hex:de,ad,be,ef
            |"Empty"=hex:
            |"Data"=hex(25):01,02,03
            |"Path"=str(2):"%SystemRoot%\\inf"
            |"Multi"=str(7):"one\0two\0"
            |"Names"=str:"plain"
            |  "Indented" = "spaces around ="
            |
            """.trimMargin(),
        )

        assertEquals(
            listOf("WINE REGISTRY Version 2", ";; All keys relative to \\\\Machine", "", "#arch=win64"),
            file.preamble,
        )
        val section = section(file, "Software\\Vendor\\Game")!!
        assertEquals(listOf("Software", "Vendor", "Game"), section.components)
        assertEquals(1700000000L, section.stamp)
        assertEquals(listOf("#time=1dc9a1c8a2c3bb0", "#class=\"some class\""), section.options)
        assertEquals(sz("11.0"), value(section, "Version"))
        assertEquals(sz("the default"), value(section, ""))
        assertEquals(dword(0x2a), value(section, "count"))
        assertEquals(hex(4, 0xff, 0xff, 0xff, 0xff), value(section, "max"))
        assertEquals(hex(3, 0xde, 0xad, 0xbe, 0xef), value(section, "Binary"))
        assertEquals(hex(3), value(section, "Empty"))
        assertEquals(hex(0x25, 1, 2, 3), value(section, "Data"))
        assertEquals(string(2, "%SystemRoot%\\inf"), value(section, "Path"))
        assertEquals("REG_MULTI_SZ keeps Windows' double NUL", string(7, "one\u0000two\u0000"), value(section, "Multi"))
        assertEquals(sz("plain"), value(section, "Names"))
        assertEquals(sz("spaces around ="), value(section, "indented"))
        assertEquals("original casing is kept", "Version", section.values["version"]!!.name)
    }

    @Test
    fun `parse resolves every parse_strW escape to raw UTF-16 code units`() {
        val file = WineRegistry.parse(
            """
            |WINE REGISTRY Version 2
            |[Software\\A \"Quoted\" \[Key\]\\caf\xe9] 1
            |"Ctl"="\a\b\e\f\n\r\t\v"
            |"Hex"="\x263a|\x00e9a|\x1F600|\xq"
            |"Octal"="\0|\033|\1234|\8"
            |"Lone"="\xd800\xdc00|\xdfff"
            |"Name \"with\" quotes"="a\\b\"c\q"
            """.trimMargin() + "\n\"Utf8\"=\"caf\u00e9 \ud83d\ude00\"",
        )

        val section = file.sections.single()
        assertEquals(listOf("Software", "A \"Quoted\" [Key]", "caf\u00e9"), section.components)
        assertEquals(sz("\u0007\b\u001b\u000c\n\r\t\u000b"), value(section, "Ctl"))
        assertEquals("\\x takes at most 4 digits", sz("\u263a|\u00e9a|\u1f600|xq"), value(section, "Hex"))
        assertEquals("octal takes at most 3 digits", sz("\u0000|\u001b|\u00534|8"), value(section, "Octal"))
        assertEquals("surrogates are code units, paired or not", sz("\ud800\udc00|\udfff"), value(section, "Lone"))
        assertEquals(sz("a\\b\"cq"), value(section, "name \"with\" quotes"))
        assertEquals(sz("caf\u00e9 \ud83d\ude00"), value(section, "Utf8"))
    }

    @Test
    fun `parse joins hex continuations and ignores text after the backslash`() {
        val file = WineRegistry.parse(
            "WINE REGISTRY Version 2\n[Software\\\\V] 1\n" +
                "\"Blob\"=hex:01,02, \\ trailing junk\n" +
                "   03 , 04,\\\n" +
                "\t05\n" +
                "\"Spaced\"=hex: 0a , 0b\n" +
                "\"Bad\"=hex:01,\\\n",
        )

        val section = file.sections.single()
        assertEquals(hex(3, 1, 2, 3, 4, 5), value(section, "Blob"))
        assertEquals("parse_hex skips no space before the first byte", hex(0), value(section, "Spaced"))
        assertEquals("a continuation at EOF is malformed", hex(0), value(section, "Bad"))
    }

    @Test
    fun `malformed lines are dropped or kept as REG_NONE exactly like load_value`() {
        val file = WineRegistry.parse(
            """
            |WINE REGISTRY Version 2
            |"Orphan"="value before any key"
            |[Software\\V] 1
            |garbage line
            |"NoEquals" "x"
            |"Unclosed=dword:1
            |"BadType"=str(1):"x"
            |"Unterminated"="abc
            |"TooBig"=hex:100
            |"BadHex"=hex(zz):01
            |"TypeOnly"=hex():01
            |"NoDigits"=dword:
            |"Ok"=dword:1
            """.trimMargin(),
        )

        assertEquals(listOf("WINE REGISTRY Version 2"), file.preamble)
        val section = file.sections.single()
        assertEquals(
            "a bad name drops the line; bad data leaves the value as empty REG_NONE",
            listOf("badtype", "unterminated", "toobig", "badhex", "typeonly", "nodigits", "ok"),
            section.values.keys.toList(),
        )
        for (name in listOf(
            "BadType",
            "Unterminated",
            "TooBig",
            "BadHex",
        )) {
            assertEquals(name, hex(0), value(section, name))
        }
        assertEquals("strtoul reads no digits as type 0", hex(0, 1), value(section, "TypeOnly"))
        assertEquals("strtoul reads no digits as 0", dword(0), value(section, "NoDigits"))
        assertEquals(dword(1), value(section, "Ok"))
    }

    @Test
    fun `a malformed key mid-file swallows its lines and never pollutes the preamble`() {
        val file = WineRegistry.parse(
            """
            |WINE REGISTRY Version 2
            |#arch=win64
            |[Software\\Good] 1
            |"A"="1"
            |[Software\\Bad
            |;; stray comment
            |#time=1
            |#link
            |"B"="2"
            |
            |[Software\\Next] 2
            |"C"="3"
            """.trimMargin(),
        )

        assertEquals(listOf("WINE REGISTRY Version 2", "#arch=win64"), file.preamble)
        assertEquals(listOf("software\\good", "software\\next"), file.sections.map { it.key })
        val good = section(file, "Software\\Good")!!
        assertEquals(listOf("a"), good.values.keys.toList())
        assertEquals(emptyList<String>(), good.options)
    }

    @Test
    fun `repeated keys merge like load_key_option - first time, last class, one link`() {
        val file = WineRegistry.parse(
            """
            |WINE REGISTRY Version 2
            |[Software\\V\\K] 100
            |#time=1
            |#class="first"
            |#link
            |"A"="1"
            |"B"="1"
            |[software\\v\\k] 200
            |#time=2
            |#class="second"
            |#link
            |"a"="2"
            |"C"="3"
            """.trimMargin(),
        )

        val section = file.sections.single()
        assertEquals(listOf("Software", "V", "K"), section.components)
        assertEquals(100L, section.stamp)
        assertEquals(listOf("#time=1", "#link", "#class=\"second\""), section.options)
        assertEquals(listOf("a", "b", "c"), section.values.keys.toList())
        assertEquals("the later data replaces, the first name casing stays", sz("2"), value(section, "A"))
        assertEquals("A", section.values["a"]!!.name)
    }

    @Test
    fun `CRLF files parse, header included`() {
        val file = WineRegistry.parse(
            "WINE REGISTRY Version 2\r\n#arch=win64\r\n\r\n[Software\\\\V] 1\r\n\"A\"=hex:01,\\\r\n  02\r\n\"B\"=\"x\"\r\n",
        )

        assertEquals(listOf("WINE REGISTRY Version 2", "#arch=win64"), file.preamble)
        val section = file.sections.single()
        assertEquals(hex(3, 1, 2), value(section, "A"))
        assertEquals(sz("x"), value(section, "B"))
    }

    @Test
    fun `text without the exact version header is not a registry`() {
        for (text in listOf("", "garbage", "WINE REGISTRY Version 1\n", " WINE REGISTRY Version 2\n", "REGEDIT4\n")) {
            assertThrows(text, WineRegistry.FormatException::class.java) { WineRegistry.parse(text) }
        }
    }

    @Test
    fun `hex types at or above 0x80000000 stay unsigned`() {
        val text = "WINE REGISTRY Version 2\n\n[Software\\\\V] 1\n\"Big\"=hex(80000000):01,02\n\"Max\"=hex(ffffffff):\n"

        val section = WineRegistry.parse(text).sections.single()
        assertEquals(hex(0x80000000.toInt(), 1, 2), value(section, "Big"))
        assertEquals(hex(-1), value(section, "Max"))
        assertEquals(text, WineRegistry.emit(WineRegistry.parse(text)))
    }

    // ----- emit -----

    @Test
    fun `a file wineserver wrote round-trips byte for byte`() {
        val text = """
            |WINE REGISTRY Version 2
            |;; All keys relative to \\Machine
            |
            |#arch=win64
            |
            |[Software\\Classes\\Wow6432Node] 1700000000
            |#time=1dc9a1c8a2c3bb0
            |#link
            |"SymbolicLinkValue"=hex(6):5c,00,52,00,65,00,67,00,69,00,73,00,74,00,72,00,79,\
            |  00,5c,00,4d,00,61,00,63,00,68,00,69,00,6e,00,65,00,5c,00,53,00,6f,00,66,00,\
            |  74,00,77,00,61,00,72,00,65,00,5c,00,43,00,6c,00,61,00,73,00,73,00,65,00,73,\
            |  00,5c,00,57,00,6f,00,77,00,36,00,34,00,33,00,32,00,4e,00,6f,00,64,00,65,00
            |
            |[Software\\Vendor\\\[Brackets\]] 1700000000
            |#time=1dc9a1c8a2c3bb0
            |"[x]"="]"
            |
            |[Software\\Vendor\\Game] 1700000000
            |#time=1dc9a1c8a2c3bb0
            |#class="Game \"Class\""
            |@="default"
            |"Blob"=hex:00,01,02,03,04,05,06,07,08,09,0a,0b,0c,0d,0e,0f,10,11,12,13,14,15,\
            |  16,17,18,19,1a,1b,1c,1d,1e,1f,20,21,22,23,24,25,26,27
            |"Count"=dword:0000002a
            |"Esc"="tab\there \\ \"q\" caf\xe9 \x00e9a \1\0017 \e\xd800"
            |"Multi"=str(7):"one\0two\0"
            |"NotTerminated"=hex(1):41,00,42
            |"Path"=str(2):"%SystemRoot%\\inf"
            |"Short"=hex(4):01,02
            |
            |[Software\\Vendor\\Game\\Registered] 1700000000
            |#time=1dc9a1c8a2c3bb0
            |
        """.trimMargin()

        val file = WineRegistry.parse(text)
        assertEquals(text, WineRegistry.emit(file))
        assertTrue("an empty leaf key survives", section(file, "Software\\Vendor\\Game\\Registered")!!.values.isEmpty())
    }

    @Test
    fun `emit pads escapes only when the next char would extend them, like dump_strW`() {
        val section = RegistrySection(listOf("Software", "V"), 1)
        section.put("A", sz("\u00e9a\u00e9g\u0001" + "7\u0001x\u0000"))
        section.put("B", RegistryValue(7, utf16("a\u0000b\u0000\u0000")))

        val text = WineRegistry.emit(RegistryFile(listOf("WINE REGISTRY Version 2"), listOf(section)))
        assertEquals(
            "WINE REGISTRY Version 2\n\n[Software\\\\V] 1\n\"A\"=\"\\x00e9a\\xe9g\\0017\\1x\\0\"\n\"B\"=str(7):\"a\\0b\\0\"\n",
            text,
        )
        assertEquals(section.values, WineRegistry.parse(text).sections.single().values)
    }

    // ----- scope -----

    @Test
    fun `eligibility is Software vendors only, never Wine, OS, runtime or Microsoft subtrees`() {
        val eligible = listOf(
            "Software\\Capcom\\SF6",
            "software\\CAPCOM",
            "Software\\Wow6432Node\\Unigine\\Heaven",
            "Software\\Valve\\Steam\\Apps\\570",
            "Software\\Microsoft Studios\\Game",
            "Software\\Microsoft\\Microsoft Games\\Halo",
            "Software\\Wow6432Node\\Microsoft\\Microsoft Games\\Age of Empires",
        )
        val excluded = listOf(
            "Software",
            "Software\\Wow6432Node",
            "Software\\Wine\\Direct3D",
            "Software\\Classes\\CLSID\\{x}",
            "Software\\Policies\\Microsoft",
            "Software\\Clients\\Mail",
            "Software\\ODBC\\ODBC.INI",
            "Software\\Mono",
            "Software\\Khronos\\Vulkan\\Drivers",
            "Software\\Microsoft",
            "Software\\Microsoft\\Wow64\\x86",
            "Software\\Microsoft\\Windows\\CurrentVersion",
            "Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\{mono}",
            "Software\\Microsoft\\Windows NT\\CurrentVersion",
            "Software\\Microsoft\\Fusion",
            "Software\\Microsoft\\Cryptography",
            "Software\\Microsoft\\.NETFramework",
            "Software\\Microsoft\\XNA\\Framework",
            "Software\\Wow6432Node\\Microsoft\\Windows\\CurrentVersion",
            "Software\\Wow6432Node\\Wine",
            "System\\CurrentControlSet\\Services",
            "Environment",
            "Control Panel\\Desktop",
        )
        for (path in eligible) assertTrue(path, WineRegistry.isEligible(path.split("\\")))
        for (path in excluded) assertFalse(path, WineRegistry.isEligible(path.split("\\")))
    }

    @Test
    fun `the scope holds eligible keys, empty leaves included`() {
        val scope = WineRegistry.scopeOf(WineRegistry.parse(TEMPLATE))
        assertEquals(setOf("software\\capcom\\sf6", "software\\capcom\\sf6\\registered"), scope.keys)
        assertEquals(sz("dx11"), scope["software\\capcom\\sf6"]!!["renderer"])
        assertEquals(emptyMap<String, RegistryValue>(), scope["software\\capcom\\sf6\\registered"])
    }

    // ----- diff and replay -----

    @Test
    fun `diff carries added keys whole and changed values only, never deletions or excluded keys`() {
        val baseline = WineRegistry.scopeOf(WineRegistry.parse(TEMPLATE))
        val current = WineRegistry.parse(
            TEMPLATE +
                """
                |
                |[Software\\Capcom\\SF6] 1700000100
                |"Renderer"="vulkan"
                |"Serial"="ABCD"
                |
                |[Software\\Capcom\\DMC5] 1700000100
                |#time=1dc9a1c8a2c3bb0
                |#class="dmc"
                |"Installed"=dword:00000001
                |
                |[Software\\Capcom\\DMC5\\Activated] 1700000100
                |
                |[Software\\Classes\\Link] 1700000100
                |#link
                |"SymbolicLinkValue"=hex(6):41,00
                |
                |[Software\\Microsoft\\Wow64\\x86] 1700000100
                |"x"="y"
                |
                |[Software\\Microsoft\\Windows\\CurrentVersion\\Run] 1700000100
                |"Game"="game.exe"
                |
                |[Software\\Microsoft\\Microsoft Games\\Halo] 1700000100
                |"Serial"="H"
                |
                |[System\\Game] 1700000100
                |"x"="y"
                |
                """.trimMargin(),
        )

        val patch = WineRegistry.diff(baseline, current)

        assertEquals(
            listOf(
                "software\\capcom\\sf6",
                "software\\capcom\\dmc5",
                "software\\capcom\\dmc5\\activated",
                "software\\microsoft\\microsoft games\\halo",
            ),
            patch.sections.map { it.key },
        )
        val sf6 = patch.sections[0]
        assertEquals(
            "unchanged Texture is left to the new template",
            listOf("renderer", "serial"),
            sf6.values.keys.toList(),
        )
        val dmc5 = patch.sections[1]
        assertEquals(listOf("#time=1dc9a1c8a2c3bb0", "#class=\"dmc\""), dmc5.options)
        assertEquals(1700000100L, dmc5.stamp)
        assertTrue("an added empty leaf key is carried", patch.sections[2].values.isEmpty())
        assertEquals(4, patch.valueCount)

        val unchanged = WineRegistry.diff(baseline, WineRegistry.parse(TEMPLATE))
        assertTrue(unchanged.empty)
        val deleted = WineRegistry.parse("WINE REGISTRY Version 2\n")
        assertTrue("deleting template keys replays nothing", WineRegistry.diff(baseline, deleted).empty)
    }

    @Test
    fun `the fallback keeps eligible keys the new template lacks, whole`() {
        val old = WineRegistry.parse(
            TEMPLATE +
                """
                |
                |[Software\\Capcom\\SF6] 1700000100
                |"Serial"="lost without a baseline"
                |
                |[Software\\Capcom\\SF6\\DLC] 1700000100
                |#class="dlc"
                |"Id"=dword:0000002a
                |
                |[Software\\Capcom\\SF6\\DLC\\Owned] 1700000100
                |
                |[Software\\Microsoft\\Xbox\\Games] 1700000100
                |"Id"="1"
                |
                |[Software\\Wine\\Private] 1700000100
                |"x"="y"
                |
                """.trimMargin(),
        )

        val patch = WineRegistry.diffFallback(WineRegistry.parse(TEMPLATE), old)

        assertEquals(
            listOf("software\\capcom\\sf6\\dlc", "software\\capcom\\sf6\\dlc\\owned"),
            patch.sections.map {
                it.key
            },
        )
        assertEquals(listOf("#class=\"dlc\""), patch.sections[0].options)
        assertEquals(dword(0x2a), value(patch.sections[0], "id"))
    }

    @Test
    fun `preservedVcRuntimeSections keeps newer installed VC keys and never downgrades newer template`() {
        val oldSystem =
            WineRegistry.parse(
                """
                |WINE REGISTRY Version 2
                |
                |[Software\\Microsoft\\VisualStudio\\14.0\\VC\\Runtimes\\x64] 1700000100
                |"Installed"=dword:00000001
                |"Major"=dword:0000000e
                |"Minor"=dword:00000034
                |"Bld"=dword:000090a1
                |"Rbld"=dword:00000000
                |"Version"="v14.52.37025.00"
                |
                |[Software\\Microsoft\\VisualStudio\\14.0\\VC\\Runtimes\\arm64] 1700000100
                |"Installed"=dword:00000001
                |"Major"=dword:0000000e
                |"Minor"=dword:00000034
                |"Bld"=dword:000090a1
                |"Rbld"=dword:00000000
                |
                |[Software\\Microsoft\\VisualStudio\\14.0\\VC\\Runtimes\\x86] 1700000100
                |"Installed"=dword:00000001
                |"Major"=dword:0000000e
                |"Minor"=dword:00000028
                |"Bld"=dword:00008000
                |"Rbld"=dword:00000000
                |
                """.trimMargin(),
            )
        val newSystem =
            WineRegistry.parse(
                """
                |WINE REGISTRY Version 2
                |
                |[Software\\Microsoft\\VisualStudio\\14.0\\VC\\Runtimes\\x64] 1700000200
                |"Installed"=dword:00000001
                |"Major"=dword:0000000e
                |"Minor"=dword:0000002a
                |"Bld"=dword:00008681
                |"Rbld"=dword:00000000
                |
                |[Software\\Microsoft\\VisualStudio\\14.0\\VC\\Runtimes\\x86] 1700000200
                |"Installed"=dword:00000001
                |"Major"=dword:0000000e
                |"Minor"=dword:0000002a
                |"Bld"=dword:00008681
                |"Rbld"=dword:00000000
                |
                """.trimMargin(),
            )
        val preserved = WineRegistry.preservedVcRuntimeSections(oldSystem, newSystem)
        assertEquals(
            listOf(
                "software\\microsoft\\visualstudio\\14.0\\vc\\runtimes\\x64",
                "software\\microsoft\\visualstudio\\14.0\\vc\\runtimes\\arm64",
            ),
            preserved.map { it.key },
        )
    }

    @Test
    fun `applying a patch merges in place, appends new keys, and leaves the template untouched`() {
        val template = WineRegistry.parse(TEMPLATE)
        val sf6 =
            RegistrySection(listOf("software", "capcom", "sf6"), 5, arrayListOf("#time=5", "#class=\"c\"", "#link"))
        sf6.put("renderer", sz("vulkan"))
        sf6.put("Serial", sz("ABCD"))
        val dmc5 = RegistrySection(listOf("Software", "Capcom", "DMC5"), 1700000100, arrayListOf("#time=1", "#link"))
        dmc5.put("Installed", dword(1))
        val leaf = RegistrySection(listOf("Software", "Capcom", "DMC5", "Activated"), 1700000100)

        val merged = WineRegistry.applyPatch(template, RegistryPatch(listOf(sf6, dmc5, leaf)))
        val text = WineRegistry.emit(merged)
        val reparsed = WineRegistry.parse(text)

        assertEquals(template.preamble, reparsed.preamble)
        assertEquals(
            listOf(
                "software\\wine",
                "software\\capcom\\sf6",
                "software\\capcom\\sf6\\registered",
                "software\\capcom\\dmc5",
                "software\\capcom\\dmc5\\activated",
            ),
            reparsed.sections.map { it.key },
        )
        val mergedSf6 = section(reparsed, "Software\\Capcom\\SF6")!!
        assertEquals("the template's casing and stamp stay", listOf("Software", "Capcom", "SF6"), mergedSf6.components)
        assertEquals(1700000000L, mergedSf6.stamp)
        assertEquals(listOf("#time=1dc9a1c8a2c3bb0", "#class=\"c\"", "#link"), mergedSf6.options)
        assertEquals("Renderer", mergedSf6.values["renderer"]!!.name)
        assertEquals(sz("vulkan"), value(mergedSf6, "renderer"))
        assertEquals(sz("pack1"), value(mergedSf6, "texture"))
        assertEquals(sz("ABCD"), value(mergedSf6, "serial"))
        val newDmc5 = section(reparsed, "Software\\Capcom\\DMC5")!!
        assertEquals(1700000100L, newDmc5.stamp)
        assertEquals(listOf("#time=1", "#link"), newDmc5.options)
        assertTrue(section(reparsed, "Software\\Capcom\\DMC5\\Activated")!!.values.isEmpty())

        assertEquals("the template object is not modified", TEMPLATE, WineRegistry.emit(template))
        assertEquals(template, WineRegistry.applyPatch(template, RegistryPatch(emptyList())))
    }

    // ----- baseline -----

    @Test
    fun `the baseline round-trips the scope, and an unreadable file records null rather than empty`() {
        val file = WineRegistry.parse(
            TEMPLATE + "\n[Software\\\\Capcom\\\\Big] 1\n\"T\"=hex(80000000):ff\n",
        )
        val empty = WineRegistry.parse("WINE REGISTRY Version 2\n")

        val both = WineRegistry.decodeBaseline(WineRegistry.encodeBaseline(empty, file))
        assertEquals(WineRegistry.scopeOf(file), both.scope(WineRegistry.REG_SYSTEM))
        assertEquals("no eligible keys is an empty scope", emptyMap<String, Any>(), both.scope(WineRegistry.REG_USER))
        assertEquals(
            hex(0x80000000.toInt(), 0xff),
            both.scope(WineRegistry.REG_SYSTEM)!!["software\\capcom\\big"]!!["t"],
        )
        assertNull(both.scope("userdef.reg"))

        val partial = WineRegistry.decodeBaseline(WineRegistry.encodeBaseline(null, file))
        assertNull("an unreadable template means: fall back", partial.scope(WineRegistry.REG_USER))
        assertNotNull(partial.scope(WineRegistry.REG_SYSTEM))
    }

    @Test
    fun `an unusable baseline is rejected`() {
        val valid = WineRegistry.encodeBaseline(null, WineRegistry.parse(TEMPLATE))
        val corrupt = listOf(
            "{corrupt",
            "[]",
            """{"format":1,"user":{},"system":{}}""",
            """{"version":1,"system":{}}""",
            """{"version":2,"system":{"software\\v":{"a":"1"}}}""",
            """{"version":2,"system":{"software\\v":{"a":"x:00"}}}""",
            """{"version":2,"system":{"software\\v":{"a":"1:0"}}}""",
            """{"version":2,"system":{"software\\v":{"a":"1:zz"}}}""",
        )
        assertNotNull(WineRegistry.decodeBaseline(valid))
        for (text in corrupt) {
            assertThrows(text, WineRegistry.FormatException::class.java) { WineRegistry.decodeBaseline(text) }
        }
    }

    @Test
    fun `applyLaunchEntries skips empty value without creating empty section`() {
        val dir = java.nio.file.Files.createTempDirectory("amphora-reg-empty-entry").toFile()
        try {
            val userReg = java.io.File(dir, WineRegistry.REG_USER)
            userReg.writeText("WINE REGISTRY Version 2\n")
            val warnings =
                WineRegistry.applyLaunchEntries(
                    dir,
                    listOf(
                        build.amphora.sdk.session.LaunchRegistryEntry(
                            hive = build.amphora.sdk.session.RegistryHive.HKCU,
                            keyPath = "Software\\TestVendor\\EmptyVal",
                            valueName = "MissingData",
                        ),
                    ),
                )
            assertEquals(1, warnings.size)
            val parsed = WineRegistry.parse(userReg.readText())
            assertNull(section(parsed, "Software\\TestVendor\\EmptyVal"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `golden cross-platform diff emits byte-identical patch matching Rust amphora-mac`() {
        val templateReg =
            "WINE REGISTRY Version 2\n\n" +
                "[Software\\\\Wine\\\\Mac Driver] 1700000000\n" +
                "\"AllowSetGamma\"=\"N\"\n\n" +
                "[Software\\\\Studio\\\\Caf\\xe9] 1700000000\n" +
                "\"Flags\"=dword:0000002A\n" +
                "\"Volume\"=dword:00000050\n"
        val currentReg =
            "WINE REGISTRY Version 2\n\n" +
                "[Software\\\\Wine\\\\Mac Driver] 1700000001\n" +
                "\"AllowSetGamma\"=\"Y\"\n\n" +
                "[Software\\\\Studio\\\\Caf\\xe9] 1700000001\n" +
                "\"Flags\"=dword:0000002a\n" +
                "\"Volume\"=dword:00000064\n" +
                "\"Title\"=\"\\x4e2d\\x6587\\nLine2\\t\\a\\0010\\x00e9a\"\n" +
                "\"Blob\"=hex:00,01,02,03,04,05,06,07,08,09,0a,0b,0c,0d,0e,0f,10,11,12,13,14,15,\\\n" +
                "  16,17,18,19,1a,1b,1c,1d,1e,1f\n\n" +
                "[Software\\\\Microsoft\\\\Windows\\\\CurrentVersion] 1700000001\n" +
                "\"Hidden\"=\"nope\"\n\n" +
                "[Software\\\\Microsoft\\\\Microsoft Games\\\\Halo] 1700000001\n" +
                "@=\"ok\"\n"
        val expectedPatch =
            "WINE REGISTRY Version 2\n\n" +
                "[Software\\\\Studio\\\\Caf\\xe9] 1700000001\n" +
                "\"Volume\"=dword:00000064\n" +
                "\"Title\"=\"\\x4e2d\\x6587\\nLine2\\t\\a\\0010\\x00e9a\"\n" +
                "\"Blob\"=hex:00,01,02,03,04,05,06,07,08,09,0a,0b,0c,0d,0e,0f,10,11,12,13,14,15,\\\n" +
                "  16,17,18,19,1a,1b,1c,1d,1e,1f\n\n" +
                "[Software\\\\Microsoft\\\\Microsoft Games\\\\Halo] 1700000001\n" +
                "@=\"ok\"\n"

        val baseline = WineRegistry.scopeOf(WineRegistry.parse(templateReg))
        val patch = WineRegistry.diff(baseline, WineRegistry.parse(currentReg))
        assertEquals(expectedPatch, WineRegistry.emitPatch(patch))
    }

    private fun section(file: RegistryFile, path: String) =
        file.sections.find { it.components.joinToString("\\").equals(path, ignoreCase = true) }

    private fun value(section: RegistrySection?, name: String) = section?.values?.get(name.lowercase())?.value

    /** UTF-16LE that keeps unpaired surrogates (`String.toByteArray` would replace them). */
    private fun utf16(text: String) = ByteArray(text.length * 2) { (text[it / 2].code shr (8 * (it % 2))).toByte() }

    private fun string(type: Int, text: String) = RegistryValue(type, utf16(text + "\u0000"))

    private fun sz(text: String) = string(1, text)

    private fun dword(value: Int) = RegistryValue(4, ByteArray(4) { (value shr (8 * it)).toByte() })

    private fun hex(type: Int, vararg bytes: Int) = RegistryValue(type, ByteArray(bytes.size) { bytes[it].toByte() })

    private companion object {
        val TEMPLATE = """
            |WINE REGISTRY Version 2
            |;; All keys relative to \\Machine
            |
            |#arch=win64
            |
            |[Software\\Wine] 1700000000
            |#time=1dc9a1c8a2c3bb0
            |"Version"="11.0"
            |
            |[Software\\Capcom\\SF6] 1700000000
            |#time=1dc9a1c8a2c3bb0
            |"Renderer"="dx11"
            |"Texture"="pack1"
            |
            |[Software\\Capcom\\SF6\\Registered] 1700000000
            |#time=1dc9a1c8a2c3bb0
            |
        """.trimMargin()
    }
}
