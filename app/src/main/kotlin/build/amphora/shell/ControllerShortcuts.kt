package build.amphora.shell

import android.view.InputDevice
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import build.amphora.R
import build.amphora.ui.components.Hairline
import build.amphora.ui.components.ModalLayers
import build.amphora.ui.theme.Amphora
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/** The controller buttons the shell routes at the window, ahead of Compose focus. */
enum class PadButton {
    X,
    Y,
    View,
    LB,
    RB,
    ;

    companion object {
        fun of(keyCode: Int): PadButton? = when (keyCode) {
            AndroidKeyEvent.KEYCODE_BUTTON_X -> X
            AndroidKeyEvent.KEYCODE_BUTTON_Y -> Y
            AndroidKeyEvent.KEYCODE_BUTTON_SELECT -> View
            AndroidKeyEvent.KEYCODE_BUTTON_L1 -> LB
            AndroidKeyEvent.KEYCODE_BUTTON_R1 -> RB
            else -> null
        }
    }
}

/**
 * What the window-level shortcuts can act on right now. The key router ([routePad]) and the
 * on-screen legend ([hintsFor]) are both functions of this one value, so the legend can never
 * promise a key the router would not take.
 */
data class ShortcutState(
    /** A side sheet, dialog or menu is open over the page: the page's shortcuts stand down. */
    val modal: Boolean = false,
    /** The focused element offers quick actions. */
    val quick: Boolean = false,
    /** A toast with an action is showing. */
    val held: Boolean = false,
    /** The resumed screen has a tab strip of its own. */
    val pageTabs: Boolean = false,
    /** The resumed screen has a search field. */
    val search: Boolean = false,
)

/** Where a routed pad button goes. */
sealed interface PadRoute {
    /** Not a shell shortcut right now: the key continues to the focused element. */
    data object Pass : PadRoute

    /** X: the focused element's quick actions. */
    data object Quick : PadRoute

    /** View: the visible toast's action. */
    data object Held : PadRoute

    /** LB / RB on a screen with its own tab strip: step it by [delta]. */
    data class PageTab(val delta: Int) : PadRoute

    /** LB / RB anywhere else: step the app's tabs by [delta]. */
    data class ShellTab(val delta: Int) : PadRoute

    /** Y: the resumed screen's own search field. */
    data object Search : PadRoute
}

/**
 * Routes [button] for [state]. Under a modal surface every shell shortcut passes: tabs must not
 * switch, and the page must not search or open quick actions, behind an open sheet. Y is taken
 * only where the screen in front registered a search field; it never jumps to another tab.
 */
fun routePad(button: PadButton, state: ShortcutState): PadRoute = when {
    state.modal -> PadRoute.Pass
    button == PadButton.X -> if (state.quick) PadRoute.Quick else PadRoute.Pass
    button == PadButton.View -> if (state.held) PadRoute.Held else PadRoute.Pass
    button == PadButton.Y -> if (state.search) PadRoute.Search else PadRoute.Pass
    else -> {
        val delta = if (button == PadButton.LB) -1 else 1
        if (state.pageTabs) PadRoute.PageTab(delta) else PadRoute.ShellTab(delta)
    }
}

/** One entry of the controller legend, in display order. */
enum class PadHint { SwitchTab, Select, Quick, Held, Back, Search }

/**
 * The legend for [state]: exactly what [routePad] (plus A and B, which focus and Back handle)
 * would act on. A modal surface leaves only its own keys.
 */
fun hintsFor(state: ShortcutState): List<PadHint> = buildList {
    if (!state.modal) add(PadHint.SwitchTab)
    add(PadHint.Select)
    if (!state.modal && state.quick) add(PadHint.Quick)
    if (!state.modal && state.held) add(PadHint.Held)
    add(PadHint.Back)
    if (!state.modal && state.search) add(PadHint.Search)
}

/**
 * Controller input seen at the window, before Compose focus routing: shoulder and face shortcuts
 * must work even when nothing is focused yet (touch mode), which Compose key modifiers never see.
 * [MainActivity] feeds it; the shell collects it.
 */
