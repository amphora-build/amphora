package build.amphora.sdk.internal.window

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackpadPointerTest {
    private sealed interface Emitted {
        data class MoveAbs(val x: Int, val y: Int) : Emitted

        data class ButtonDown(val button: Int) : Emitted

        data class ButtonUp(val button: Int, val minRemainingHoldMs: Long = 0L) : Emitted

        data class Tap(val button: Int) : Emitted

        data class Scroll(val vdelta: Int, val hdelta: Int) : Emitted

        data object ThreeFingerTap : Emitted
    }

    private fun newPointer(
        width: Int = 1280,
        height: Int = 720,
        sensitivity: Float = TrackpadPointer.DEFAULT_BASE_SENSITIVITY,
        scrollStepDp: Float = TrackpadPointer.DEFAULT_SCROLL_STEP_DP,
    ): Pair<TrackpadPointer, MutableList<Emitted>> {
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
        val pointer =
            TrackpadPointer(
                desktopWidth = width,
                desktopHeight = height,
                emitter = emitter,
                baseSensitivity = sensitivity,
                scrollStepDp = scrollStepDp,
            )
        return pointer to events
    }

    @Test
    fun `initializes at center of desktop and clamps on resize`() {
        val (pointer, _) = newPointer(1280, 720)
        assertEquals(640, pointer.cursorX)
        assertEquals(360, pointer.cursorY)

        pointer.resize(640, 480)
        assertEquals(639, pointer.cursorX)
        assertEquals(360, pointer.cursorY)
    }

    @Test
    fun `one-finger drag emits moveAbs without pressing buttons and clamps to bounds`() {
        val (pointer, events) = newPointer(1280, 720)
        pointer.onDown(0, 100f, 100f, timeMs = 0L)
        pointer.onMove(TouchPoint(0, 120f, 110f), timeMs = 30L)
        pointer.onUp(0, timeMs = 280L)

        assertEquals(1, events.size)
        val move = events.single() as Emitted.MoveAbs
        assertTrue("cursor moved right: ${move.x}", move.x > 640)
        assertTrue("cursor moved down: ${move.y}", move.y > 360)

        // Extreme swipe clamps strictly inside [0, width-1] x [0, height-1]
        pointer.onDown(0, 0f, 0f, timeMs = 400L)
        pointer.onMove(TouchPoint(0, 2000f, 2000f), timeMs = 420L)
        pointer.onUp(0, timeMs = 700L)
        assertEquals(1279, pointer.cursorX)
        assertEquals(719, pointer.cursorY)

        pointer.onDown(0, 2000f, 2000f, timeMs = 800L)
        pointer.onMove(TouchPoint(0, 0f, 0f), timeMs = 820L)
        pointer.onUp(0, timeMs = 1100L)
        assertEquals(0, pointer.cursorX)
        assertEquals(0, pointer.cursorY)
    }

    @Test
    fun `sub-pixel movements accumulate cleanly across small deltas`() {
        val (pointer, events) = newPointer(1280, 720, sensitivity = 1f)
        pointer.onDown(0, 0f, 0f, timeMs = 0L)
        var x = 0f
        var t = 0L
        repeat(10) {
            x += 0.3f
            t += 50L
            pointer.onMove(TouchPoint(0, x, 0f), timeMs = t)
        }
        pointer.onUp(0, timeMs = t + 50L)

        assertTrue("accumulated sub-pixel movement emitted moves", events.isNotEmpty())
        assertTrue("cursor advanced past 642, was ${pointer.cursorX}", pointer.cursorX >= 643)
        assertTrue(events.all { it is Emitted.MoveAbs })
    }

    @Test
    fun `one-finger quick tap emits moveAbs and delayed-hold primary tap`() {
        val (pointer, events) = newPointer(1280, 720)
        pointer.onDown(0, 50f, 50f, timeMs = 100L)
        pointer.onUp(0, timeMs = 240L)

        assertEquals(
            listOf(
                Emitted.MoveAbs(640, 360),
                Emitted.Tap(PointerProtocol.BUTTON_PRIMARY),
            ),
            events,
        )
    }

    @Test
    fun `double-tap and drag holds primary button during drag and releases on up`() {
        val (pointer, events) = newPointer(1280, 720)
        pointer.onDown(0, 100f, 100f, timeMs = 100L)
        pointer.onUp(0, timeMs = 160L)
        events.clear()

        pointer.onDown(0, 102f, 101f, timeMs = 260L)
        pointer.onMove(TouchPoint(0, 106f, 101f), timeMs = 275L)
        assertTrue(events.isEmpty())
        assertFalse(pointer.isDragging)

        pointer.onMove(TouchPoint(0, 130f, 115f), timeMs = 300L)
        assertTrue(pointer.isDragging)
        pointer.onMove(TouchPoint(0, 160f, 130f), timeMs = 330L)
        pointer.onUp(0, timeMs = 360L)
        assertFalse(pointer.isDragging)

        assertEquals(Emitted.MoveAbs(640, 360), events[0])
        assertEquals(Emitted.ButtonDown(PointerProtocol.BUTTON_PRIMARY), events[1])
        assertTrue(events.drop(2).dropLast(1).all { it is Emitted.MoveAbs })
        assertEquals(Emitted.ButtonUp(PointerProtocol.BUTTON_PRIMARY), events.last())
    }

    @Test
    fun `two-finger quick tap emits right click without spurious left click`() {
        val (pointer, events) = newPointer(1280, 720)
        pointer.onDown(0, 100f, 100f, timeMs = 100L)
        pointer.onPointerDown(1, 160f, 100f, timeMs = 115L)
        pointer.onPointerUp(1, timeMs = 190L)
        pointer.onUp(0, timeMs = 205L)

        assertEquals(
            listOf(
                Emitted.MoveAbs(640, 360),
                Emitted.Tap(PointerProtocol.BUTTON_SECONDARY),
            ),
            events,
        )
    }

    @Test
    fun `two-finger vertical drag emits wheel deltas and guards cursor briefly after lift`() {
        val (pointer, events) = newPointer(1280, 720, scrollStepDp = 20f)
        pointer.onDown(0, 100f, 200f, timeMs = 0L)
        pointer.onPointerDown(1, 160f, 200f, timeMs = 10L)

        pointer.onMove(TouchPoint(0, 100f, 150f), TouchPoint(1, 160f, 150f), timeMs = 40L)
        pointer.onMove(TouchPoint(0, 100f, 220f), TouchPoint(1, 160f, 220f), timeMs = 90L)
        pointer.onPointerUp(1, timeMs = 120L)
        pointer.onMove(TouchPoint(0, 125f, 240f), timeMs = 135L)
        pointer.onUp(0, timeMs = 150L)

        // Immediate single-finger touch inside 200ms post-scroll guard must not jerk cursor.
        pointer.onDown(0, 100f, 100f, timeMs = 200L)
        pointer.onMove(TouchPoint(0, 140f, 100f), timeMs = 220L)
        pointer.onUp(0, timeMs = 240L)

        assertEquals(640, pointer.cursorX)
        assertEquals(360, pointer.cursorY)
        assertEquals(
            listOf(
                Emitted.Scroll(-120, 0),
                Emitted.Scroll(-120, 0),
                Emitted.Scroll(120, 0),
                Emitted.Scroll(120, 0),
                Emitted.Scroll(120, 0),
            ),
            events,
        )
    }

    @Test
    fun `three-finger quick tap triggers keyboard callback`() {
        val (pointer, events) = newPointer(1280, 720)
        pointer.onDown(0, 100f, 100f, timeMs = 0L)
        pointer.onPointerDown(1, 150f, 100f, timeMs = 10L)
        pointer.onPointerDown(2, 200f, 100f, timeMs = 20L)
        pointer.onPointerUp(2, timeMs = 80L)
        pointer.onPointerUp(1, timeMs = 90L)
        pointer.onUp(0, timeMs = 100L)

        assertEquals(listOf(Emitted.ThreeFingerTap), events)
    }

    @Test
    fun `cancel during drag releases primary button cleanly`() {
        val (pointer, events) = newPointer(1280, 720)
        pointer.onDown(0, 100f, 100f, timeMs = 0L)
        pointer.onUp(0, timeMs = 50L)
        events.clear()

        pointer.onDown(0, 100f, 100f, timeMs = 120L)
        pointer.onMove(TouchPoint(0, 140f, 100f), timeMs = 150L)
        assertTrue(pointer.isDragging)

        pointer.onCancel()
        assertFalse(pointer.isDragging)
        assertEquals(Emitted.ButtonUp(PointerProtocol.BUTTON_PRIMARY), events.last())
    }

    @Test
    fun `touchMode lookup accepts trackpad and legacy touchpad key`() {
        assertEquals(TouchMode.Direct, TouchMode.of("direct"))
        assertEquals(TouchMode.Trackpad, TouchMode.of("trackpad"))
        assertEquals(TouchMode.Trackpad, TouchMode.of("touchpad"))
        assertEquals(TouchMode.Direct, TouchMode.of("unknown"))
    }
}
