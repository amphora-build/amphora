package build.amphora.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModalLayersTest {
    @Test
    fun `a page without modal surfaces is not modal`() {
        val layers = ModalLayers()
        assertEquals(0, layers.depth)
        assertFalse(layers.active)
    }

    @Test
    fun `layers nest and unwind in any order`() {
        val layers = ModalLayers()
        layers.push() // a side sheet
        layers.push() // a menu inside it
        assertEquals(2, layers.depth)
        assertTrue(layers.active)
        layers.pop()
        assertTrue(layers.active)
        layers.pop()
        assertFalse(layers.active)
    }

    @Test
    fun `a stray pop never wedges the count below zero`() {
        val layers = ModalLayers()
        layers.pop()
        assertEquals(0, layers.depth)
        layers.push()
        assertTrue(layers.active)
    }
}
