package build.amphora.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** How much horizontal room a region has. The one place Amphora's width breakpoints live. */
public enum class WidthClass {
    /** Under 600dp: phones upright. Density, type and spacing tighten ([Amphora.compact]). */
    Compact,

    /** 600dp to under 840dp: small tablets, tablets upright, phones on their side. */
    Medium,

    /** 840dp and up: tablets on their side, desktop windows. */
    Expanded,
}

/** How much vertical room the window has. */
public enum class HeightClass {
    /** Under 480dp: a phone on its side. Vertical chrome compresses; nothing stacks. */
    Short,

    Regular,
}

/** Where the app's top-level navigation sits. */
public enum class NavPlacement {
    /** A bar under the content: narrow, tall windows. */
    Bottom,

    /** A rail beside the content: it costs [NavRailWidth] of width and no height. */
    Rail,
}

/**
 * A window's layout contract: where navigation sits, how tall the window is, and the width class
 * of the content region that is left. Screens read it (via [Amphora.layout]) instead of comparing
 * raw widths, so every screen changes shape at the same sizes.
 */
@Immutable
public data class AmphoraLayout(val content: WidthClass, val height: HeightClass, val nav: NavPlacement) {
    /** The content region is phone-narrow. */
    val compact: Boolean get() = content == WidthClass.Compact

    /** The window is too short to stack chrome: stages shrink, legends tighten. */
    val short: Boolean get() = height == HeightClass.Short
}

/** Width the navigation rail takes from the content, its edge hairline included. */
public val NavRailWidth: Dp = 88.dp

/** Below this a region is [WidthClass.Compact]. */
public val CompactMaxWidth: Dp = 600.dp

/** From this a region is [WidthClass.Expanded]. */
public val ExpandedMinWidth: Dp = 840.dp

/** Below this the window is [HeightClass.Short]. */
public val ShortMaxHeight: Dp = 480.dp

/**
 * Narrowest window that gets the rail on width alone: the rail must leave a content region that is
 * not compact. A 640dp tablet held upright therefore keeps its full width and a bottom bar,
 * instead of a rail squeezing compact content that still believes it is wide.
 */
public val RailMinWindowWidth: Dp = 688.dp

/** Narrowest short window that still takes the rail: under it the rail would leave a sliver. */
public val ShortRailMinWindowWidth: Dp = 480.dp

/** The [WidthClass] of a region [width] wide. */
public fun widthClassFor(width: Dp): WidthClass = when {
    width < CompactMaxWidth -> WidthClass.Compact
    width < ExpandedMinWidth -> WidthClass.Medium
    else -> WidthClass.Expanded
}

/** The [HeightClass] of a window [height] tall. */
public fun heightClassFor(height: Dp): HeightClass =
    if (height < ShortMaxHeight) HeightClass.Short else HeightClass.Regular

/**
 * The layout contract of a [windowWidth] by [windowHeight] window.
 *
 * Navigation goes to the rail when the window is wide enough to stay non-compact beside it
 * ([RailMinWindowWidth]), or when it is short (a phone on its side): there a bottom bar would
 * spend the scarcest dimension. Everything else gets the bottom bar and the full width.
 * [AmphoraLayout.content] is the class of the width that remains; a host that knows the exact
 * remaining width (system insets) refines it with [widthClassFor].
 */
public fun amphoraLayoutFor(windowWidth: Dp, windowHeight: Dp): AmphoraLayout {
    val height = heightClassFor(windowHeight)
    val rail =
        windowWidth >= RailMinWindowWidth ||
            (height == HeightClass.Short && windowWidth >= ShortRailMinWindowWidth)
    val contentWidth = if (rail) windowWidth - NavRailWidth else windowWidth
    return AmphoraLayout(
        content = widthClassFor(contentWidth),
        height = height,
        nav = if (rail) NavPlacement.Rail else NavPlacement.Bottom,
    )
}

/**
 * The enclosing window's [AmphoraLayout], provided by the host's shell. The default describes the
 * reference tablet on its side, for content shown without a shell (previews, a bare `ComposeView`).
 */
public val LocalAmphoraLayout: ProvidableCompositionLocal<AmphoraLayout> =
    staticCompositionLocalOf { AmphoraLayout(WidthClass.Expanded, HeightClass.Regular, NavPlacement.Rail) }
