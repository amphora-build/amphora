package build.amphora.sdk.internal.driver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RenderInfoTest {
    @Test
    fun `decodes the driver's api, layer and version codes`() {
        // enum render_api / enum render_layer in wineandroid.drv/android.h
        assertEquals(RenderInfo(RenderInfo.Api.D3D11, RenderInfo.Layer.Dxvk, DXVK), RenderInfo.of(7, 1, DXVK))
        assertEquals(RenderInfo(RenderInfo.Api.D3D12, RenderInfo.Layer.Vkd3d, VKD3D), RenderInfo.of(8, 2, VKD3D))
        assertEquals(RenderInfo(RenderInfo.Api.DirectDraw, RenderInfo.Layer.WineD3D), RenderInfo.of(3, 3, 0))
        assertEquals(RenderInfo(RenderInfo.Api.OpenGl, RenderInfo.Layer.Zink), RenderInfo.of(2, 4, 0))
        assertEquals(RenderInfo(RenderInfo.Api.Vulkan, RenderInfo.Layer.None), RenderInfo.of(1, 0, 0))
    }

    @Test
    fun `nothing known and codes from a newer driver decode to nothing rather than a guess`() {
        assertNull(RenderInfo.of(0, 0, 0))
        assertNull(RenderInfo.of(99, 99, 0))
        assertEquals(RenderInfo(RenderInfo.Api.Unknown, RenderInfo.Layer.WineD3D), RenderInfo.of(42, 3, 0))
    }

    @Test
    fun `labels name the API first, then the layer and its version`() {
        val dxvk = RenderInfo(RenderInfo.Api.D3D11, RenderInfo.Layer.Dxvk, DXVK)
        assertEquals("DX11 · DXVK 3.2.0", dxvk.label(withVersion = true))
        assertEquals("DX11 · DXVK", dxvk.label(withVersion = false))
        assertEquals(
            "DX12 · VKD3D-Proton 3.1.0",
            RenderInfo(RenderInfo.Api.D3D12, RenderInfo.Layer.Vkd3d, VKD3D).label(withVersion = true),
        )
        assertEquals(
            "DX9 · DXVK",
            RenderInfo(RenderInfo.Api.D3D9, RenderInfo.Layer.Dxvk).label(withVersion = true),
        )
        assertEquals(
            "OpenGL · Zink",
            RenderInfo(RenderInfo.Api.OpenGl, RenderInfo.Layer.Zink).label(withVersion = true),
        )
        assertEquals("Vulkan", RenderInfo(RenderInfo.Api.Vulkan, RenderInfo.Layer.None, 123).label(withVersion = true))
        assertEquals("WineD3D", RenderInfo(RenderInfo.Api.Unknown, RenderInfo.Layer.WineD3D).label(withVersion = true))
    }

    @Test
    fun `log line is space separated key=value`() {
        assertEquals(
            "render: api=DX8 layer=DXVK version=3.2.0",
            RenderInfo(RenderInfo.Api.D3D8, RenderInfo.Layer.Dxvk, DXVK).toLogLine(),
        )
        assertEquals(
            "render: api=Vulkan layer=none",
            RenderInfo(RenderInfo.Api.Vulkan, RenderInfo.Layer.None).toLogLine(),
        )
    }

    private companion object {
        const val DXVK = (3 shl 22) or (2 shl 12) // VK_MAKE_API_VERSION(0, 3, 2, 0)
        const val VKD3D = (3 shl 22) or (1 shl 12) // vkd3d-proton 3.1.0
    }
}
