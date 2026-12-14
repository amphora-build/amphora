package build.amphora.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.amphora.R
import build.amphora.plugins.DownloadsEntry
import build.amphora.ui.components.IconAction
import build.amphora.ui.theme.Amphora
import build.amphora.ui.theme.WidthClass
import build.amphora.ui.theme.overlineCase
import build.amphora.ui.theme.widthClassFor

/** Widest a screen's content gets; beyond this, lines get too long to read. */
val ContentMaxWidth: Dp = 1120.dp

/**
 * The system bar space a screen pads its scrolling content by, set by the
 * scaffold: content scrolls under the bars, never ends behind them.
 */
private val LocalScreenInsets = compositionLocalOf { PaddingValues(0.dp) }

@Composable
fun ScreenInsets(insets: PaddingValues, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalScreenInsets provides insets, content = content)
}

/** The system bar space under a screen's bottom edge, for content that scrolls edge to edge itself. */
@Composable
fun screenBottomInset(): Dp = LocalScreenInsets.current.calculateBottomPadding()

/** The width a screen's content gets, for screens that adapt their layout to it. */
@Immutable
data class ScreenLayout(val width: Dp) {
    /** Room for two columns side by side. */
    val wide: Boolean get() = width >= 720.dp

    fun columns(minCell: Dp, spacing: Dp = 12.dp): Int = columnsFor(width, minCell, spacing)
}

/**
 * A screen: a header and a scrolling column, centered and width-limited to [ContentMaxWidth]
 * (every screen shares it, so headers and back buttons sit at the same place),
 * scrolling under the system bars. [content] gets the content width. [itemSpacing]
 * overrides the gap between items (0 for screens that draw [build.amphora.ui.components.panelSlice]
 * rows as separate items and space their own sections).
 */
@Composable
fun Screen(
    title: String,
    modifier: Modifier = Modifier,
    overline: String? = null,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    state: LazyListState = rememberLazyListState(),
    header: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    itemSpacing: Dp? = null,
    content: LazyListScope.(ScreenLayout) -> Unit,
) {
    val insets = LocalScreenInsets.current
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val compact = widthClassFor(this.maxWidth) == WidthClass.Compact
        val gutter = if (compact) 12.dp else 28.dp
        val contentWidth = minOf(this.maxWidth, ContentMaxWidth)
        val layout = ScreenLayout(contentWidth - gutter * 2)
        LazyColumn(
            state = state,
            modifier = Modifier.widthIn(max = ContentMaxWidth).fillMaxWidth(),
            contentPadding =
            PaddingValues(
                start = gutter,
                end = gutter,
                top = insets.calculateTopPadding() + if (compact) 10.dp else 20.dp,
                bottom = insets.calculateBottomPadding() + if (compact) 28.dp else 48.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(itemSpacing ?: if (compact) 12.dp else 16.dp),
        ) {
            item(key = "header", contentType = "header") {
                if (header != null) header() else ScreenHeader(title, overline, subtitle, onBack, actions)
            }
            content(layout)
        }
        // Content scrolls under a short canvas fade instead of being cut at the screen edge,
        // also when the status bar is hidden and there is no inset to pad.
        val canvas = Amphora.colors.canvas
        Box(
            Modifier
                .fillMaxWidth()
                .height(insets.calculateTopPadding() + 16.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        0.0f to canvas,
                        0.55f to canvas.copy(alpha = 0.85f),
                        1.0f to Color.Transparent,
                    ),
                ),
        )
        ScreenBottomFade(insets.calculateBottomPadding(), Modifier.align(Alignment.BottomCenter))
    }
}

/**
 * The bottom twin of [Screen]'s top fade: rows glide under the gesture handle into the canvas
 * instead of being sliced by it. [inset] is the system bar space it covers.
 */
@Composable
fun ScreenBottomFade(inset: Dp, modifier: Modifier = Modifier) {
    val canvas = Amphora.colors.canvas
    Box(
        modifier
            .fillMaxWidth()
            .height(inset + 16.dp)
            .background(
                Brush.verticalGradient(
                    0.0f to Color.Transparent,
                    0.45f to canvas.copy(alpha = 0.72f),
                    1.0f to canvas.copy(alpha = 0.92f),
                ),
            ),
    )
}

/**
 * A screen that scrolls its own content (a log, a file list): the header and
 * whatever [content] lays out in the remaining height, centered and
 * width-limited like [Screen].
 */
@Composable
fun FixedScreen(
    title: String,
    modifier: Modifier = Modifier,
    overline: String? = null,
    subtitle: String? = null,
    edgeToEdgeBottom: Boolean = false,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.(ScreenLayout) -> Unit,
) {
    val insets = LocalScreenInsets.current
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val compact = widthClassFor(this.maxWidth) == WidthClass.Compact
        val gutter = if (compact) 12.dp else 28.dp
        val contentWidth = minOf(this.maxWidth, ContentMaxWidth)
        val layout = ScreenLayout(contentWidth - gutter * 2)
        Column(
            Modifier
                .widthIn(max = ContentMaxWidth)
                .fillMaxSize()
                .padding(
                    start = gutter,
                    end = gutter,
                    top = insets.calculateTopPadding() + if (compact) 10.dp else 20.dp,
                    bottom = if (edgeToEdgeBottom) {
                        0.dp
                    } else {
                        insets.calculateBottomPadding() +
                            if (compact) 14.dp else 20.dp
                    },
                ),
            verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 14.dp),
        ) {
            ScreenHeader(title, overline, subtitle, onBack, actions)
            content(layout)
        }
    }
}

@Composable
fun ScreenHeader(
    title: String,
    overline: String?,
    subtitle: String?,
    onBack: (() -> Unit)?,
    actions: @Composable RowScope.() -> Unit,
) {
    val colors = Amphora.colors
    val compact = Amphora.compact
    Column(Modifier.fillMaxWidth().padding(bottom = if (compact) 2.dp else 6.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconAction(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.nav_back), onBack)
                Spacer(Modifier.width(14.dp))
            }
            Column(Modifier.weight(1f)) {
                if (overline != null && !overline.equals(title, ignoreCase = true)) {
                    Text(overline.overlineCase(), style = Amphora.type.overline, color = colors.textFaint, maxLines = 1)
                    Spacer(Modifier.height(1.dp))
                }
                Text(
                    title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                actions()
                // Every header ends in the downloads entry, so it sits in one corner on every page.
                DownloadsEntry()
            }
        }
        if (subtitle != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
