package build.amphora.sdk.internal.session

import build.amphora.sdk.internal.window.PointerProtocol
import build.amphora.sdk.internal.window.WinVKey
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/** On-screen virtual input overlay mode (mutually exclusive). */
internal enum class VirtualOverlayMode {
    Off,
    Gamepad,
    Kbm,
}

/** How physical gamepads behave during a session (`input.gamepadMode`). */
internal enum class GamepadMode(val key: String) {
    /** Native XInput by default; switches to KBM emulation when the game uses a KBM preset. */
    Auto("auto"),

    /** Always expose physical controllers to Wine via `winebus.sys`. */
    Native("native"),

    /** Translate physical controller sticks/triggers/buttons into mouse + keyboard + radial menu. */
    Kbm("kbm"),
    ;

    companion object {
        fun of(key: String): GamepadMode = when (key) {
            "native" -> Native
            "kbm" -> Kbm
            else -> Auto
        }
    }
}

/** A single key or simultaneous modifier+key chord bound to a KBM slot or gamepad button. */
internal data class KbmKeyAction(
    val vkeys: List<Int>,
    val keyHint: String,
    val labelEn: String,
    val labelZh: String,
    val holdable: Boolean = false,
) {
    constructor(
        vkey: Int,
        keyHint: String,
        labelEn: String,
        labelZh: String,
        holdable: Boolean = false,
    ) : this(listOf(vkey), keyHint, labelEn, labelZh, holdable)

    fun label(isChinese: Boolean): String = if (isChinese) labelZh else labelEn
}

/**
 * Genre-level keyboard/mouse control preset shared across both the touchscreen
 * [VirtualKbmOverlay] (left WASD + 3-state modifiers + right camera orbit pad + quick keys +
 * 8-sector radial menu) and physical [GamepadToKbmMapper].
 */
internal data class KbmPreset(
    val id: String,
    val titleEn: String,
    val titleZh: String,
    /** Mouse button held while dragging on the camera orbit pad / 2-finger RTS pan / RB+stick. */
    val cameraDragButton: Int = PointerProtocol.BUTTON_TERTIARY,
    /** Left-side primary action next to WASD + Shift/Ctrl (e.g. Space for Jump/Fly or Pause). */
    val leftPrimary: KbmKeyAction,
    /** Compact right-edge high-frequency buttons (max 4, placed beside the camera orbit pad). */
    val rightQuickKeys: List<KbmKeyAction>,
    /** Up to 8 slots in the touch-release / LB+stick radial menu (starting at 12 o'clock clockwise). */
    val radialSlots: List<KbmKeyAction>,
    /** Gamepad face-button shortcuts (`A`, `B`, `X`, `Y`) and D-pad (`Left`, `Right`). */
    val padA: KbmKeyAction = leftPrimary,
    val padB: KbmKeyAction = KbmKeyAction(WinVKey.VK_ESCAPE, "Esc", "Cancel", "取消"),
    val padX: KbmKeyAction = KbmKeyAction(WinVKey.VK_R, "R", "Rotate", "旋转"),
    val padY: KbmKeyAction = KbmKeyAction(WinVKey.VK_X, "X", "Delete", "拆除"),
    val padDpadLeft: KbmKeyAction = KbmKeyAction(WinVKey.VK_OEM_COMMA, ",", "Copy", "复制"),
    val padDpadRight: KbmKeyAction = KbmKeyAction(WinVKey.VK_OEM_PERIOD, ".", "Paste", "粘贴"),
) {
    fun title(isChinese: Boolean): String = if (isChinese) titleZh else titleEn
}

/** Built-in genre and flagship PC KBM presets. */
internal object KbmPresets {
    const val AUTO_ID: String = "auto"
    const val RTS_ID: String = "rts"
    const val DSP_ID: String = "dsp"
    const val FACTORIO_ID: String = "factorio"
    const val RIMWORLD_ID: String = "rimworld"
    const val RTS_CLASSIC_ID: String = "rts-classic"

