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
            leftPrimary = KbmKeyAction(WinVKey.VK_SPACE, "Space", "Fly", "跳/飞", holdable = true),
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
            padA = KbmKeyAction(WinVKey.VK_SPACE, "Space", "Fly", "跳/飞", holdable = true),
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

/** Category of a remappable KBM / gamepad-to-KBM slot. */
internal enum class KbmSlotGroup { Screen, Radial, Gamepad }

/** Every slot in a [KbmPreset] that players can rebind per game. */
internal enum class KbmBindingSlot(val id: String, val group: KbmSlotGroup, val labelEn: String, val labelZh: String) {
    LeftPrimary("left", KbmSlotGroup.Screen, "Left Primary", "左侧主键"),
    Quick0("quick.0", KbmSlotGroup.Screen, "Quick Key 1", "右侧快捷 1"),
    Quick1("quick.1", KbmSlotGroup.Screen, "Quick Key 2", "右侧快捷 2"),
    Quick2("quick.2", KbmSlotGroup.Screen, "Quick Key 3", "右侧快捷 3"),
    Quick3("quick.3", KbmSlotGroup.Screen, "Quick Key 4", "右侧快捷 4"),
    Radial0("radial.0", KbmSlotGroup.Radial, "Wheel 1 (Top)", "轮盘 1（上）"),
    Radial1("radial.1", KbmSlotGroup.Radial, "Wheel 2 (TR)", "轮盘 2（右上）"),
    Radial2("radial.2", KbmSlotGroup.Radial, "Wheel 3 (Right)", "轮盘 3（右）"),
    Radial3("radial.3", KbmSlotGroup.Radial, "Wheel 4 (BR)", "轮盘 4（右下）"),
    Radial4("radial.4", KbmSlotGroup.Radial, "Wheel 5 (Bottom)", "轮盘 5（下）"),
    Radial5("radial.5", KbmSlotGroup.Radial, "Wheel 6 (BL)", "轮盘 6（左下）"),
    Radial6("radial.6", KbmSlotGroup.Radial, "Wheel 7 (Left)", "轮盘 7（左）"),
    Radial7("radial.7", KbmSlotGroup.Radial, "Wheel 8 (TL)", "轮盘 8（左上）"),
    PadA("pad.a", KbmSlotGroup.Gamepad, "Gamepad A", "手柄 A"),
    PadB("pad.b", KbmSlotGroup.Gamepad, "Gamepad B", "手柄 B"),
    PadX("pad.x", KbmSlotGroup.Gamepad, "Gamepad X", "手柄 X"),
    PadY("pad.y", KbmSlotGroup.Gamepad, "Gamepad Y", "手柄 Y"),
    PadLeft("pad.left", KbmSlotGroup.Gamepad, "D-Pad Left", "手柄方向左"),
    PadRight("pad.right", KbmSlotGroup.Gamepad, "D-Pad Right", "手柄方向右"),
    ;

    fun label(isChinese: Boolean): String = if (isChinese) labelZh else labelEn

    companion object {
        private val byId = entries.associateBy { it.id }

        fun of(id: String): KbmBindingSlot? = byId[id]
    }
}

/** A selectable key target in the in-session keymap picker. */
internal data class KbmKeyChoice(val spec: String, val label: String)

/**
 * Pure-JVM codec and resolver for per-game KBM & gamepad-to-KBM keybinding overrides.
 *
 * Encoded format: `slotId=KeySpec;slotId2=Ctrl+S`, where `KeySpec` is `+`-separated modifier(s)
 * (`Ctrl`, `Shift`, `Alt`) plus a base key recognized by [WinVKey.parse].
 */
internal object KbmBindings {
    val commonKeys: List<KbmKeyChoice> = listOf(
        KbmKeyChoice("Space", "Space"),
        KbmKeyChoice("Esc", "Esc"),
        KbmKeyChoice("Tab", "Tab"),
        KbmKeyChoice("Enter", "Enter"),
        KbmKeyChoice("Back", "Bksp"),
        KbmKeyChoice("Del", "Del"),
        KbmKeyChoice("Up", "↑"),
        KbmKeyChoice("Down", "↓"),
        KbmKeyChoice("Left", "←"),
        KbmKeyChoice("Right", "→"),
        KbmKeyChoice("Home", "Home"),
        KbmKeyChoice("End", "End"),
        KbmKeyChoice("PgUp", "PgUp"),
        KbmKeyChoice("PgDn", "PgDn"),
        KbmKeyChoice("Shift", "Shift"),
        KbmKeyChoice("Ctrl", "Ctrl"),
        KbmKeyChoice("Alt", "Alt"),
    )

