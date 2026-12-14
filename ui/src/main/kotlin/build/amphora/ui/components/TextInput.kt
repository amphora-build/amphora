package build.amphora.ui.components

import android.view.InputDevice
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.amphora.ui.theme.Amphora
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow

/**
 * Clears Compose focus the moment the soft keyboard transitions from visible to hidden while this
 * node is focused, preventing the classic Android Compose "blinking cursor after keyboard dismiss"
 * artifact.
 */
@OptIn(ExperimentalLayoutApi::class)
public fun Modifier.clearFocusOnKeyboardDismiss(): Modifier = composed {
    var isFocused by remember { mutableStateOf(false) }
    var keyboardAppearedSinceFocus by remember { mutableStateOf(false) }
    // Visibility, not the animated height: the keyboard sliding never recomposes this field.
    val imeVisible = WindowInsets.isImeVisible
    val focusManager = LocalFocusManager.current

    LaunchedEffect(isFocused, imeVisible) {
        if (!isFocused) {
            keyboardAppearedSinceFocus = false
        } else if (imeVisible) {
            keyboardAppearedSinceFocus = true
        } else if (keyboardAppearedSinceFocus) {
            focusManager.clearFocus()
        }
    }

    onFocusEvent { state ->
        if (isFocused != state.isFocused) {
            isFocused = state.isFocused
            if (isFocused) keyboardAppearedSinceFocus = false
        }
    }
}

/**
 * A recessed text input. [mono] for values that are code (environment lines,
 * DLL names, resolutions); [error] replaces the hint below and tints the edge.
 */
@Composable
public fun TextInput(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    hint: String? = null,
    error: String? = null,
    mono: Boolean = false,
    singleLine: Boolean = true,
    enabled: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val colors = Amphora.colors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val edge by animateColorAsState(
        when {
            error != null -> colors.danger.copy(alpha = 0.7f)
            focused -> colors.accent.copy(alpha = 0.8f)
            else -> colors.hairlineStrong
        },
        label = "edge",
    )
    val style = (if (mono) Amphora.type.mono else MaterialTheme.typography.bodyLarge).copy(color = colors.text)
    val shape = MaterialTheme.shapes.small
    Column(modifier) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = singleLine,
            minLines = if (singleLine) 1 else 3,
            textStyle = style,
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            interactionSource = interaction,
            modifier = Modifier.fillMaxWidth().clearFocusOnKeyboardDismiss(),
            decorationBox = { field ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clip(shape)
                        .background(colors.surfaceSunken)
                        .border(1.dp, edge, shape)
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                ) {
                    if (value.isEmpty()) Text(placeholder, style = style, color = colors.textFaint)
                    field()
                }
            },
        )
        val note = error ?: hint
        if (note != null) {
            Text(
                note,
                style = MaterialTheme.typography.bodySmall,
                color = if (error != null) colors.danger else colors.textMuted,
                modifier = Modifier.padding(start = 2.dp, top = 6.dp),
            )
        }
    }
}

/**
 * Programmatic entry into a [SearchField]'s edit mode (a gamepad Y press, a "search" button, an
 * empty state's call to action): focuses the text and opens the soft keyboard, which focus alone
 * never does. A request made while the field is not composed waits until it is.
 */
@Stable
public class SearchFieldController {
    internal val requests = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    public fun activate() {
        requests.tryEmit(Unit)
    }
}

@Composable
public fun rememberSearchFieldController(): SearchFieldController = remember { SearchFieldController() }