    val RtsBuilder =
        KbmPreset(
            id = RTS_ID,
            titleEn = "RTS / Builder",
            titleZh = "建造 / RTS",
            cameraDragButton = PointerProtocol.BUTTON_TERTIARY,
            leftPrimary = KbmKeyAction(WinVKey.VK_SPACE, "Space", "Space", "空格", holdable = true),
            rightQuickKeys =
            listOf(
                KbmKeyAction(WinVKey.VK_R, "R", "Rotate", "旋转"),
                KbmKeyAction(WinVKey.VK_ESCAPE, "Esc", "Esc", "取消"),
                KbmKeyAction(WinVKey.VK_TAB, "Tab", "Tab", "切换"),
                KbmKeyAction(WinVKey.VK_X, "X", "Demolish", "拆除"),
            ),
            radialSlots =
            listOf(
                KbmKeyAction(WinVKey.VK_E, "E", "Bag", "背包"),
                KbmKeyAction(WinVKey.VK_F, "F", "Craft", "合成"),
                KbmKeyAction(WinVKey.VK_M, "M", "Map", "地图"),
                KbmKeyAction(WinVKey.VK_T, "T", "Tech", "科技"),
                KbmKeyAction(WinVKey.VK_O, "O", "Blueprint", "蓝图"),
                KbmKeyAction(WinVKey.VK_U, "U", "Upgrade", "升级"),
                KbmKeyAction(WinVKey.VK_Q, "Q", "Pipette", "吸管"),
                KbmKeyAction(listOf(WinVKey.VK_LCONTROL, WinVKey.VK_C), "Ctrl+C", "Copy", "框选复制"),
            ),
            padY = KbmKeyAction(WinVKey.VK_Q, "Q", "Pipette", "吸管"),
        )

    val DysonSphereProgram =
        KbmPreset(
            id = DSP_ID,
            titleEn = "Dyson Sphere",
            titleZh = "戴森球计划",
            cameraDragButton = PointerProtocol.BUTTON_TERTIARY,
            leftPrimary = KbmKeyAction(WinVKey.VK_SPACE, "Space", "Fly", "跳 / 飞", holdable = true),
            rightQuickKeys =
            listOf(
                KbmKeyAction(WinVKey.VK_R, "R", "Rotate", "旋转"),
                KbmKeyAction(WinVKey.VK_UP, "↑", "Belt +", "升层"),
                KbmKeyAction(WinVKey.VK_DOWN, "↓", "Belt -", "降层"),
                KbmKeyAction(WinVKey.VK_ESCAPE, "Esc", "Esc", "取消"),
            ),
            radialSlots =
            listOf(
                KbmKeyAction(WinVKey.VK_E, "E", "Bag", "背包"),
                KbmKeyAction(WinVKey.VK_F, "F", "Craft", "合成"),
                KbmKeyAction(WinVKey.VK_C, "C", "Mecha", "机甲"),
                KbmKeyAction(WinVKey.VK_T, "T", "Tech", "科技"),
                KbmKeyAction(WinVKey.VK_M, "M", "Planet", "星球"),
                KbmKeyAction(WinVKey.VK_V, "V", "Starmap", "星图"),
                KbmKeyAction(WinVKey.VK_O, "O", "Blueprint", "蓝图"),
                KbmKeyAction(WinVKey.VK_X, "X", "Demolish", "拆除"),
            ),
            padA = KbmKeyAction(WinVKey.VK_SPACE, "Space", "Fly", "跳 / 飞", holdable = true),
            padB = KbmKeyAction(WinVKey.VK_ESCAPE, "Esc", "Cancel", "取消"),
            padX = KbmKeyAction(WinVKey.VK_R, "R", "Rotate", "旋转"),
            padY = KbmKeyAction(WinVKey.VK_U, "U", "Upgrade", "升级"),
            padDpadLeft = KbmKeyAction(WinVKey.VK_OEM_COMMA, ",", "Copy Rec", "复制配方"),
            padDpadRight = KbmKeyAction(WinVKey.VK_OEM_PERIOD, ".", "Paste Rec", "粘贴配方"),
        )