    val functionKeys: List<KbmKeyChoice> = (1..12).map { KbmKeyChoice("F$it", "F$it") }

    val letterKeys: List<KbmKeyChoice> = ('A'..'Z').map { KbmKeyChoice(it.toString(), it.toString()) }

    val numberAndSymbolKeys: List<KbmKeyChoice> =
        ('0'..'9').map { KbmKeyChoice(it.toString(), it.toString()) } +
            listOf(
                KbmKeyChoice(",", ","),
                KbmKeyChoice(".", "."),
                KbmKeyChoice("-", "-"),
                KbmKeyChoice("=", "="),
                KbmKeyChoice("[", "["),
                KbmKeyChoice("]", "]"),
                KbmKeyChoice("`", "`"),
            )

    fun scopeKey(gameId: String?, presetId: String): String = "kbm_bind_${gameId ?: "global"}_$presetId"

    fun encode(overrides: Map<String, String>): String = overrides.entries
        .filter { (slot, spec) -> KbmBindingSlot.of(slot) != null && parseAction(spec) != null }
        .sortedBy { it.key }
        .joinToString(";") { (slot, spec) -> "$slot=$spec" }

    fun decode(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        raw.split(';').forEach { entry ->
            val eq = entry.indexOf('=')
            if (eq <= 0 || eq >= entry.lastIndex) return@forEach
            val slot = entry.substring(0, eq).trim()
            val spec = entry.substring(eq + 1).trim()
            if (KbmBindingSlot.of(slot) != null && parseAction(spec) != null) {
                out[slot] = spec
            }
        }
        return out
    }

    fun parseAction(keySpec: String): KbmKeyAction? {
        val parts = keySpec.trim().split('+').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val vkeys = ArrayList<Int>(parts.size)
        val labels = ArrayList<String>(parts.size)
        for (part in parts) {
            val vk = WinVKey.parse(part) ?: return null
            vkeys += WinVKey.normalize(vk)
            labels += displayToken(part)
        }
        val hint = labels.joinToString("+")
        val holdable = vkeys.size == 1 && (vkeys[0] == WinVKey.VK_SPACE || WinVKey.isModifier(vkeys[0]))
        return KbmKeyAction(
            vkeys = vkeys,
            keyHint = hint,
            labelEn = hint,
            labelZh = hint,
            holdable = holdable,
        )
    }

    fun apply(base: KbmPreset, overrides: Map<String, String>): KbmPreset {
        if (overrides.isEmpty()) return base
        fun resolve(slot: KbmBindingSlot, fallback: KbmKeyAction): KbmKeyAction =
            overrides[slot.id]?.let(::parseAction) ?: fallback

        val quick = base.rightQuickKeys.mapIndexed { idx, action ->
            val slot = when (idx) {
                0 -> KbmBindingSlot.Quick0
                1 -> KbmBindingSlot.Quick1
                2 -> KbmBindingSlot.Quick2
                3 -> KbmBindingSlot.Quick3
                else -> null
            }
            if (slot != null) resolve(slot, action) else action
        }
        val radial = base.radialSlots.mapIndexed { idx, action ->
            val slot = when (idx) {
                0 -> KbmBindingSlot.Radial0
                1 -> KbmBindingSlot.Radial1
                2 -> KbmBindingSlot.Radial2
                3 -> KbmBindingSlot.Radial3
                4 -> KbmBindingSlot.Radial4
                5 -> KbmBindingSlot.Radial5
                6 -> KbmBindingSlot.Radial6
                7 -> KbmBindingSlot.Radial7
                else -> null
            }
            if (slot != null) resolve(slot, action) else action
        }
        return base.copy(
            leftPrimary = resolve(KbmBindingSlot.LeftPrimary, base.leftPrimary),
            rightQuickKeys = quick,
            radialSlots = radial,
            padA = resolve(KbmBindingSlot.PadA, base.padA),
            padB = resolve(KbmBindingSlot.PadB, base.padB),
            padX = resolve(KbmBindingSlot.PadX, base.padX),
            padY = resolve(KbmBindingSlot.PadY, base.padY),
            padDpadLeft = resolve(KbmBindingSlot.PadLeft, base.padDpadLeft),
            padDpadRight = resolve(KbmBindingSlot.PadRight, base.padDpadRight),
        )
    }

