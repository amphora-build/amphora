package build.amphora.shell

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerShortcutsTest {
    private val page = ShortcutState()

    @Test
    fun `only the shell's buttons are pad buttons`() {
        assertEquals(PadButton.X, PadButton.of(KeyEvent.KEYCODE_BUTTON_X))
        assertEquals(PadButton.Y, PadButton.of(KeyEvent.KEYCODE_BUTTON_Y))
        assertEquals(PadButton.View, PadButton.of(KeyEvent.KEYCODE_BUTTON_SELECT))
        assertEquals(PadButton.LB, PadButton.of(KeyEvent.KEYCODE_BUTTON_L1))
        assertEquals(PadButton.RB, PadButton.of(KeyEvent.KEYCODE_BUTTON_R1))
        // A, B and the D-pad belong to focus and Back, never to the shell.
        assertNull(PadButton.of(KeyEvent.KEYCODE_BUTTON_A))
        assertNull(PadButton.of(KeyEvent.KEYCODE_BUTTON_B))
        assertNull(PadButton.of(KeyEvent.KEYCODE_DPAD_LEFT))
        assertNull(PadButton.of(KeyEvent.KEYCODE_ENTER))
    }

    @Test
    fun `shoulders walk the app tabs on a plain page`() {
        assertEquals(PadRoute.ShellTab(-1), routePad(PadButton.LB, page))
        assertEquals(PadRoute.ShellTab(1), routePad(PadButton.RB, page))
    }

    @Test
    fun `a screen's own tab strip takes the shoulders first`() {
        val tabbed = page.copy(pageTabs = true)
        assertEquals(PadRoute.PageTab(-1), routePad(PadButton.LB, tabbed))
        assertEquals(PadRoute.PageTab(1), routePad(PadButton.RB, tabbed))
    }

    @Test
    fun `Y searches only where the screen in front has a search field`() {
        assertEquals(PadRoute.Pass, routePad(PadButton.Y, page))
        assertEquals(PadRoute.Search, routePad(PadButton.Y, page.copy(search = true)))
    }

    @Test
    fun `X and View act only when something offers them`() {
        assertEquals(PadRoute.Pass, routePad(PadButton.X, page))
        assertEquals(PadRoute.Quick, routePad(PadButton.X, page.copy(quick = true)))
        assertEquals(PadRoute.Pass, routePad(PadButton.View, page))
        assertEquals(PadRoute.Held, routePad(PadButton.View, page.copy(held = true)))
    }

    @Test
    fun `nothing reaches the page through a modal surface`() {
        val everything = ShortcutState(modal = true, quick = true, held = true, pageTabs = true, search = true)
        PadButton.entries.forEach { button ->
            assertEquals(button.name, PadRoute.Pass, routePad(button, everything))
        }
        PadButton.entries.forEach { button ->
            assertEquals(button.name, PadRoute.Pass, routePad(button, ShortcutState(modal = true)))
        }
    }

    @Test
    fun `the plain legend has no search and no quick actions`() {
        assertEquals(listOf(PadHint.SwitchTab, PadHint.Select, PadHint.Back), hintsFor(page))
    }

    @Test
    fun `the legend lists everything on offer, in a fixed order`() {
        assertEquals(
            listOf(PadHint.SwitchTab, PadHint.Select, PadHint.Quick, PadHint.Held, PadHint.Back, PadHint.Search),
            hintsFor(ShortcutState(quick = true, held = true, pageTabs = true, search = true)),
        )
    }

    @Test
    fun `under a modal surface the legend keeps only select and back`() {
        assertEquals(
            listOf(PadHint.Select, PadHint.Back),
            hintsFor(ShortcutState(modal = true, quick = true, held = true, pageTabs = true, search = true)),
        )
    }

    @Test
    fun `the legend never promises a key the router would pass`() {
        val states = (0 until 32).map { bits ->
            ShortcutState(
                modal = bits and 1 != 0,
                quick = bits and 2 != 0,
                held = bits and 4 != 0,
                pageTabs = bits and 8 != 0,
                search = bits and 16 != 0,
            )
        }
        states.forEach { state ->
            val hints = hintsFor(state)
            val taken = { button: PadButton -> routePad(button, state) != PadRoute.Pass }
            assertEquals("$state", PadHint.Quick in hints, taken(PadButton.X))
            assertEquals("$state", PadHint.Held in hints, taken(PadButton.View))
            assertEquals("$state", PadHint.Search in hints, taken(PadButton.Y))
            assertEquals("$state", PadHint.SwitchTab in hints, taken(PadButton.LB))
            assertEquals("$state", PadHint.SwitchTab in hints, taken(PadButton.RB))
            assertTrue("$state", PadHint.Select in hints)
            assertTrue("$state", PadHint.Back in hints)
        }
    }

    @Test
    fun `stepping wraps around both ends`() {
        val tabs = listOf("library", "store", "settings")
        assertEquals("store", tabs.stepFrom("library", 1))
        assertEquals("settings", tabs.stepFrom("library", -1))
        assertEquals("library", tabs.stepFrom("settings", 1))
        assertFalse(tabs.stepFrom("store", 1) == "store")
    }
}
