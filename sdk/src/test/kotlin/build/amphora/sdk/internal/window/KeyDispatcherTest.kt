package build.amphora.sdk.internal.window

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyDispatcherTest {
    private data class VKeyEvent(val hwnd: Int, val vk: Int, val down: Boolean)

    private class FakePort : DriverPort {
        val vkeys = ArrayList<VKeyEvent>()
        val buttons = ArrayList<Triple<Int, Int, Boolean>>()

        override fun desktopChanged(width: Int, height: Int) = Unit

        override fun configChanged(dpi: Int) = Unit

        override fun surfaceChanged(hwnd: Int, surface: Surface?, opengl: Boolean) = Unit

        override fun pointerMoveAbs(hwnd: Int, x: Int, y: Int): Boolean = true

        override fun pointerMoveRel(hwnd: Int, dx: Int, dy: Int): Boolean = true

        override fun pointerButton(hwnd: Int, button: Int, down: Boolean): Boolean {
            buttons += Triple(hwnd, button, down)
            return true
        }

        override fun pointerWheel(hwnd: Int, vdelta: Int, hdelta: Int): Boolean = true

        override fun key(hwnd: Int, action: Int, keyCode: Int, metaState: Int): Boolean = true

        override fun vkey(hwnd: Int, vkey: Int, down: Boolean): Boolean {
            vkeys += VKeyEvent(hwnd, vkey, down)
            return true
        }
    }

    private class FakeScheduler : PointerScheduler {
        private data class Entry(val runAt: Long, val task: Runnable, var cancelled: Boolean = false)

        private val entries = ArrayList<Entry>()
        var now: Long = 0L

        override fun schedule(delayMs: Long, task: Runnable): DelayedTask {
            val e = Entry(now + delayMs, task)
            entries += e
            return DelayedTask { e.cancelled = true }
        }

        fun advanceBy(ms: Long) {
            now += ms
            while (true) {
                val next = entries.filter { !it.cancelled && it.runAt <= now }.minByOrNull { it.runAt } ?: break
                entries.remove(next)
                next.task.run()
            }
        }
    }

    @Test
    fun `multi-source refcount keeps shift held until all sources release`() {
        val port = FakePort()
        val dispatcher = KeyDispatcher(port, FakeScheduler())

        dispatcher.keyDown(1, WinVKey.VK_LSHIFT, "overlay")
        dispatcher.keyDown(1, WinVKey.VK_SHIFT, "gamepad")
        assertEquals(listOf(VKeyEvent(1, WinVKey.VK_LSHIFT, true)), port.vkeys)

        dispatcher.keyUp(1, WinVKey.VK_LSHIFT, "overlay")
        assertTrue(dispatcher.isKeyHeld(WinVKey.VK_LSHIFT))
        assertEquals(1, port.vkeys.size)

        dispatcher.keyUp(1, WinVKey.VK_LSHIFT, "gamepad")
        assertFalse(dispatcher.isKeyHeld(WinVKey.VK_LSHIFT))
        assertEquals(
            listOf(
                VKeyEvent(1, WinVKey.VK_LSHIFT, true),
                VKeyEvent(1, WinVKey.VK_LSHIFT, false),
            ),
            port.vkeys,
        )
    }

    @Test
    fun `tapCombo presses modifiers first and releases in LIFO order`() {
        val port = FakePort()
        val scheduler = FakeScheduler()
        val dispatcher = KeyDispatcher(port, scheduler)

        dispatcher.tapCombo(1, listOf(WinVKey.VK_C, WinVKey.VK_LCONTROL), holdMs = 50L)
        assertEquals(
            listOf(
                VKeyEvent(1, WinVKey.VK_LCONTROL, true),
                VKeyEvent(1, WinVKey.VK_C, true),
            ),
            port.vkeys,
        )

        scheduler.advanceBy(50L)
        assertEquals(
            listOf(
                VKeyEvent(1, WinVKey.VK_LCONTROL, true),
                VKeyEvent(1, WinVKey.VK_C, true),
                VKeyEvent(1, WinVKey.VK_C, false),
                VKeyEvent(1, WinVKey.VK_LCONTROL, false),
            ),
            port.vkeys,
        )
        assertFalse(dispatcher.hasHeldKeys)
    }

    @Test
    fun `three-state modifier latch releases Once after non-modifier key but keeps Locked`() {
        val port = FakePort()
        val scheduler = FakeScheduler()
        val snapshots = ArrayList<Map<Int, ModifierLatch>>()
        val dispatcher = KeyDispatcher(port, scheduler, onLatchesChanged = { snapshots += it })

        // Off -> Once
        assertEquals(ModifierLatch.Once, dispatcher.cycleModifierLatch(1, WinVKey.VK_LSHIFT))
        assertTrue(dispatcher.isKeyHeld(WinVKey.VK_LSHIFT))

        // Tap 'R' -> auto-releases Once Shift
        dispatcher.tapKey(1, WinVKey.VK_R, holdMs = 40L)
        scheduler.advanceBy(40L)
        assertEquals(ModifierLatch.Off, dispatcher.modifierLatch(WinVKey.VK_LSHIFT))
        assertFalse(dispatcher.isKeyHeld(WinVKey.VK_LSHIFT))

        // Off -> Once -> Locked
        assertEquals(ModifierLatch.Once, dispatcher.cycleModifierLatch(1, WinVKey.VK_LSHIFT))
        assertEquals(ModifierLatch.Locked, dispatcher.cycleModifierLatch(1, WinVKey.VK_LSHIFT))

        // Tap 'R' -> Locked Shift stays held
        dispatcher.tapKey(1, WinVKey.VK_R, holdMs = 40L)
        scheduler.advanceBy(40L)
        assertEquals(ModifierLatch.Locked, dispatcher.modifierLatch(WinVKey.VK_LSHIFT))
        assertTrue(dispatcher.isKeyHeld(WinVKey.VK_LSHIFT))

        // releaseAll clears Locked Shift and emits KEY_UP
        dispatcher.releaseAll(1)
        assertEquals(ModifierLatch.Off, dispatcher.modifierLatch(WinVKey.VK_LSHIFT))
        assertFalse(dispatcher.hasHeldKeys)
        assertTrue(snapshots.last().isEmpty())
    }

    @Test
    fun `clearModifierLatches releases locked and once modifiers without releasing other keys`() {
        val port = FakePort()
        val dispatcher = KeyDispatcher(port, FakeScheduler())
        dispatcher.keyDown(1, WinVKey.VK_W, "kbm:wasd")
        assertEquals(ModifierLatch.Once, dispatcher.cycleModifierLatch(1, WinVKey.VK_LSHIFT))
        assertEquals(ModifierLatch.Locked, dispatcher.cycleModifierLatch(1, WinVKey.VK_LSHIFT))
        assertEquals(ModifierLatch.Once, dispatcher.cycleModifierLatch(1, WinVKey.VK_LCONTROL))

        dispatcher.clearModifierLatches(1)
        assertEquals(ModifierLatch.Off, dispatcher.modifierLatch(WinVKey.VK_LSHIFT))
        assertEquals(ModifierLatch.Off, dispatcher.modifierLatch(WinVKey.VK_LCONTROL))
        assertFalse(dispatcher.isKeyHeld(WinVKey.VK_LSHIFT))
        assertFalse(dispatcher.isKeyHeld(WinVKey.VK_LCONTROL))
        assertTrue("non-latch key must remain held", dispatcher.isKeyHeld(WinVKey.VK_W))
    }

    @Test
    fun `multi-source PointerDispatcher preserves overlay MMB hold during hardware mouse sync`() {
        val port = FakePort()
        val pointer = PointerDispatcher(port, FakeScheduler())

        pointer.buttonDown(1, PointerProtocol.BUTTON_TERTIARY, PointerDispatcher.SOURCE_KBM_OVERLAY)
        assertTrue(pointer.hasExternalCameraHold())

        // Physical mouse hover with buttonState == 0 must not release overlay MMB.
        pointer.syncHardwareButtons(1, androidButtonState = 0)
        assertTrue(pointer.isButtonHeld(PointerProtocol.BUTTON_TERTIARY))
        assertEquals(listOf(Triple(1, PointerProtocol.BUTTON_TERTIARY, true)), port.buttons)

        pointer.releaseSource(1, PointerDispatcher.SOURCE_KBM_OVERLAY)
        assertFalse(pointer.isButtonHeld(PointerProtocol.BUTTON_TERTIARY))
        assertEquals(2, port.buttons.size)
        assertFalse(port.buttons.last().third)
    }
}
