package build.amphora.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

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
 */
@Composable
public fun ModalLayer(active: Boolean = true) {
    val layers = LocalModalLayers.current
    DisposableEffect(layers, active) {
        if (active) layers.push()
        onDispose { if (active) layers.pop() }
    }
}
