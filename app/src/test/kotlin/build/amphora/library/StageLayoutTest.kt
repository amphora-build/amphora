package build.amphora.library

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StageLayoutTest {
    @Test
    fun `a wide stage follows the hero ratio within its bounds`() {
        assertEquals(248.dp, spotlightStageHeight(600.dp))
        assertEquals(300.dp, spotlightStageHeight(1064.dp))
    }

    @Test
    fun `a phone stage stacks an art band over the text block`() {
        // 0.40 x 336 of art, 158 of text, rising 30 into the art's fade.
        assertEquals(336.dp * 0.40f + 158.dp - 30.dp, spotlightStageHeight(336.dp))
    }

    @Test
    fun `a short window gives the stage under half its viewport, whatever the width`() {
        assertEquals(360.dp * 0.46f, spotlightStageHeight(656.dp, shortViewport = 360.dp))
        assertEquals(360.dp * 0.46f, spotlightStageHeight(468.dp, shortViewport = 360.dp))
        // Never taller than the cap, never too small for the status, title and action rows.
        assertEquals(180.dp, spotlightStageHeight(900.dp, shortViewport = 470.dp))
        assertEquals(132.dp, spotlightStageHeight(400.dp, shortViewport = 260.dp))
    }

    @Test
    fun `a short stage leaves room for the header and a peek of the shelf`() {
        // 800 x 360 phone on its side: 92dp header band above, the shelf title below.
        val stage = spotlightStageHeight(656.dp, shortViewport = 360.dp)
        assertTrue(92.dp + stage < 360.dp - 64.dp)
        // The regular wide stage would have filled the window to its last pixel.
        assertTrue(92.dp + spotlightStageHeight(656.dp) >= 340.dp)
    }

    @Test
    fun `stages sit side by side when wide or when the window is short`() {
        assertTrue(stageSideBySide(600.dp, short = false))
        assertFalse(stageSideBySide(599.dp, short = false))
        assertTrue(stageSideBySide(468.dp, short = true))
    }

    @Test
    fun `shelf capsules show about four and a half across on wide content`() {
        assertEquals(168.dp, shelfCapsuleWidth(336.dp))
        assertEquals(176.dp, shelfCapsuleWidth(600.dp))
        assertEquals(1064.dp / 4.6f, shelfCapsuleWidth(1064.dp))
        assertEquals(232.dp, shelfCapsuleWidth(1400.dp))
    }
}