/**
 * Compact recessed search bar shared across Amphora screens (library, settings filter, source search).
 *
 * Two-stage focus, as on a console: D-pad / gamepad traversal stops on the bar itself (accent
 * edge, no keyboard); A, a tap, or [controller] enters edit mode, which focuses the text and opens
 * the soft keyboard. The text stays a plain `value: String` field, so an IME's composition
 * (pinyin, kana) is never rewritten from outside. Done or dismissing the keyboard ends editing:
 * focus returns to the bar when editing began from keys, and is cleared when it began from touch.
 * The bar is a 48dp touch target around a 36dp pill (the height of every header control:
 * `IconAction`, compact buttons); the clear button takes the bar's trailing 44dp at full height.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
public fun SearchField(
    query: String,
    onQuery: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    controller: SearchFieldController? = null,
    clearContentDescription: String? = null,
    onSubmit: (() -> Unit)? = null,
) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.small
    val view = LocalView.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val inputMode = LocalInputModeManager.current
    val barFocus = remember { FocusRequester() }
    val textFocus = remember { FocusRequester() }
    val barInteraction = remember { MutableInteractionSource() }
    val textInteraction = remember { MutableInteractionSource() }
    val barFocused by barInteraction.collectIsFocusedAsState()
    val textFocused by textInteraction.collectIsFocusedAsState()
    var editing by remember { mutableStateOf(false) }
    var fromKeys by remember { mutableStateOf(false) }
    var editRequests by remember { mutableIntStateOf(0) }
    val showClear = query.isNotEmpty() && enabled

    fun begin(keys: Boolean) {
        if (!enabled) return
        fromKeys = keys
        editing = true
        editRequests++
    }

    fun end() {
        keyboard?.hide()
        if (fromKeys) runCatching { barFocus.requestFocus() } else focusManager.clearFocus()
    }

    // A controller cannot type into the IME, so it must never be trapped in the text: B or Start
    // ends the edit (the query stays) back on the bar, D-pad up / down also moves on from it.
    fun leaveFromController(event: KeyEvent): Boolean {
        if (!editing || !event.fromController()) return false
        val direction = when (event.key) {
            Key.ButtonB, Key.ButtonStart -> null
            Key.DirectionUp -> FocusDirection.Up
            Key.DirectionDown -> FocusDirection.Down
            else -> return false
        }
        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
            fromKeys = true
            end()
            if (direction != null) focusManager.moveFocus(direction)
        }
        return true
    }

    LaunchedEffect(editRequests) {
        if (editRequests == 0) return@LaunchedEffect
        withFrameNanos {}
        if (runCatching { textFocus.requestFocus() }.isFailure) editing = false
        keyboard?.show()
    }
    LaunchedEffect(controller) {
        val requests = controller?.requests ?: return@LaunchedEffect
        requests.collect {
            requests.resetReplayCache()
            begin(keys = inputMode.inputMode != InputMode.Touch)
        }
    }
    // The keyboard closing (back, the IME's collapse key) ends the edit, so no caret blinks on.
    val imeVisible = WindowInsets.isImeVisible
    var imeSeen by remember { mutableStateOf(false) }
    LaunchedEffect(textFocused, imeVisible) {
        when {
            !textFocused -> imeSeen = false
            imeVisible -> imeSeen = true
            imeSeen -> end()
        }
    }

    val edge by animateColorAsState(
        when {
            textFocused || barFocused -> colors.accent.copy(alpha = 0.75f)
            query.isNotEmpty() -> colors.accent.copy(alpha = 0.45f)
            else -> colors.hairline
        },
        label = "searchEdge",
    )
    val style = MaterialTheme.typography.bodySmall.copy(color = colors.text)
    val clearZone = with(density) { 44.dp.toPx() }

    Box(
        modifier
            .heightIn(min = 48.dp)
            .alpha(if (enabled) 1f else 0.5f)
            // Taps that miss the text (the glyph, the padding around the pill) still start an edit;
            // the trailing zone is the clear button's, at the bar's full height.
            .pointerInput(enabled, showClear) {
                detectTapGestures { offset ->
                    when {
                        !enabled -> Unit
                        showClear && offset.x >= size.width - clearZone -> onQuery("")
                        else -> begin(keys = false)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .clip(shape)
                .background(colors.surfaceSunken)
                .border(1.dp, edge, shape),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .focusRequester(barFocus)
                    .semantics {
                        role = Role.Button
                        onClick {
                            begin(keys = false)
                            enabled
                        }
                    }
                    .onKeyEvent { event ->
                        val confirm =
                            event.key == Key.DirectionCenter ||
                                event.key == Key.Enter ||
                                event.key == Key.NumPadEnter ||
                                event.key == Key.ButtonA
                        when {
                            !enabled || !confirm || textFocused -> false
                            event.type == KeyEventType.KeyUp -> {
                                AmphoraHaptics.tick(view)
                                begin(keys = true)
                                true
                            }
                            else -> true
                        }
                    }
                    // The bar is a D-pad stop only: touch goes straight into the text, so a touch-opened
                    // screen or sheet never parks focus (and its accent edge) on the bar.
                    .focusProperties { canFocus = inputMode.inputMode != InputMode.Touch }
                    .focusReturnTarget()
                    .focusable(enabled, barInteraction)
                    .padding(start = 10.dp, end = if (showClear) 0.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SearchGlyph(
                    color = if (textFocused || barFocused || query.isNotEmpty()) colors.accent else colors.textFaint,
                    modifier = Modifier.size(16.dp),
                )
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            placeholder,
                            style = style,
                            color = colors.textFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQuery,
                        enabled = enabled,
                        singleLine = true,
                        textStyle = style,
                        cursorBrush = SolidColor(colors.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                end()
                                onSubmit?.invoke()
                            },
                        ),
                        interactionSource = textInteraction,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onPreviewKeyEvent(::leaveFromController)
                            .focusRequester(textFocus)
                            // Keys reach the text only in edit mode; a tap (touch mode) goes straight in.
                            .focusProperties { canFocus = editing || inputMode.inputMode == InputMode.Touch }
                            .onFocusChanged { state ->
                                if (state.isFocused && !editing) {
                                    fromKeys = inputMode.inputMode != InputMode.Touch
                                    editing = true
                                } else if (!state.isFocused) {
                                    editing = false
                                }
                            },
                    )
                }
            }
            if (showClear) {
                val clearInteraction = remember { MutableInteractionSource() }
                Box(Modifier.width(44.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .size(30.dp)
                            .focusRing(clearInteraction, CircleShape)
                            .clip(CircleShape)
                            .semantics { clearContentDescription?.let { contentDescription = it } }
                            .focusReturnTarget()
                            .clickable(
                                interactionSource = clearInteraction,
                                indication = null,
                                role = Role.Button,
                            ) { onQuery("") },
                        contentAlignment = Alignment.Center,
                    ) {
                        CloseGlyph(color = colors.textMuted, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val stroke = 1.6.dp.toPx()
        val r = size.minDimension * 0.30f
        val center = Offset(size.width * 0.44f, size.height * 0.44f)
        drawCircle(color = color, radius = r, center = center, style = Stroke(width = stroke))
        val d = r * 0.72f
        drawLine(
            color = color,
            start = Offset(center.x + d, center.y + d),
            end = Offset(size.width * 0.86f, size.height * 0.86f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun CloseGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val stroke = 1.6.dp.toPx()
        val pad = size.minDimension * 0.24f
        drawLine(color, Offset(pad, pad), Offset(size.width - pad, size.height - pad), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width - pad, pad), Offset(pad, size.height - pad), stroke, StrokeCap.Round)
    }
}

/** True for keys from a gamepad, joystick or D-pad device (never a keyboard's arrows or the IME). */
private fun KeyEvent.fromController(): Boolean {
    val native = nativeKeyEvent
    val source = native.source
    return AndroidKeyEvent.isGamepadButton(native.keyCode) ||
        source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
        source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK ||
        source and InputDevice.SOURCE_DPAD == InputDevice.SOURCE_DPAD
}
