package build.amphora.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusContractTest {
    @Test
    fun `focus shows only outside touch mode`() {
        assertTrue(focusVisible(focused = true, touchMode = false))
        assertFalse(focusVisible(focused = true, touchMode = true))
        assertFalse(focusVisible(focused = false, touchMode = false))
        assertFalse(focusVisible(focused = false, touchMode = true))
    }

    @Test
    fun `a press sinks and shown focus lifts`() {
        assertEquals(0.97f, pressScaleTarget(true, false, motion = true, pressedScale = 0.97f, focusedScale = 1.03f))
        assertEquals(1.03f, pressScaleTarget(false, true, motion = true, pressedScale = 0.97f, focusedScale = 1.03f))
        assertEquals(1f, pressScaleTarget(false, false, motion = true, pressedScale = 0.97f, focusedScale = 1.03f))
    }

    @Test
    fun `a press wins over focus`() {
        assertEquals(0.97f, pressScaleTarget(true, true, motion = true, pressedScale = 0.97f, focusedScale = 1.03f))
    }

    @Test
    fun `nothing moves when motion is off or the surface is disabled`() {
        assertEquals(1f, pressScaleTarget(true, true, motion = false, pressedScale = 0.97f, focusedScale = 1.03f))
        assertEquals(1f, pressScaleTarget(true, false, motion = false, pressedScale = 0.97f, focusedScale = 1.03f))
        assertEquals(1f, pressScaleTarget(false, true, motion = false, pressedScale = 0.97f, focusedScale = 1.03f))
    }
}
