package build.amphora.sdk.internal.driver

/**
 * What drew the frame `wineandroid.drv` presented last: the graphics API the game calls and the
 * translation layer that turns it into Vulkan.
 *
 * The driver reads it from the game's `VkApplicationInfo` (the same signal MangoHud uses): DXVK
 * names itself `DXVK` and sets bit 0 of `applicationVersion` for D3D8/D3D9 instances, vkd3d-proton
 * is `vkd3d`, Zink is `mesa zink`. D3D8 behind DXVK and the Direct3D front end WineD3D draws
 * for come from the modules mapped in the game process.
 *
 * The integer codes are `enum render_api` / `enum render_layer` in `wineandroid.drv/android.h`:
 * both lists only grow at the end.
 */
internal data class RenderInfo(val api: Api, val layer: Layer, val version: Int = 0) {
    enum class Api(val label: String) {
        Unknown(""),
        Vulkan("Vulkan"),
        OpenGl("OpenGL"),
        DirectDraw("DDraw"),
        D3D8("DX8"),
        D3D9("DX9"),
        D3D10("DX10"),
        D3D11("DX11"),
        D3D12("DX12"),
    }

    enum class Layer(val label: String) {
        None(""),
        Dxvk("DXVK"),
        Vkd3d("VKD3D-Proton"),
        WineD3D("WineD3D"),
        Zink("Zink"),
    }

    /** `major.minor.patch` from the layer's `VK_MAKE_API_VERSION`, or null when it gave none. */
    val versionName: String?
        get() =
            if (version == 0 || layer == Layer.None) {
                null
            } else {
                "${(version ushr 22) and 0x7F}.${(version ushr 12) and 0x3FF}.${version and 0xFFF}"
            }

    /**
     * `DX11 · DXVK 3.2.0`, `DX12 · VKD3D-Proton 3.1.0`, `OpenGL · Zink`, `DDraw · WineD3D`,
     * `Vulkan`; null when the driver could not tell anything.
     */
    fun label(withVersion: Boolean): String? {
        val layerText =
            layer.label.takeIf { it.isNotEmpty() }?.let { name ->
                versionName?.takeIf { withVersion }?.let { "$name $it" } ?: name
            }
        val parts = listOfNotNull(api.label.takeIf { it.isNotEmpty() }, layerText)
        return parts.takeIf { it.isNotEmpty() }?.joinToString(SEPARATOR)
    }

    /** `render: api=DX11 layer=DXVK version=3.2.0`, for the session log and its summary. */
    fun toLogLine(): String = buildString {
        append("render: api=").append(api.label.ifEmpty { "unknown" })
        append(" layer=").append(layer.label.ifEmpty { "none" })
        versionName?.let { append(" version=").append(it) }
    }

    companion object {
        const val SEPARATOR = " · "

        /** Decodes the `{ api, layer, version }` triple of `wine_get_render_api`; null for nothing known. */
        fun of(api: Int, layer: Int, version: Int): RenderInfo? {
            val a = Api.entries.getOrNull(api) ?: Api.Unknown
            val l = Layer.entries.getOrNull(layer) ?: Layer.None
            if (a == Api.Unknown && l == Layer.None) return null
            return RenderInfo(a, l, version)
        }
    }
}
