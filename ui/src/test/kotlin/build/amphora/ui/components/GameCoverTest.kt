package build.amphora.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameCoverTest {
    @Test
    fun `monograms take the first letters of the first two words`() {
        assertEquals("HK", monogram("Hollow Knight"))
        assertEquals("C", monogram("celeste"))
        assertEquals("HL", monogram("half-life_2"))
        assertEquals("DS", monogram("  dark   souls III "))
    }

    @Test
    fun `cjk titles use their first character`() {
        assertEquals("原", monogram("原神"))
        assertEquals("仙", monogram("仙剑奇侠传 98 柔情版"))
    }

    @Test
    fun `an empty title still gets a mark`() {
        assertEquals("?", monogram(""))
        assertEquals("?", monogram(" -_. "))
    }

    @Test
    fun `cover art is stable per seed and varies across seeds`() {
        assertEquals(CoverArt.from("game-1"), CoverArt.from("game-1"))
        val arts = (1..64).map { CoverArt.from("game-$it") }
        assertTrue(arts.map { it.from }.toSet().size > 4)
        assertTrue(arts.map { it.pattern }.toSet().size == 4)
    }

    @Test
    fun `only artwork of the other orientation is letterboxed`() {
        // Steam header (460x215) in the 3:4 library sleeve: shown whole over a blurred fill.
        assertTrue(crossesOrientation(460f / 215f, 3f / 4f))
        // The same header in a 4:3 store card keeps the full-bleed crop.
        assertFalse(crossesOrientation(460f / 215f, 4f / 3f))
        // A portrait poster in a portrait sleeve crops as before.
        assertFalse(crossesOrientation(600f / 900f, 3f / 4f))
        // Near-square art is never letterboxed.
        assertFalse(crossesOrientation(1.05f, 3f / 4f))
        assertFalse(crossesOrientation(0f, 3f / 4f))
    }
}
