package build.amphora.ui.theme

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmphoraLayoutTest {
    private fun layout(width: Int, height: Int) = amphoraLayoutFor(width.dp, height.dp)

    @Test
    fun `width classes break at 600 and 840`() {
        assertEquals(WidthClass.Compact, widthClassFor(599.dp))
        assertEquals(WidthClass.Medium, widthClassFor(600.dp))
        assertEquals(WidthClass.Medium, widthClassFor(839.dp))
        assertEquals(WidthClass.Expanded, widthClassFor(840.dp))
    }

    @Test
    fun `height class breaks at 480`() {
        assertEquals(HeightClass.Short, heightClassFor(479.dp))
        assertEquals(HeightClass.Regular, heightClassFor(480.dp))
    }

    @Test
    fun `an upright phone gets the bottom bar and compact content`() {
        assertEquals(AmphoraLayout(WidthClass.Compact, HeightClass.Regular, NavPlacement.Bottom), layout(360, 800))
        assertEquals(AmphoraLayout(WidthClass.Compact, HeightClass.Regular, NavPlacement.Bottom), layout(412, 915))
    }

    @Test
    fun `an upright small tablet keeps its full width under a bottom bar`() {
        // Legion Y700 upright: a rail would leave 552dp of content that still thought it was wide.
        assertEquals(AmphoraLayout(WidthClass.Medium, HeightClass.Regular, NavPlacement.Bottom), layout(640, 1024))
        assertEquals(AmphoraLayout(WidthClass.Medium, HeightClass.Regular, NavPlacement.Bottom), layout(687, 900))
    }

    @Test
    fun `the rail appears once the content beside it is no longer compact`() {
        assertEquals(AmphoraLayout(WidthClass.Medium, HeightClass.Regular, NavPlacement.Rail), layout(688, 900))
        assertEquals(AmphoraLayout(WidthClass.Medium, HeightClass.Regular, NavPlacement.Rail), layout(927, 640))
        assertEquals(AmphoraLayout(WidthClass.Expanded, HeightClass.Regular, NavPlacement.Rail), layout(928, 640))
        assertEquals(AmphoraLayout(WidthClass.Expanded, HeightClass.Regular, NavPlacement.Rail), layout(1280, 800))
    }

    @Test
    fun `a rail never sits beside compact content in a regular-height window`() {
        for (width in 320..1400) {
            val layout = layout(width, 800)
            if (layout.nav == NavPlacement.Rail) assertFalse("width $width", layout.compact)
        }
    }

    @Test
    fun `a phone on its side takes the rail, whatever its width class`() {
        assertEquals(AmphoraLayout(WidthClass.Medium, HeightClass.Short, NavPlacement.Rail), layout(800, 360))
        assertEquals(AmphoraLayout(WidthClass.Expanded, HeightClass.Short, NavPlacement.Rail), layout(932, 430))
        // A small 16:9 phone: the rail leaves compact content, and the height is still the scarce side.
        assertEquals(AmphoraLayout(WidthClass.Compact, HeightClass.Short, NavPlacement.Rail), layout(640, 360))
        assertEquals(AmphoraLayout(WidthClass.Compact, HeightClass.Short, NavPlacement.Rail), layout(480, 320))
    }

    @Test
    fun `a short sliver of a window keeps the bottom bar`() {
        assertEquals(AmphoraLayout(WidthClass.Compact, HeightClass.Short, NavPlacement.Bottom), layout(479, 320))
        assertEquals(AmphoraLayout(WidthClass.Compact, HeightClass.Short, NavPlacement.Bottom), layout(360, 300))
    }

    @Test
    fun `compact and short mirror the classes`() {
        assertTrue(layout(360, 800).compact)
        assertFalse(layout(360, 800).short)
        assertTrue(layout(800, 360).short)
        assertFalse(layout(800, 360).compact)
    }
}
