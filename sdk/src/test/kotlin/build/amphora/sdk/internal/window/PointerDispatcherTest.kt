package build.amphora.sdk.internal.window

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal class FakePointerScheduler : PointerScheduler {
    private data class Entry(val dueMs: Long, val task: Runnable, var cancelled: Boolean = false)

    var nowMs: Long = 0L
        private set

    private val entries = ArrayList<Entry>()

    override fun schedule(delayMs: Long, task: Runnable): DelayedTask {
        val entry = Entry(nowMs + delayMs, task)
        entries += entry
        return DelayedTask { entry.cancelled = true }
    }

    fun advanceBy(deltaMs: Long) {
        nowMs += deltaMs
        while (true) {
            val next = entries.filter { !it.cancelled && it.dueMs <= nowMs }.minByOrNull { it.dueMs } ?: break
            entries.remove(next)
            next.task.run()
        }
    }
}

class PointerDispatcherTest {
    private sealed interface Call {
        data class Abs(val x: Int, val y: Int) : Call

        data class Rel(val dx: Int, val dy: Int) : Call

        data class Btn(val button: Int, val down: Boolean) : Call

        data class Wheel(val vdelta: Int, val hdelta: Int) : Call
    }

    private fun newDispatcher(holdMs: Long = 50L): Triple<PointerDispatcher, FakePointerScheduler, MutableList<Call>> {
        val calls = ArrayList<Call>()
        val port =
            object : DriverPort {
                override fun desktopChanged(width: Int, height: Int) = Unit

                override fun configChanged(dpi: Int) = Unit

                override fun surfaceChanged(hwnd: Int, surface: Surface?, opengl: Boolean) = Unit

                override fun pointerMoveAbs(hwnd: Int, x: Int, y: Int): Boolean {
                    calls += Call.Abs(x, y)
                    return true
                }

                override fun pointerMoveRel(hwnd: Int, dx: Int, dy: Int): Boolean {
                    calls += Call.Rel(dx, dy)
                    return true
                }

                override fun pointerButton(hwnd: Int, button: Int, down: Boolean): Boolean {
                    calls += Call.Btn(button, down)
                    return true
                }

                override fun pointerWheel(hwnd: Int, vdelta: Int, hdelta: Int): Boolean {
                    calls += Call.Wheel(vdelta, hdelta)
                    return true
                }

                override fun key(hwnd: Int, action: Int, keyCode: Int, metaState: Int): Boolean = true
            }
        val scheduler = FakePointerScheduler()
        return Triple(PointerDispatcher(port, scheduler, tapHoldMs = holdMs), scheduler, calls)
    }

    @Test
    fun `tap holds button for configured dwell before releasing`() {
        val (dispatcher, scheduler, calls) = newDispatcher(holdMs = 50L)

        dispatcher.tap(1, PointerProtocol.BUTTON_PRIMARY)
        assertTrue(dispatcher.isButtonHeld(PointerProtocol.BUTTON_PRIMARY))
        assertEquals(listOf(Call.Btn(PointerProtocol.BUTTON_PRIMARY, true)), calls)

        scheduler.advanceBy(49L)
        assertTrue(dispatcher.isButtonHeld(PointerProtocol.BUTTON_PRIMARY))
        assertEquals(1, calls.size)

        scheduler.advanceBy(1L)
        assertFalse(dispatcher.isButtonHeld(PointerProtocol.BUTTON_PRIMARY))
        assertEquals(
            listOf(
                Call.Btn(PointerProtocol.BUTTON_PRIMARY, true),
                Call.Btn(PointerProtocol.BUTTON_PRIMARY, false),
            ),
            calls,
        )
    }

    @Test
    fun `subsequent move flushes pending tap release first so clicks never turn into drags`() {
        val (dispatcher, scheduler, calls) = newDispatcher(holdMs = 50L)

        dispatcher.tap(1, PointerProtocol.BUTTON_PRIMARY)
        scheduler.advanceBy(10L)
        dispatcher.moveAbs(1, 500, 300)
        scheduler.advanceBy(100L) // original timer must be cancelled and not double-release

        assertEquals(
            listOf(
                Call.Btn(PointerProtocol.BUTTON_PRIMARY, true),
                Call.Btn(PointerProtocol.BUTTON_PRIMARY, false),
                Call.Abs(500, 300),
            ),
            calls,
        )
    }

    @Test
    fun `syncHardwareButtons is idempotent across duplicate Android events and supports all 5 buttons`() {
        val (dispatcher, _, calls) = newDispatcher()

        val primaryAndBack = PointerDispatcher.ANDROID_BUTTON_PRIMARY or PointerDispatcher.ANDROID_BUTTON_BACK
        dispatcher.syncHardwareButtons(1, primaryAndBack)
        // Duplicate mask from onGenericMotionEvent + onTouchEvent must emit nothing.
        dispatcher.syncHardwareButtons(1, primaryAndBack)
        dispatcher.syncHardwareButtons(1, PointerDispatcher.ANDROID_BUTTON_SECONDARY)
        dispatcher.releaseAll(1)

        assertEquals(
            listOf(
                Call.Btn(PointerProtocol.BUTTON_PRIMARY, true),
                Call.Btn(PointerProtocol.BUTTON_BACK, true),
                Call.Btn(PointerProtocol.BUTTON_PRIMARY, false),
                Call.Btn(PointerProtocol.BUTTON_SECONDARY, true),
                Call.Btn(PointerProtocol.BUTTON_BACK, false),
                Call.Btn(PointerProtocol.BUTTON_SECONDARY, false),
            ),
            calls,
        )
        assertFalse(dispatcher.hasHeldButtons)
    }
}
