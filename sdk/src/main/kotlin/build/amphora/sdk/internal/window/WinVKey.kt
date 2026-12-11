package build.amphora.sdk.internal.window

/**
 * Canonical Windows virtual-key codes (`VK_*`) used across [KeyDispatcher], KBM presets,
 * radial menus, and gamepad-to-KBM mapping.
 *
 * Includes a pure-JVM Android `KeyEvent.KEYCODE_*` fallback table so virtual KBM inputs
 * still work on older `wineandroid.so` runtimes that predate `wine_vkey_event`.
 */
internal object WinVKey {
    const val VK_BACK: Int = 0x08
    const val VK_TAB: Int = 0x09
    const val VK_RETURN: Int = 0x0D
    const val VK_SHIFT: Int = 0x10
    const val VK_CONTROL: Int = 0x11
    const val VK_MENU: Int = 0x12
    const val VK_PAUSE: Int = 0x13
    const val VK_CAPITAL: Int = 0x14
    const val VK_ESCAPE: Int = 0x1B
    const val VK_SPACE: Int = 0x20
    const val VK_PRIOR: Int = 0x21
    const val VK_NEXT: Int = 0x22
    const val VK_END: Int = 0x23
    const val VK_HOME: Int = 0x24
    const val VK_LEFT: Int = 0x25
    const val VK_UP: Int = 0x26
    const val VK_RIGHT: Int = 0x27
    const val VK_DOWN: Int = 0x28
    const val VK_INSERT: Int = 0x2D
    const val VK_DELETE: Int = 0x2E

    const val VK_0: Int = 0x30
    const val VK_1: Int = 0x31
    const val VK_2: Int = 0x32
    const val VK_3: Int = 0x33
    const val VK_4: Int = 0x34
    const val VK_5: Int = 0x35
    const val VK_6: Int = 0x36
    const val VK_7: Int = 0x37
    const val VK_8: Int = 0x38
    const val VK_9: Int = 0x39

    const val VK_A: Int = 0x41
    const val VK_B: Int = 0x42
    const val VK_C: Int = 0x43
    const val VK_D: Int = 0x44
    const val VK_E: Int = 0x45
    const val VK_F: Int = 0x46
    const val VK_G: Int = 0x47
    const val VK_H: Int = 0x48
    const val VK_I: Int = 0x49
    const val VK_J: Int = 0x4A
    const val VK_K: Int = 0x4B
    const val VK_L: Int = 0x4C
    const val VK_M: Int = 0x4D
    const val VK_N: Int = 0x4E
    const val VK_O: Int = 0x4F
    const val VK_P: Int = 0x50
    const val VK_Q: Int = 0x51
    const val VK_R: Int = 0x52
    const val VK_S: Int = 0x53
    const val VK_T: Int = 0x54
    const val VK_U: Int = 0x55
    const val VK_V: Int = 0x56
    const val VK_W: Int = 0x57
    const val VK_X: Int = 0x58
    const val VK_Y: Int = 0x59
    const val VK_Z: Int = 0x5A

    const val VK_ADD: Int = 0x6B
    const val VK_SUBTRACT: Int = 0x6D

    const val VK_F1: Int = 0x70
    const val VK_F2: Int = 0x71
    const val VK_F3: Int = 0x72
    const val VK_F4: Int = 0x73
    const val VK_F5: Int = 0x74
    const val VK_F6: Int = 0x75
    const val VK_F7: Int = 0x76
    const val VK_F8: Int = 0x77
    const val VK_F9: Int = 0x78
    const val VK_F10: Int = 0x79
    const val VK_F11: Int = 0x7A
    const val VK_F12: Int = 0x7B

    const val VK_LSHIFT: Int = 0xA0
    const val VK_RSHIFT: Int = 0xA1
    const val VK_LCONTROL: Int = 0xA2
    const val VK_RCONTROL: Int = 0xA3
    const val VK_LMENU: Int = 0xA4
    const val VK_RMENU: Int = 0xA5

