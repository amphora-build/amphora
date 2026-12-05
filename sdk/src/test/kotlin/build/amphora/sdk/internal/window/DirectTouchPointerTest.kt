package build.amphora.sdk.internal.window

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectTouchPointerTest {
    private sealed interface Emitted {
        data class MoveAbs(val x: Int, val y: Int) : Emitted

        data class ButtonDown(val button: Int) : Emitted

        data class ButtonUp(val button: Int, val minRemainingHoldMs: Long) : Emitted

        data class Tap(val button: Int) : Emitted

        data class Scroll(val vdelta: Int, val hdelta: Int) : Emitted

        data object ThreeFingerTap : Emitted
    }

    private fun newDirect(
        width: Int = 1280,
        height: Int = 720,
    ): Triple<DirectTouchPointer, FakePointerScheduler, MutableList<Emitted>> {
        val events = ArrayList<Emitted>()
        val emitter =
            object : PointerEmitter {
                override fun moveAbs(x: Int, y: Int) {
                    events += Emitted.MoveAbs(x, y)
                }

                override fun buttonDown(button: Int) {
                    events += Emitted.ButtonDown(button)
                }

                override fun buttonUp(button: Int, minRemainingHoldMs: Long) {
                    events += Emitted.ButtonUp(button, minRemainingHoldMs)
                }

                override fun tap(button: Int) {
                    events += Emitted.Tap(button)
                }

                override fun scroll(vdelta: Int, hdelta: Int) {
                    events += Emitted.Scroll(vdelta, hdelta)
                }

                override fun onThreeFingerTap() {
                    events += Emitted.ThreeFingerTap
                }
            }
        val scheduler = FakePointerScheduler()
        val pointer = DirectTouchPointer(width, height, emitter, scheduler)
        return Triple(pointer, scheduler, events)
    }

    @Test
    fun `quick tap pre-hovers immediately and emits synthetic tap with full hold`() {
        val (pointer, scheduler, events) = newDirect()
        pointer.onDown(DirectTouchSample(0, 320, 240, 100f, 80f), timeMs = 0L)
        assertEquals(listOf(Emitted.MoveAbs(320, 240)), events)
        assertFalse(pointer.isHoldingPrimary)

        scheduler.advanceBy(25L)
        pointer.onUp(0, timeMs = 25L)
        scheduler.advanceBy(100L) // press timer was cancelled cleanly

        assertEquals(
            listOf(
                Emitted.MoveAbs(320, 240),
                Emitted.MoveAbs(320, 240),
                Emitted.Tap(PointerProtocol.BUTTON_PRIMARY),
            ),
            events,
        )
    }

    @Test
    fun `medium tap enforces minimum click hold with zero dead zone`() {
        val (pointer, scheduler, events) = newDirect()
        pointer.onDown(DirectTouchSample(0, 400, 300, 100f, 80f), timeMs = 0L)
        scheduler.advanceBy(45L)
        assertTrue(pointer.isHoldingPrimary)

        // Lifting 10ms after press committed -> requests 40ms remaining hold so total >= 50ms.
        pointer.onUp(0, timeMs = 55L)
        assertFalse(pointer.isHoldingPrimary)
        assertEquals(
            listOf(
                Emitted.MoveAbs(400, 300),
                Emitted.ButtonDown(PointerProtocol.BUTTON_PRIMARY),
                Emitted.ButtonUp(PointerProtocol.BUTTON_PRIMARY, minRemainingHoldMs = 40L),
            ),
            events,
        )
    }

    @Test
    fun `double-tap snaps second click to first tap pixel despite finger jitter`() {
        val (pointer, _, events) = newDirect()
        pointer.onDown(DirectTouchSample(0, 500, 400, 100f, 100f), timeMs = 0L)
        pointer.onUp(0, timeMs = 20L)
        events.clear()

        // Second tap 100ms later, drifted by 6dp and 12 desktop pixels -> snapped to (500, 400).
        pointer.onDown(DirectTouchSample(0, 512, 408, 106f, 103f), timeMs = 120L)
        pointer.onUp(0, timeMs = 140L)

        assertEquals(Emitted.MoveAbs(500, 400), events[0])
        assertEquals(Emitted.Tap(PointerProtocol.BUTTON_PRIMARY), events.last())
    }

    @Test
    fun `two-finger quick tap cancels pending left press and emits right click`() {
        val (pointer, scheduler, events) = newDirect()
        pointer.onDown(DirectTouchSample(0, 500, 400, 100f, 100f), timeMs = 0L)
        scheduler.advanceBy(15L)
        pointer.onPointerDown(DirectTouchSample(1, 600, 400, 140f, 100f), timeMs = 15L)
        scheduler.advanceBy(60L)
        pointer.onPointerUp(1)
        pointer.onUp(0, timeMs = 85L)

        assertEquals(
            listOf(
                Emitted.MoveAbs(500, 400),
                Emitted.Tap(PointerProtocol.BUTTON_SECONDARY),
            ),
            events,
        )
    }

    @Test
    fun `two-finger vertical drag emits wheel events without left click`() {
        val (pointer, _, events) = newDirect()
        pointer.onDown(DirectTouchSample(0, 500, 400, 100f, 200f), timeMs = 0L)
        pointer.onPointerDown(DirectTouchSample(1, 600, 400, 150f, 200f), timeMs = 10L)
        pointer.onMove(
            listOf(
                DirectTouchSample(0, 500, 350, 100f, 150f),
                DirectTouchSample(1, 600, 350, 150f, 150f),
            ),
            timeMs = 40L,
        )
        pointer.onPointerUp(1)
        pointer.onUp(0, timeMs = 60L)

        assertEquals(
            listOf(
                Emitted.MoveAbs(500, 400),
                Emitted.Scroll(-120, 0),
                Emitted.Scroll(-120, 0),
            ),
            events,
        )
    }

    @Test
    fun `three-finger tap triggers soft keyboard callback`() {
        val (pointer, _, events) = newDirect()
        pointer.onDown(DirectTouchSample(0, 500, 400, 100f, 200f), timeMs = 0L)
        pointer.onPointerDown(DirectTouchSample(1, 550, 400, 130f, 200f), timeMs = 10L)
        pointer.onPointerDown(DirectTouchSample(2, 600, 400, 160f, 200f), timeMs = 20L)
        pointer.onPointerUp(2)
        pointer.onPointerUp(1)
        pointer.onUp(0, timeMs = 90L)

        assertEquals(
            listOf(
                Emitted.MoveAbs(500, 400),
                Emitted.ThreeFingerTap,
            ),
            events,
        )
    }
}
