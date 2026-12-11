package build.amphora.sdk.internal.window

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RtsTouchPointerTest {
    private class FakeEmitter : PointerEmitter {
        val events = ArrayList<String>()

        override fun moveAbs(x: Int, y: Int) {
            events += "abs($x,$y)"
        }

        override fun moveRel(dx: Int, dy: Int) {
            events += "rel($dx,$dy)"
        }

        override fun buttonDown(button: Int) {
            events += "down($button)"
        }

        override fun buttonUp(button: Int, minRemainingHoldMs: Long) {
            events += "up($button)"
        }

        override fun tap(button: Int) {
            events += "tap($button)"
        }

        override fun scroll(vdelta: Int, hdelta: Int) {
            events += "wheel($vdelta,$hdelta)"
        }

        override fun onThreeFingerTap() {
            events += "3tap"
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

        fun advanceTo(t: Long) {
            now = t
            while (true) {
                val next = entries.filter { !it.cancelled && it.runAt <= now }.minByOrNull { it.runAt } ?: break
                entries.remove(next)
                next.task.run()
            }
        }
    }

    private fun s(id: Int, x: Float, y: Float, dx: Int = x.toInt(), dy: Int = y.toInt()) =
        DirectTouchSample(id = id, desktopX = dx, desktopY = dy, xDp = x, yDp = y)

    @Test
    fun `two-finger spread emits pinch wheel zoom anchored at midpoint without LMB`() {
        val emitter = FakeEmitter()
        val scheduler = FakeScheduler()
        val rts = RtsTouchPointer(1280, 720, emitter, scheduler)

        rts.onDown(s(0, 100f, 100f, 400, 300), 0L)
        rts.onPointerDown(s(1, 140f, 100f, 500, 300), 20L)
        scheduler.advanceTo(60L)
        assertFalse("Landing 2nd finger must cancel LMB dwell", emitter.events.any { it.startsWith("down(1)") })

        // Spread fingers symmetrically by +40dp (midpoint stays fixed -> pure pinch).
        rts.onMove(listOf(s(0, 80f, 100f, 360, 300), s(1, 160f, 100f, 540, 300)), 60L)
        rts.onPointerUp(1, 100L)
        rts.onUp(0, 110L)

        assertTrue(emitter.events.contains("abs(450,300)"))
        assertTrue(emitter.events.any { it == "wheel(120,0)" })
        assertFalse(emitter.events.contains("down(3)"))
    }

    @Test
    fun `two-finger parallel drag holds MMB and emits REL_MOVE for 3D camera orbit`() {
        val emitter = FakeEmitter()
        val scheduler = FakeScheduler()
        val rts = RtsTouchPointer(1280, 720, emitter, scheduler)

        rts.onDown(s(0, 100f, 100f), 0L)
        rts.onPointerDown(s(1, 140f, 100f), 15L)

        // Move both fingers right together by +30dp (span unchanged -> pure pan).
        rts.onMove(listOf(s(0, 130f, 100f), s(1, 170f, 100f)), 40L)
        rts.onMove(listOf(s(0, 150f, 110f), s(1, 190f, 110f)), 70L)
        assertTrue(rts.isPanningCamera)
        assertTrue(emitter.events.contains("down(3)"))
        assertTrue(emitter.events.any { it.startsWith("rel(") })

        rts.onPointerUp(1, 100L)
        assertFalse(rts.isPanningCamera)
        assertTrue(emitter.events.contains("up(3)"))
        rts.onUp(0, 120L)

        // Post-gesture guard suppresses stray tap within 200ms after pan.
        val countBefore = emitter.events.size
        rts.onDown(s(2, 160f, 110f), 160L)
        rts.onUp(2, 190L)
        assertEquals(countBefore, emitter.events.size)
    }

    @Test
    fun `two-finger quick tap emits right click`() {
        val emitter = FakeEmitter()
        val scheduler = FakeScheduler()
        val rts = RtsTouchPointer(1280, 720, emitter, scheduler)

        rts.onDown(s(0, 100f, 100f), 0L)
        rts.onPointerDown(s(1, 130f, 100f), 10L)
        rts.onPointerUp(1, 80L)
        rts.onUp(0, 90L)

        assertTrue(emitter.events.contains("tap(2)"))
        assertFalse(emitter.events.contains("down(1)"))
    }

    @Test
    fun `single-finger drag routes to REL_MOVE without LMB when external camera hold or hidden cursor is active`() {
        val emitter = FakeEmitter()
        val scheduler = FakeScheduler()
        var cameraActive = true
        val rts = RtsTouchPointer(1280, 720, emitter, scheduler, isExternalCameraActive = { cameraActive })

        rts.onDown(s(0, 100f, 100f), 0L)
        scheduler.advanceTo(80L)
        rts.onMove(listOf(s(0, 125f, 110f)), 90L)
        rts.onUp(0, 120L)

        assertFalse(emitter.events.any { it.startsWith("down(1)") || it.startsWith("tap(1)") })
        assertTrue(emitter.events.any { it.startsWith("rel(") })
        cameraActive = false
    }
}