    const val VK_OEM_PLUS: Int = 0xBB
    const val VK_OEM_COMMA: Int = 0xBC
    const val VK_OEM_MINUS: Int = 0xBD
    const val VK_OEM_PERIOD: Int = 0xBE
    const val VK_OEM_3: Int = 0xC0 // Backtick / tilde (`~)
    const val VK_OEM_4: Int = 0xDB // [
    const val VK_OEM_6: Int = 0xDD // ]

    /** Normalizes generic modifier VK codes to their left-side specific VK codes. */
    fun normalize(vk: Int): Int = when (vk) {
        VK_SHIFT -> VK_LSHIFT
        VK_CONTROL -> VK_LCONTROL
        VK_MENU -> VK_LMENU
        else -> vk
    }

    /** True when [vk] is a modifier key (Shift, Ctrl, or Alt). */
    fun isModifier(vk: Int): Boolean = when (vk) {
        VK_SHIFT, VK_LSHIFT, VK_RSHIFT,
        VK_CONTROL, VK_LCONTROL, VK_RCONTROL,
        VK_MENU, VK_LMENU, VK_RMENU,
        -> true
        else -> false
    }

    /** Parses a human-readable key name (e.g. `"W"`, `"LEFT_SHIFT"`, `"COMMA"`, `"F5"`) to a `VK_*` code. */
    fun parse(name: String): Int? {
        val k = name.trim().uppercase()
        if (k.length == 1) {
            val ch = k[0]
            if (ch in 'A'..'Z') return ch.code
            if (ch in '0'..'9') return ch.code
        }
        return NAMED_KEYS[k]
    }

    /**
     * Fallback conversion from Windows `VK_*` to Android `KeyEvent.KEYCODE_*` integers
     * for runtimes without `wine_vkey_event`. Returns `0` when no Android keycode exists.
     */
    fun toAndroidKeyCode(vk: Int): Int {
        val norm = normalize(vk)
        if (norm in VK_A..VK_Z) return ANDROID_KEYCODE_A + (norm - VK_A)
        if (norm in VK_0..VK_9) return ANDROID_KEYCODE_0 + (norm - VK_0)
        if (norm in VK_F1..VK_F12) return ANDROID_KEYCODE_F1 + (norm - VK_F1)
        return VK_TO_ANDROID[norm] ?: 0
    }

    private val NAMED_KEYS: Map<String, Int> = mapOf(
        "BACK" to VK_BACK,
        "BACKSPACE" to VK_BACK,
        "TAB" to VK_TAB,
        "ENTER" to VK_RETURN,
        "RETURN" to VK_RETURN,
        "SHIFT" to VK_LSHIFT,
        "LSHIFT" to VK_LSHIFT,
        "LEFT_SHIFT" to VK_LSHIFT,
        "RSHIFT" to VK_RSHIFT,
        "RIGHT_SHIFT" to VK_RSHIFT,
        "CTRL" to VK_LCONTROL,
        "LCTRL" to VK_LCONTROL,
        "LEFT_CTRL" to VK_LCONTROL,
        "RCTRL" to VK_RCONTROL,
        "RIGHT_CTRL" to VK_RCONTROL,
        "ALT" to VK_LMENU,
        "LALT" to VK_LMENU,
        "LEFT_ALT" to VK_LMENU,
        "RALT" to VK_RMENU,
        "RIGHT_ALT" to VK_RMENU,
        "PAUSE" to VK_PAUSE,
        "CAPS" to VK_CAPITAL,
        "CAPSLOCK" to VK_CAPITAL,
        "CAPS_LOCK" to VK_CAPITAL,
        "ESC" to VK_ESCAPE,
        "ESCAPE" to VK_ESCAPE,
        "SPACE" to VK_SPACE,
        "PGUP" to VK_PRIOR,
        "PAGE_UP" to VK_PRIOR,
        "PGDN" to VK_NEXT,
        "PAGE_DOWN" to VK_NEXT,
        "END" to VK_END,
        "HOME" to VK_HOME,
        "LEFT" to VK_LEFT,
        "UP" to VK_UP,
        "RIGHT" to VK_RIGHT,
        "DOWN" to VK_DOWN,
        "INS" to VK_INSERT,
        "INSERT" to VK_INSERT,
        "DEL" to VK_DELETE,
        "DELETE" to VK_DELETE,
        "NUMPAD_ADD" to VK_ADD,
        "NUM_PLUS" to VK_ADD,
        "NUMPAD_SUB" to VK_SUBTRACT,
        "NUM_MINUS" to VK_SUBTRACT,
        "PLUS" to VK_OEM_PLUS,
        "EQUALS" to VK_OEM_PLUS,
        "=" to VK_OEM_PLUS,
        "+" to VK_OEM_PLUS,
        "MINUS" to VK_OEM_MINUS,
        "-" to VK_OEM_MINUS,
        "COMMA" to VK_OEM_COMMA,
        "," to VK_OEM_COMMA,
        "<" to VK_OEM_COMMA,
        "PERIOD" to VK_OEM_PERIOD,
        "DOT" to VK_OEM_PERIOD,
        "." to VK_OEM_PERIOD,
        ">" to VK_OEM_PERIOD,
        "GRAVE" to VK_OEM_3,
        "`" to VK_OEM_3,
        "LBRACKET" to VK_OEM_4,
        "[" to VK_OEM_4,
        "RBRACKET" to VK_OEM_6,
        "]" to VK_OEM_6,
        "F1" to VK_F1,
        "F2" to VK_F2,
        "F3" to VK_F3,
        "F4" to VK_F4,
        "F5" to VK_F5,
        "F6" to VK_F6,
        "F7" to VK_F7,
        "F8" to VK_F8,
        "F9" to VK_F9,
        "F10" to VK_F10,
        "F11" to VK_F11,
        "F12" to VK_F12,
    )

