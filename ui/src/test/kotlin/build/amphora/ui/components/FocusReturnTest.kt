package build.amphora.ui.components

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.focus.FocusRequester
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusReturnTest {
    private fun entry(depth: Int = 0) = FocusEntry(FocusRequester(), depth, scope = null)

    @Test
    fun `a sheet returns to the page stop that opened it, not to its own rows`() {
        val memory = FocusMemory()
        val card = entry(depth = 0)
        val row = entry(depth = 1)
        memory.onFocused(card)
        // The sheet's row takes focus; the card's blur may arrive before or after.
        memory.onFocused(row)
        memory.onBlurred(card)
        assertSame(row, memory.focused)
        assertSame(card, memory.opener(0))
        // Closing disposes the row: focus is nowhere, the card is still the opener.
        memory.forget(row)
        assertNull(memory.focused)
        assertSame(card, memory.opener(0))
        assertNull(memory.opener(1))
    }

    @Test
    fun `a disposed stop is never an opener`() {
        val memory = FocusMemory()
        val card = entry()
        memory.onFocused(card)
        memory.forget(card)
        assertNull(memory.focused)
        assertNull(memory.opener(0))
    }

    @Test
    fun `focus returns only with keys, without a replacing layer, and while nothing else took it`() {
        assertTrue(shouldReturnFocus(touchMode = false, layerOpenedSince = false, focusedDepth = null, layerDepth = 1))
        // Focus still inside the closing surface (its exit animation runs).
        assertTrue(shouldReturnFocus(touchMode = false, layerOpenedSince = false, focusedDepth = 1, layerDepth = 1))
        assertFalse(shouldReturnFocus(touchMode = true, layerOpenedSince = false, focusedDepth = null, layerDepth = 1))
        // A menu item opened a sheet: the sheet owns focus now.
        assertFalse(shouldReturnFocus(touchMode = false, layerOpenedSince = true, focusedDepth = null, layerDepth = 1))
        // The closing action moved focus on the page itself.
        assertFalse(shouldReturnFocus(touchMode = false, layerOpenedSince = false, focusedDepth = 0, layerDepth = 1))
    }

    @Test
    fun `a destination restores only what it saved, once`() {
        val fresh = FocusReturnState(mutableStateOf(null))
        assertFalse(fresh.pending)
        val saved = mutableStateOf<Long?>(null)
        FocusReturnState(saved).onFocused(42L)
        // Composed again after Back: the saved stop is pending until it (or anything) takes focus.
        val returning = FocusReturnState(saved)
        assertTrue(returning.pending)
        returning.onFocused(7L)
        assertFalse(returning.pending)
        assertTrue(saved.value == 7L)
    }
}