object ControllerInput {
    /** App tab steps (-1 / +1) asked for by LB / RB. */
    val tabSteps = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    val active = MutableStateFlow(false)

    /** Modal surfaces open in the app window; the shell provides it as `LocalModalLayers`. */
    val modalLayers = ModalLayers()

    /** Whether the focused element offers quick actions (X), for the legend. */
    val quickAvailable = MutableStateFlow(false)
    private var quickOwner: Any? = null
    private var quickAction: (() -> Unit)? = null

    /** An action a controller key runs while it is on screen (the toast's Undo), with its label. */
    class HeldAction(val label: String, val run: () -> Unit)

    /** The visible toast's action, run by View / Select so Undo never needs touch or focus. */
    val messageAction = MutableStateFlow<HeldAction?>(null)

    /** Page-local tab strips, innermost last: LB / RB step these before the app's own tabs. */
    private val pageTabs = ArrayList<Pair<Any, (Int) -> Unit>>()

    /** Search fields of resumed screens, innermost last: Y enters the last one. */
    private val searchTargets = ArrayList<Pair<Any, () -> Unit>>()

    /** Whether the screen in front has a search field (Y), for the legend. */
    val searchAvailable = MutableStateFlow(false)

    /** [owner] (a resumed screen with tabs) takes LB / RB as [step] (-1 / +1); null withdraws it. */
    fun registerPageTabs(owner: Any, step: ((Int) -> Unit)?) {
        pageTabs.removeAll { it.first === owner }
        if (step != null) pageTabs += owner to step
    }

    /** [owner] (a resumed screen with a search field) takes Y as [activate]; null withdraws it. */
    fun registerSearch(owner: Any, activate: (() -> Unit)?) {
        searchTargets.removeAll { it.first === owner }
        if (activate != null) searchTargets += owner to activate
        searchAvailable.value = searchTargets.isNotEmpty()
    }

    /** [owner] (a focused game card) offers [action] on X; null withdraws its offer. */
    fun offerQuick(owner: Any, action: (() -> Unit)?) {
        if (action != null) {
            quickOwner = owner
            quickAction = action
        } else if (quickOwner === owner) {
            quickOwner = null
            quickAction = null
        }
        quickAvailable.value = quickAction != null
    }

    private fun state() = ShortcutState(
        modal = modalLayers.active,
        quick = quickAction != null,
        held = messageAction.value != null,
        pageTabs = pageTabs.isNotEmpty(),
        search = searchTargets.isNotEmpty(),
    )

    /** Returns true when [event] was a shell shortcut and is consumed. */
    fun onKey(event: AndroidKeyEvent): Boolean {
        if (event.fromController()) active.value = true
        val button = PadButton.of(event.keyCode) ?: return false
        val route = routePad(button, state())
        if (route == PadRoute.Pass) return false
        // The whole press is consumed (repeats and the release too); only its first down acts.
        if (event.action == AndroidKeyEvent.ACTION_DOWN && event.repeatCount == 0) perform(route)
        return true
    }

    private fun perform(route: PadRoute) {
        when (route) {
            PadRoute.Pass -> Unit
            PadRoute.Quick -> quickAction?.invoke()
            PadRoute.Held -> messageAction.value?.run?.invoke()
            is PadRoute.PageTab -> pageTabs.lastOrNull()?.second?.invoke(route.delta)
            is PadRoute.ShellTab -> tabSteps.tryEmit(route.delta)
            PadRoute.Search -> searchTargets.lastOrNull()?.second?.invoke()
        }
    }

    fun onTouch() {
        active.value = false
    }
}

/** True when [this] came from a gamepad / joystick rather than a keyboard. */
private fun AndroidKeyEvent.fromController(): Boolean =
    source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
        source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK ||
        AndroidKeyEvent.isGamepadButton(keyCode)

