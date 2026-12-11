package build.amphora.sdk.internal.window

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import build.amphora.sdk.internal.driver.WineDriver

/**
 * Wire constants matching `enum android_pointer_event_type` and `enum android_pointer_button`
 * in `dlls/wineandroid.drv/android.h`.
 */
internal object PointerProtocol {
    const val TYPE_PROBE: Int = 0
    const val TYPE_ABS_MOVE: Int = 1
    const val TYPE_REL_MOVE: Int = 2
    const val TYPE_BUTTON_DOWN: Int = 3
    const val TYPE_BUTTON_UP: Int = 4
    const val TYPE_WHEEL: Int = 5

    const val BUTTON_PRIMARY: Int = 1
    const val BUTTON_SECONDARY: Int = 2
    const val BUTTON_TERTIARY: Int = 3
    const val BUTTON_BACK: Int = 4
    const val BUTTON_FORWARD: Int = 5

    const val WHEEL_DELTA: Int = 120
}

/** What the window tree sends to Wine. An interface so the tree does not depend on the natives. */
internal interface DriverPort {
    fun desktopChanged(width: Int, height: Int)

    fun configChanged(dpi: Int)

    fun surfaceChanged(hwnd: Int, surface: Surface?, opengl: Boolean)

    fun pointerMoveAbs(hwnd: Int, x: Int, y: Int): Boolean

    fun pointerMoveRel(hwnd: Int, dx: Int, dy: Int): Boolean

    fun pointerButton(hwnd: Int, button: Int, down: Boolean): Boolean

    fun pointerWheel(hwnd: Int, vdelta: Int, hdelta: Int = 0): Boolean

    fun key(hwnd: Int, action: Int, keyCode: Int, metaState: Int): Boolean

    /** Sends a Windows `VK_*` key transition without altering physical lock-key states. */
    fun vkey(hwnd: Int, vkey: Int, down: Boolean): Boolean {
        val androidCode = WinVKey.toAndroidKeyCode(vkey)
        if (androidCode == 0) return false
        val action = if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
        return key(hwnd, action, androidCode, 0)
    }

    companion object {
        val Native: DriverPort =
            object : DriverPort {
                private var lastX = 0
                private var lastY = 0
                private var legacyButtons = 0

                override fun desktopChanged(width: Int, height: Int) = WineDriver.wine_desktop_changed(width, height)

                override fun configChanged(dpi: Int) = WineDriver.wine_config_changed(dpi)

                override fun surfaceChanged(hwnd: Int, surface: Surface?, opengl: Boolean) =
                    WineDriver.wine_surface_changed(hwnd, surface, opengl)

                override fun pointerMoveAbs(hwnd: Int, x: Int, y: Int): Boolean {
                    lastX = x
                    lastY = y
                    if (WineDriver.supportsPointerEvents()) {
                        return WineDriver.pointerEvent(hwnd, PointerProtocol.TYPE_ABS_MOVE, x, y)
                    }
                    val action = if (legacyButtons != 0) MotionEvent.ACTION_MOVE else MotionEvent.ACTION_HOVER_MOVE
                    return WineDriver.wine_motion_event(hwnd, action, x, y, legacyButtons, 0)
                }

                override fun pointerMoveRel(hwnd: Int, dx: Int, dy: Int): Boolean {
                    if (WineDriver.supportsPointerEvents()) {
                        return WineDriver.pointerEvent(hwnd, PointerProtocol.TYPE_REL_MOVE, dx, dy)
                    }
                    return WineDriver.wine_relative_motion_event(
                        hwnd,
                        MotionEvent.ACTION_MOVE,
                        dx,
                        dy,
                        legacyButtons,
                        0,
                    )
                }

                override fun pointerButton(hwnd: Int, button: Int, down: Boolean): Boolean {
                    if (WineDriver.supportsPointerEvents()) {
                        val type =
                            if (down) PointerProtocol.TYPE_BUTTON_DOWN else PointerProtocol.TYPE_BUTTON_UP
                        return WineDriver.pointerEvent(hwnd, type, button, 0)
                    }
                    val mask = toAndroidButtonMask(button)
                    if (mask == 0) return false
                    legacyButtons = if (down) legacyButtons or mask else legacyButtons and mask.inv()
                    val action =
                        if (down) MotionEvent.ACTION_BUTTON_PRESS else MotionEvent.ACTION_BUTTON_RELEASE
                    return WineDriver.wine_motion_event(hwnd, action, lastX, lastY, legacyButtons, 0)
                }

                override fun pointerWheel(hwnd: Int, vdelta: Int, hdelta: Int): Boolean {
                    if (WineDriver.supportsPointerEvents()) {
                        return WineDriver.pointerEvent(hwnd, PointerProtocol.TYPE_WHEEL, vdelta, hdelta)
                    }
                    if (vdelta == 0) return true
                    val step = if (vdelta > 0) 1 else -1
                    return WineDriver.wine_motion_event(
                        hwnd,
                        MotionEvent.ACTION_SCROLL,
                        lastX,
                        lastY,
                        legacyButtons,
                        step,
                    )
                }

                override fun key(hwnd: Int, action: Int, keyCode: Int, metaState: Int): Boolean =
                    WineDriver.wine_keyboard_event(hwnd, action, keyCode, metaState)

                override fun vkey(hwnd: Int, vkey: Int, down: Boolean): Boolean {
                    if (WineDriver.supportsVKeyEvents()) {
                        return WineDriver.vkeyEvent(hwnd, vkey, down)
                    }
                    val androidCode = WinVKey.toAndroidKeyCode(vkey)
                    if (androidCode == 0) return false
                    val action = if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
                    return WineDriver.wine_keyboard_event(hwnd, action, androidCode, 0)
                }

                private fun toAndroidButtonMask(button: Int): Int = when (button) {
                    PointerProtocol.BUTTON_PRIMARY -> MotionEvent.BUTTON_PRIMARY
                    PointerProtocol.BUTTON_SECONDARY -> MotionEvent.BUTTON_SECONDARY
                    PointerProtocol.BUTTON_TERTIARY -> MotionEvent.BUTTON_TERTIARY
                    PointerProtocol.BUTTON_BACK -> MotionEvent.BUTTON_BACK
                    PointerProtocol.BUTTON_FORWARD -> MotionEvent.BUTTON_FORWARD
                    else -> 0
                }
            }
    }
}
