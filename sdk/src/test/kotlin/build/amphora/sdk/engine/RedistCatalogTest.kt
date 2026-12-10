package build.amphora.sdk.engine

import build.amphora.sdk.library.PeArch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RedistCatalogTest {
    @Test
    fun `matches VC++ 2015-2022, 2013, 2010 DLLs by architecture`() {
        assertEquals(RedistCatalog.VC2022_X64, RedistCatalog.matchDll("vcruntime140_1.dll", PeArch.X64))
        assertEquals(RedistCatalog.VC2022_X86, RedistCatalog.matchDll("msvcp140.dll", PeArch.X86))
        assertEquals(RedistCatalog.VC2022_X64, RedistCatalog.matchDll("MFC140U.DLL", PeArch.Arm64ec))
        assertEquals(RedistCatalog.VC2013_X64, RedistCatalog.matchDll("msvcr120.dll", PeArch.X64))
        assertEquals(RedistCatalog.VC2013_X86, RedistCatalog.matchDll("msvcp120.dll", PeArch.X86))
        assertEquals(RedistCatalog.VC2010_X64, RedistCatalog.matchDll("msvcr100.dll", PeArch.X64))
        assertEquals(RedistCatalog.VC2010_X86, RedistCatalog.matchDll("msvcp100.dll", PeArch.X86))
    }

    @Test
    fun `matches DirectX June 2010 DLLs across d3dx, d3dcompiler_43, xinput, and xaudio`() {
        assertEquals(RedistCatalog.DIRECTX_JUN2010, RedistCatalog.matchDll("d3dx9_43.dll"))
        assertEquals(RedistCatalog.DIRECTX_JUN2010, RedistCatalog.matchDll("d3dcompiler_43.dll"))
        assertEquals(RedistCatalog.DIRECTX_JUN2010, RedistCatalog.matchDll("xinput1_3.dll"))
        assertEquals(RedistCatalog.DIRECTX_JUN2010, RedistCatalog.matchDll("xaudio2_7.dll"))
        assertEquals(RedistCatalog.DIRECTX_JUN2010, RedistCatalog.matchDll("xactengine3_7.dll"))
        assertEquals(RedistCatalog.D3DCOMPILER_47_X64, RedistCatalog.matchDll("d3dcompiler_47.dll", PeArch.X64))
        assertEquals(RedistCatalog.D3DCOMPILER_47_X86, RedistCatalog.matchDll("d3dcompiler_47.dll", PeArch.X86))
        assertNull(RedistCatalog.matchDll("custom_game_engine.dll"))
    }

    @Test
    fun `maps fixes addon slugs cleanly and pins valid HTTPS + SHA-256 metadata`() {
        assertEquals(RedistCatalog.VC2022_X64, RedistCatalog.forAddonSlug("vcrun2019", PeArch.X64))
        assertEquals(RedistCatalog.VC2022_X86, RedistCatalog.forAddonSlug("vcrun2022", PeArch.X86))
        assertEquals(RedistCatalog.DIRECTX_JUN2010, RedistCatalog.forAddonSlug("d3dx9_43", PeArch.X86))
        assertEquals(RedistCatalog.D3DCOMPILER_47_X64, RedistCatalog.forAddonSlug("d3dcompiler_47", PeArch.X64))
        assertEquals(RedistCatalog.D3DCOMPILER_47_X86, RedistCatalog.forAddonSlug("d3dcompiler_47", PeArch.X86))
        val shaRe = Regex("^[0-9a-f]{64}$")
        for (pack in RedistCatalog.all) {
            assertTrue(pack.id, pack.url.startsWith("https://"))
            assertTrue(pack.id, pack.size > 0L)
            assertTrue(pack.id, shaRe.matches(pack.sha256))
        }
    }
}