    val Factorio =
        KbmPreset(
            id = FACTORIO_ID,
            titleEn = "Factorio",
            titleZh = "异星工厂",
            cameraDragButton = PointerProtocol.BUTTON_TERTIARY,
            leftPrimary = KbmKeyAction(WinVKey.VK_Q, "Q", "Pipette", "吸管"),
            rightQuickKeys =
            listOf(
                KbmKeyAction(WinVKey.VK_R, "R", "Rotate", "旋转"),
                KbmKeyAction(WinVKey.VK_F, "F", "Pick Up", "拾取", holdable = true),
                KbmKeyAction(WinVKey.VK_LMENU, "Alt", "Alt Info", "详情"),
                KbmKeyAction(WinVKey.VK_ESCAPE, "Esc", "Esc", "取消"),
            ),
            radialSlots =
            listOf(
                KbmKeyAction(WinVKey.VK_E, "E", "Bag", "背包"),
                KbmKeyAction(WinVKey.VK_M, "M", "Map", "地图"),
                KbmKeyAction(WinVKey.VK_T, "T", "Tech", "科技"),
                KbmKeyAction(WinVKey.VK_B, "B", "Blueprints", "蓝图"),
                KbmKeyAction(listOf(WinVKey.VK_LCONTROL, WinVKey.VK_C), "Ctrl+C", "Copy", "复制"),
                KbmKeyAction(listOf(WinVKey.VK_LCONTROL, WinVKey.VK_V), "Ctrl+V", "Paste", "粘贴"),
                KbmKeyAction(listOf(WinVKey.VK_LMENU, WinVKey.VK_D), "Alt+D", "Decon", "拆除"),
                KbmKeyAction(listOf(WinVKey.VK_LMENU, WinVKey.VK_U), "Alt+U", "Upgrade", "升级"),
            ),
            padA = KbmKeyAction(WinVKey.VK_Q, "Q", "Pipette", "吸管"),
            padY = KbmKeyAction(WinVKey.VK_E, "E", "Bag", "背包"),
        )

    val RimWorld =
        KbmPreset(
            id = RIMWORLD_ID,
            titleEn = "RimWorld",
            titleZh = "环世界",
            cameraDragButton = PointerProtocol.BUTTON_TERTIARY,
            leftPrimary = KbmKeyAction(WinVKey.VK_SPACE, "Space", "Pause", "暂停"),
            rightQuickKeys =
            listOf(
                KbmKeyAction(WinVKey.VK_R, "R", "Draft", "征召"),
                KbmKeyAction(WinVKey.VK_Q, "Q", "Rot L", "左转"),
                KbmKeyAction(WinVKey.VK_E, "E", "Rot R", "右转"),
                KbmKeyAction(WinVKey.VK_ESCAPE, "Esc", "Esc", "取消"),
            ),
            radialSlots =
            listOf(
                KbmKeyAction(WinVKey.VK_TAB, "Tab", "Architect", "建造"),
                KbmKeyAction(WinVKey.VK_F, "F", "Allow", "允许"),
                KbmKeyAction(WinVKey.VK_1, "1", "1x", "1倍速"),
                KbmKeyAction(WinVKey.VK_2, "2", "2x", "2倍速"),
                KbmKeyAction(WinVKey.VK_3, "3", "3x", "3倍速"),
                KbmKeyAction(WinVKey.VK_HOME, "Home", "Home", "回基地"),
                KbmKeyAction(WinVKey.VK_OEM_COMMA, ",", "Prev", "上一人"),
                KbmKeyAction(WinVKey.VK_OEM_PERIOD, ".", "Next", "下一人"),
            ),
            padA = KbmKeyAction(WinVKey.VK_SPACE, "Space", "Pause", "暂停"),
            padX = KbmKeyAction(WinVKey.VK_R, "R", "Draft", "征召"),
            padY = KbmKeyAction(WinVKey.VK_TAB, "Tab", "Architect", "建造"),
        )

