package build.amphora.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.amphora.ui.theme.Amphora

/**
 * Clears Compose focus the moment the soft keyboard transitions from visible to hidden while this
 * node is focused, preventing the classic Android Compose "blinking cursor after keyboard dismiss"
 * artifact.
 */
public fun Modifier.clearFocusOnKeyboardDismiss(): Modifier = composed {
    var isFocused by remember { mutableStateOf(false) }
    var keyboardAppearedSinceFocus by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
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
 * Compact recessed search bar shared across Amphora screens (settings filter, source search).
 *
 * Uses [BasicTextField] as the outer container with a full-height [decorationBox] so every pixel
 * triggers focus/IME reliably, automatically clears focus when the keyboard closes or on submit,
 * and uses [ImeAction.Done] for consistent soft-keyboard visibility across third-party IMEs.
 * D-pad focus alone never pops the soft keyboard; a tap does.
 */
@Composable
public fun SearchField(
    query: String,
    onQuery: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null,
    clearContentDescription: String? = null,
    onSubmit: (() -> Unit)? = null,
) {
    val colors = Amphora.colors
    val shape = MaterialTheme.shapes.small
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val edge by animateColorAsState(
        when {
            focused -> colors.accent.copy(alpha = 0.75f)
            query.isNotEmpty() -> colors.accent.copy(alpha = 0.45f)
            else -> colors.hairline
        },
        label = "searchEdge",
    )
    val style = MaterialTheme.typography.bodySmall.copy(color = colors.text)

    BasicTextField(
        value = query,
        onValueChange = onQuery,
        enabled = enabled,
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(colors.accent),
        // Gamepad / keyboard traversal can land on a search field (and the window restores focus
        // to the first focusable in non-touch mode): highlight it, but open the IME only on a tap.
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, showKeyboardOnFocus = false),
        keyboardActions = KeyboardActions(
            onDone = {
                focusManager.clearFocus()
                keyboard?.hide()
                onSubmit?.invoke()
            },
        ),
        interactionSource = interaction,
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .clearFocusOnKeyboardDismiss(),
        decorationBox = { innerTextField ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp)
                    .alpha(if (enabled) 1f else 0.5f)
                    .clip(shape)
                    .background(colors.surfaceSunken)
                    .border(1.dp, edge, shape)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SearchGlyph(
                    color = if (focused || query.isNotEmpty()) colors.accent else colors.textFaint,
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
                    innerTextField()
                }
                if (query.isNotEmpty() && enabled) {
                    CloseGlyph(
                        color = colors.textMuted,
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .semantics {
                                if (clearContentDescription !=
                                    null
                                ) {
                                    contentDescription = clearContentDescription
                                }
                            }
                            .clickable(role = Role.Button) { onQuery("") },
                    )
                }
            }
        },
    )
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
