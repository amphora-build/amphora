package build.amphora.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView

/**
 * How many modal surfaces (side sheets, dialogs, menus) are open over a window's page. A host that
 * reads keys at the window, ahead of Compose focus (controller shoulder and face shortcuts), checks
 * [active] before acting: a shortcut that belongs to the page must not fire through a sheet, and
 * the legend must not advertise it. [depth] is snapshot state, so composables that read it follow.
 */
@Stable
public class ModalLayers {
    /** Open modal surfaces; 0 when the page itself has the keys. */
    public var depth: Int by mutableIntStateOf(0)
        private set

    /** True while at least one modal surface is open. */
    public val active: Boolean get() = depth > 0

    /** A modal surface opened. Pair every call with one [pop]. */
    public fun push() {
        depth++
    }

    /** A modal surface closed. Never goes below zero, so a stray call cannot wedge the count. */
    public fun pop() {
        if (depth > 0) depth--
    }
}

/**
 * The window's [ModalLayers]. The default is a counter nobody reads, for hosts without window-level
 * shortcuts (the in-session menu, a dialog shown from a bare `ComposeView`); a host with them
 * provides its own instance and consults it.
 */
public val LocalModalLayers: ProvidableCompositionLocal<ModalLayers> = staticCompositionLocalOf { ModalLayers() }

/**
 * Marks a modal surface as open in [LocalModalLayers] while this call is composed and [active].
 * Every modal component of `:ui` ([AmphoraSideSheet], [AmphoraDialog], [AmphoraMenu]) calls it, so
 * screens never count layers by hand.
 *
 * It also hands focus back: the focus stop that opened the surface (the last one focused beside
 * this call) takes focus again when the surface closes, so a controller lands on the row it left
 * instead of the window's top-left. Only in key / controller mode, and not when another surface
 * replaced this one (a menu item that opens a sheet: the sheet returns to the menu's opener).
 */
@Composable
public fun ModalLayer(active: Boolean = true) {
    val layers = LocalModalLayers.current
    val memory = LocalFocusMemory.current
    val parentDepth = LocalModalDepth.current
    val inputMode = LocalInputModeManager.current
    val view = LocalView.current
    DisposableEffect(layers, active) {
        if (!active) return@DisposableEffect onDispose {}
        layers.push()
        val opener = memory.opener(parentDepth)
        onDispose {
            layers.pop()
            if (opener == null) return@onDispose
            val depthAfter = layers.depth
            // After this frame's changes land: the surface's own rows let go, a replacing layer opens.
            view.post {
                val returns = shouldReturnFocus(
                    touchMode = inputMode.inputMode == InputMode.Touch,
                    layerOpenedSince = layers.depth > depthAfter,
                    focusedDepth = memory.focused?.depth,
                    layerDepth = parentDepth + 1,
                )
                if (returns) opener.requester.requestFocus()
            }
        }
    }
}