    // Android KeyEvent.KEYCODE_* numeric constants (mirrored for pure-JVM testability).
    private const val ANDROID_KEYCODE_0 = 7
    private const val ANDROID_KEYCODE_A = 29
    private const val ANDROID_KEYCODE_F1 = 131

    private val VK_TO_ANDROID: Map<Int, Int> = mapOf(
        VK_BACK to 67, // KEYCODE_DEL
        VK_TAB to 61, // KEYCODE_TAB
        VK_RETURN to 66, // KEYCODE_ENTER
        VK_LSHIFT to 59, // KEYCODE_SHIFT_LEFT
        VK_RSHIFT to 60, // KEYCODE_SHIFT_RIGHT
        VK_LCONTROL to 113, // KEYCODE_CTRL_LEFT
        VK_RCONTROL to 114, // KEYCODE_CTRL_RIGHT
        VK_LMENU to 57, // KEYCODE_ALT_LEFT
        VK_RMENU to 58, // KEYCODE_ALT_RIGHT
        VK_PAUSE to 121, // KEYCODE_BREAK
        VK_CAPITAL to 115, // KEYCODE_CAPS_LOCK
        VK_ESCAPE to 111, // KEYCODE_ESCAPE
        VK_SPACE to 62, // KEYCODE_SPACE
        VK_PRIOR to 92, // KEYCODE_PAGE_UP
        VK_NEXT to 93, // KEYCODE_PAGE_DOWN
        VK_END to 123, // KEYCODE_MOVE_END
        VK_HOME to 122, // KEYCODE_MOVE_HOME
        VK_LEFT to 21, // KEYCODE_DPAD_LEFT
        VK_UP to 19, // KEYCODE_DPAD_UP
        VK_RIGHT to 22, // KEYCODE_DPAD_RIGHT
        VK_DOWN to 20, // KEYCODE_DPAD_DOWN
        VK_INSERT to 124, // KEYCODE_INSERT
        VK_DELETE to 112, // KEYCODE_FORWARD_DEL
        VK_ADD to 157, // KEYCODE_NUMPAD_ADD
        VK_SUBTRACT to 156, // KEYCODE_NUMPAD_SUBTRACT
        VK_OEM_PLUS to 70, // KEYCODE_EQUALS
        VK_OEM_COMMA to 55, // KEYCODE_COMMA
        VK_OEM_MINUS to 69, // KEYCODE_MINUS
        VK_OEM_PERIOD to 56, // KEYCODE_PERIOD
        VK_OEM_3 to 68, // KEYCODE_GRAVE
        VK_OEM_4 to 71, // KEYCODE_LEFT_BRACKET
        VK_OEM_6 to 72, // KEYCODE_RIGHT_BRACKET
    )
}