    fun actionOf(preset: KbmPreset, slot: KbmBindingSlot): KbmKeyAction? = when (slot) {
        KbmBindingSlot.LeftPrimary -> preset.leftPrimary
        KbmBindingSlot.Quick0 -> preset.rightQuickKeys.getOrNull(0)
        KbmBindingSlot.Quick1 -> preset.rightQuickKeys.getOrNull(1)
        KbmBindingSlot.Quick2 -> preset.rightQuickKeys.getOrNull(2)
        KbmBindingSlot.Quick3 -> preset.rightQuickKeys.getOrNull(3)
        KbmBindingSlot.Radial0 -> preset.radialSlots.getOrNull(0)
        KbmBindingSlot.Radial1 -> preset.radialSlots.getOrNull(1)
        KbmBindingSlot.Radial2 -> preset.radialSlots.getOrNull(2)
        KbmBindingSlot.Radial3 -> preset.radialSlots.getOrNull(3)
        KbmBindingSlot.Radial4 -> preset.radialSlots.getOrNull(4)
        KbmBindingSlot.Radial5 -> preset.radialSlots.getOrNull(5)
        KbmBindingSlot.Radial6 -> preset.radialSlots.getOrNull(6)
        KbmBindingSlot.Radial7 -> preset.radialSlots.getOrNull(7)
        KbmBindingSlot.PadA -> preset.padA
        KbmBindingSlot.PadB -> preset.padB
        KbmBindingSlot.PadX -> preset.padX
        KbmBindingSlot.PadY -> preset.padY
        KbmBindingSlot.PadLeft -> preset.padDpadLeft
        KbmBindingSlot.PadRight -> preset.padDpadRight
    }

    private fun displayToken(raw: String): String = when (raw.uppercase()) {
        "UP" -> "↑"
        "DOWN" -> "↓"
        "LEFT" -> "←"
        "RIGHT" -> "→"
        "BACK", "BACKSPACE" -> "Bksp"
        "DEL", "DELETE" -> "Del"
        "ESC", "ESCAPE" -> "Esc"
        "RETURN", "ENTER" -> "Enter"
        "SPACE" -> "Space"
        "TAB" -> "Tab"
        "CTRL", "LCTRL", "LEFT_CTRL" -> "Ctrl"
        "SHIFT", "LSHIFT", "LEFT_SHIFT" -> "Shift"
        "ALT", "LALT", "LEFT_ALT" -> "Alt"
        "PGUP", "PAGE_UP" -> "PgUp"
        "PGDN", "PAGE_DOWN" -> "PgDn"
        "HOME" -> "Home"
        "END" -> "End"
        else -> if (raw.length == 1) raw.uppercase() else raw
    }
}

/** Shareable per-game control profile bundling KBM preset, custom keybindings, and overlay layouts. */
internal data class ControlProfile(
    val presetId: String,
    val kbmOverrides: Map<String, String>,
    val kbmLayout: Map<String, SlotTransform>,
    val gamepadLayout: Map<String, SlotTransform>,
)

/**
 * Compact, human-readable text codec for copying and sharing control setups:
 * `amphora-ctrl:v1|preset=<id>|keys=<KbmBindings>|kbm=<OverlayLayouts>|pad=<OverlayLayouts>`.
 */
internal object ControlProfileCodec {
    const val HEADER = "amphora-ctrl:v1"

    fun encode(profile: ControlProfile): String {
        val parts = ArrayList<String>(5)
        parts += HEADER
        parts += "preset=${profile.presetId}"
        val keys = KbmBindings.encode(profile.kbmOverrides)
        if (keys.isNotEmpty()) parts += "keys=$keys"
        val kbm = OverlayLayouts.encode(profile.kbmLayout)
        if (kbm.isNotEmpty()) parts += "kbm=$kbm"
        val pad = OverlayLayouts.encode(profile.gamepadLayout)
        if (pad.isNotEmpty()) parts += "pad=$pad"
        return parts.joinToString("|")
    }

    fun decode(raw: String?): ControlProfile? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val line = text.lineSequence().map { it.trim() }.firstOrNull { it.startsWith(HEADER) } ?: return null
        val tokens = line.split('|')
        if (tokens.firstOrNull() != HEADER) return null
        var presetId: String? = null
        var keysRaw: String? = null
        var kbmRaw: String? = null
        var padRaw: String? = null
        for (i in 1 until tokens.size) {
            val token = tokens[i]
            val eq = token.indexOf('=')
            if (eq <= 0) continue
            val key = token.substring(0, eq).trim()
            val value = token.substring(eq + 1).trim()
            when (key) {
                "preset" -> presetId = value
                "keys" -> keysRaw = value
                "kbm" -> kbmRaw = value
                "pad" -> padRaw = value
            }
        }
        val resolvedPreset = presetId?.let(KbmPresets::byId) ?: return null
        return ControlProfile(
            presetId = resolvedPreset.id,
            kbmOverrides = KbmBindings.decode(keysRaw),
            kbmLayout = OverlayLayouts.decode(kbmRaw),
            gamepadLayout = OverlayLayouts.decode(padRaw),
        )
    }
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