/**
 * Docked console legend bar (SteamOS / PS5 style), shown only while a controller is driving
 * (the first touch hides it again) so it never floats over scrollable footer text or rows.
 * [hints] comes from [hintsFor]: the bar lists what the keys do here and now, nothing else.
 * [heldLabel] names the [PadHint.Held] action. [bottomInset] is off when a bar below already
 * takes the navigation bar inset; [dense] trims the bar's height in short windows.
 */
@Composable
internal fun ControllerHints(
    visible: Boolean,
    hints: List<PadHint>,
    modifier: Modifier = Modifier,
    heldLabel: String? = null,
    bottomInset: Boolean = true,
    dense: Boolean = false,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
    ) {
        val colors = Amphora.colors
        Column(
            Modifier
                .fillMaxWidth()
                .background(colors.canvas.copy(alpha = 0.96f))
                .then(
                    if (bottomInset) {
                        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                    } else {
                        Modifier
                    },
                ),
        ) {
            Hairline()
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (dense) 16.dp else 24.dp, vertical = if (dense) 4.dp else 9.dp),
                horizontalArrangement = Arrangement.spacedBy(if (dense) 14.dp else 20.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                hints.forEach { hint ->
                    when (hint) {
                        PadHint.SwitchTab -> Hint("LB RB", stringResource(R.string.hint_switch_tab))
                        PadHint.Select -> Hint("A", stringResource(R.string.hint_select))
                        PadHint.Quick -> Hint("X", stringResource(R.string.hint_quick))
                        PadHint.Held -> heldLabel?.let { Hint("View", it) }
                        PadHint.Back -> Hint("B", stringResource(R.string.hint_back))
                        PadHint.Search -> Hint("Y", stringResource(R.string.hint_search))
                    }
                }
            }
        }
    }
}

@Composable
private fun Hint(keys: String, label: String) {
    val colors = Amphora.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        keys.split(' ').forEach { key ->
            Box(
                Modifier
                    .background(colors.text.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
                    .border(1.dp, colors.text.copy(alpha = 0.22f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            ) {
                Text(key, style = Amphora.type.monoSmall, color = colors.text)
            }
        }
        Text(label, style = Amphora.type.monoSmall, color = colors.textMuted)
    }
}

/**
 * Offers quick actions for the element this modifier sits on while it (or a child) has focus:
 * the controller's X then calls [onQuick].
 */
fun Modifier.quickActionTarget(onQuick: () -> Unit): Modifier = composed {
    val owner = remember { Any() }
    val current by rememberUpdatedState(onQuick)
    DisposableEffect(owner) { onDispose { ControllerInput.offerQuick(owner, null) } }
    onFocusChanged { state -> ControllerInput.offerQuick(owner, if (state.hasFocus) ({ current() }) else null) }
}

/**
 * Lets LB / RB step this screen's own tabs (a [build.amphora.ui.components.Segmented] strip) while
 * the screen is resumed, ahead of the app's tabs; screens without one leave LB / RB to the shell.
 */
@Composable
fun PageTabsShortcut(enabled: Boolean = true, onStep: (Int) -> Unit) {
    val owner = remember { Any() }
    val current by rememberUpdatedState(onStep)
    LifecycleResumeEffect(owner, enabled) {
        if (enabled) ControllerInput.registerPageTabs(owner) { current(it) }
        onPauseOrDispose { ControllerInput.registerPageTabs(owner, null) }
    }
}

/**
 * Lets Y enter this screen's own search field while the screen is resumed: [onSearch] brings the
 * field into view and activates it. Screens without one leave Y alone, and the legend omits it.
 */
@Composable
fun SearchShortcut(enabled: Boolean = true, onSearch: () -> Unit) {
    val owner = remember { Any() }
    val current by rememberUpdatedState(onSearch)
    LifecycleResumeEffect(owner, enabled) {
        if (enabled) ControllerInput.registerSearch(owner) { current() }
        onPauseOrDispose { ControllerInput.registerSearch(owner, null) }
    }
}

/** The entry [delta] steps from [current], wrapping around like the app's tabs. */
fun <T> List<T>.stepFrom(current: T, delta: Int): T {
    val index = indexOf(current).coerceAtLeast(0)
    return this[((index + delta) % size + size) % size]
}