    val RtsClassic =
        KbmPreset(
            id = RTS_CLASSIC_ID,
            titleEn = "Classic RTS",
            titleZh = "经典 RTS",
            cameraDragButton = PointerProtocol.BUTTON_SECONDARY,
            leftPrimary = KbmKeyAction(WinVKey.VK_SPACE, "Space", "Base", "回基地"),
            rightQuickKeys =
            listOf(
                KbmKeyAction(WinVKey.VK_A, "A", "Attack", "攻击移动"),
                KbmKeyAction(WinVKey.VK_S, "S", "Stop", "停止"),
                KbmKeyAction(WinVKey.VK_G, "G", "Guard", "警戒"),
                KbmKeyAction(WinVKey.VK_ESCAPE, "Esc", "Esc", "取消"),
            ),
            radialSlots =
            listOf(
                KbmKeyAction(WinVKey.VK_1, "1", "Grp 1", "编队 1"),
                KbmKeyAction(WinVKey.VK_2, "2", "Grp 2", "编队 2"),
                KbmKeyAction(WinVKey.VK_3, "3", "Grp 3", "编队 3"),
                KbmKeyAction(WinVKey.VK_4, "4", "Grp 4", "编队 4"),
                KbmKeyAction(WinVKey.VK_H, "H", "Home", "基地"),
                KbmKeyAction(WinVKey.VK_Q, "Q", "All", "全选"),
                KbmKeyAction(WinVKey.VK_X, "X", "Scatter", "散开"),
                KbmKeyAction(WinVKey.VK_Z, "Z", "Deploy", "部署"),
            ),
            padA = KbmKeyAction(WinVKey.VK_A, "A", "Attack", "攻击移动"),
            padX = KbmKeyAction(WinVKey.VK_S, "S", "Stop", "停止"),
            padY = KbmKeyAction(WinVKey.VK_SPACE, "Space", "Base", "回基地"),
        )

    val selectable: List<KbmPreset> = listOf(RtsBuilder, DysonSphereProgram, Factorio, RimWorld, RtsClassic)

    fun byId(id: String?): KbmPreset? = when (id) {
        RTS_ID -> RtsBuilder
        DSP_ID -> DysonSphereProgram
        FACTORIO_ID -> Factorio
        RIMWORLD_ID -> RimWorld
        RTS_CLASSIC_ID -> RtsClassic
        else -> null
    }

    fun resolveOrDefault(id: String?): KbmPreset = byId(id) ?: RtsBuilder
}

/**
 * Pure-JVM radial menu sector math with L2 deadzone (neutral cancel zone) and angular
 * hysteresis (`±hysteresisDeg` sticky boundary) modeled on PadForge's `ReadWedge`.
 *
 * Angles start at 12 o'clock (`dx = 0, dy < 0`) and run clockwise for indices `0 until count`.
 * Returns `-1` when inside the center cancel deadzone.
 */
internal object RadialMenuMath {
    const val DEFAULT_DEADZONE: Float = 0.28f
    const val DEFAULT_HYSTERESIS_DEG: Float = 3.5f

    fun selectSector(
        normX: Float,
        normY: Float,
        sectorCount: Int,
        previousIndex: Int = -1,
        deadzone: Float = DEFAULT_DEADZONE,
        hysteresisDeg: Float = DEFAULT_HYSTERESIS_DEG,
    ): Int {
        if (sectorCount <= 0) return -1
        val mag = hypot(normX, normY)
        if (mag < deadzone) return -1

        // Screen/stick coordinates: +X right, +Y down -> 12 o'clock is (0, -1).
        var deg = (atan2(normY.toDouble(), normX.toDouble()) * (180.0 / PI) + 90.0) % 360.0
        if (deg < 0.0) deg += 360.0

        val sectorWidth = 360.0 / sectorCount
        val halfWidth = sectorWidth * 0.5
        if (previousIndex in 0 until sectorCount && hysteresisDeg > 0f) {
            val prevCenter = previousIndex * sectorWidth
            if (angularDistanceDeg(deg, prevCenter) <= halfWidth + hysteresisDeg) {
                return previousIndex
            }
        }
        return (((deg + halfWidth) % 360.0) / sectorWidth).toInt().coerceIn(0, sectorCount - 1)
    }

    private fun angularDistanceDeg(a: Double, b: Double): Double {
        val diff = abs(a - b) % 360.0
        return if (diff > 180.0) 360.0 - diff else diff
    }
}
