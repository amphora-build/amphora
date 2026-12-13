package build.amphora.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionHintsTest {
    @Test
    fun extractsMissingImportDllName() {
        val log =
            """
            0024:err:module:import_dll Library vcruntime140_1.dll (which is needed by L"D:\\game.exe") not found
            0024:err:module:loader_init Importing dlls for L"D:\\game.exe" failed, status c0000135
            """.trimIndent()
        assertEquals("vcruntime140_1.dll", SessionHints.extractMissingDll(log))
    }

    @Test
    fun extractsMissingForwardedExportModule() {
        val log =
            """
            00f0:err:module:find_forwarded_export module not found for forward 'icuuc68.u_strToLower_68' used by L"C:\\windows\\system32\\icu.dll"
            """.trimIndent()
        assertEquals("icuuc68.dll", SessionHints.extractMissingDll(log))
    }

    @Test
    fun ignoresDbgcoreCrashDumpForwardAndExtractsRealMissingDll() {
        val dbgcoreOnly =
            "02a4:err:module:find_forwarded_export module not found for forward 'dbgcore.MiniDumpWriteDump' " +
                "used by L\"D:\\\\Game\\\\dbghelp.dll\""
        assertNull(SessionHints.extractMissingDll(dbgcoreOnly))

        val dbgcoreThenReal =
            """
            $dbgcoreOnly
            0024:err:module:import_dll Library vcruntime140.dll (which is needed by L"D:\\game.exe") not found
            """.trimIndent()
        assertEquals("vcruntime140.dll", SessionHints.extractMissingDll(dbgcoreThenReal))
    }

    @Test
    fun returnsNullWhenNoMissingDllLinePresent() {
        assertNull(SessionHints.extractMissingDll("amphora: desktop 1280x720\nwine exited with code 0"))
    }

    @Test
    fun extractsOemCpuCapHintWhenCoolAndSeverelyCapped() {
        val log =
            """
            amphora: session ended after 120s (pid 4242 gone)
            amphora: cpu-cap-summary: policy0=1785/3532MHz(51%) policy6=1958/4320MHz(45%) prime=45% primeKhz=1958400/4320000 oemCapped=true thermal=NONE
            """.trimIndent()
        assertEquals(CpuCapHint(45, "1.96", "4.32"), SessionHints.extractOemCpuCap(log))
    }

    @Test
    fun ignoresCpuCapSummaryWhenNotOemCappedOrAboveThreshold() {
        val thermal =
            "amphora: cpu-cap-summary: policy6=1958/4320MHz(45%) " +
                "prime=45% primeKhz=1958400/4320000 oemCapped=false thermal=MODERATE"
        assertNull(SessionHints.extractOemCpuCap(thermal))

        val uncapped =
            "amphora: cpu-cap-summary: policy6=4320/4320MHz(100%) " +
                "prime=100% primeKhz=4320000/4320000 oemCapped=false thermal=NONE"
        assertNull(SessionHints.extractOemCpuCap(uncapped))
    }
}
