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
    fun returnsNullWhenNoMissingDllLinePresent() {
        assertNull(SessionHints.extractMissingDll("amphora: desktop 1280x720\nwine exited with code 0"))
    }
}
