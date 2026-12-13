package build.amphora.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp

/**
 * True where the enclosing region is [WidthClass.Compact] (`< 600dp`): density and spacing tighten
 * while tablets stay unchanged. [AmphoraTheme] sets it from the window; a shell that takes width
 * away from its content (a navigation rail) wraps that content in a nested [AmphoraTheme] with the
 * width that is left.
 */
public val LocalAmphoraCompact: ProvidableCompositionLocal<Boolean> = staticCompositionLocalOf { false }

/** Access to Amphora's tokens inside [AmphoraTheme]. */
public object Amphora {
    public val colors: AmphoraColors
        @Composable @ReadOnlyComposable
        get() = LocalAmphoraColors.current

    public val type: AmphoraType
        @Composable @ReadOnlyComposable
        get() = LocalAmphoraType.current

    public val compact: Boolean
        @Composable @ReadOnlyComposable
        get() = LocalAmphoraCompact.current

    /** The window's layout contract: navigation placement, height class, content width class. */
    public val layout: AmphoraLayout
        @Composable @ReadOnlyComposable
        get() = LocalAmphoraLayout.current
}

private val AmphoraShapes =
    Shapes(
        extraSmall = RoundedCornerShape(6.dp),
        small = RoundedCornerShape(9.dp),
        medium = RoundedCornerShape(12.dp),
        large = RoundedCornerShape(16.dp),
        extraLarge = RoundedCornerShape(24.dp),
    )

private val CompactAmphoraShapes =
    Shapes(
        extraSmall = RoundedCornerShape(5.dp),
        small = RoundedCornerShape(8.dp),
        medium = RoundedCornerShape(10.dp),
        large = RoundedCornerShape(14.dp),
        extraLarge = RoundedCornerShape(20.dp),
    )

@Composable
public fun AmphoraTheme(
    compact: Boolean = widthClassFor(LocalConfiguration.current.screenWidthDp.dp) == WidthClass.Compact,
    content: @Composable () -> Unit,
) {
    val colors = DarkAmphoraColors
    val scheme =
        darkColorScheme(
            primary = colors.accent,
            onPrimary = colors.onAccent,
            primaryContainer = colors.accentSoft,
            onPrimaryContainer = colors.accent,
            secondary = colors.ok,
            onSecondary = colors.canvas,
            tertiary = colors.info,
            background = colors.canvas,
            onBackground = colors.text,
            surface = colors.surface,
            onSurface = colors.text,
            surfaceVariant = colors.surfaceRaised,
            onSurfaceVariant = colors.textMuted,
            surfaceContainerLowest = colors.surfaceSunken,
            surfaceContainerLow = colors.surface,
            surfaceContainer = colors.surface,
            surfaceContainerHigh = colors.surfaceRaised,
            surfaceContainerHighest = colors.surfaceRaised,
            outline = colors.hairlineStrong,
            outlineVariant = colors.hairline,
            error = colors.danger,
            onError = colors.canvas,
            scrim = colors.canvas,
        )
    CompositionLocalProvider(
        LocalAmphoraColors provides colors,
        LocalAmphoraType provides if (compact) CompactAmphoraType else DefaultAmphoraType,
        LocalAmphoraCompact provides compact,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = if (compact) CompactAmphoraTypography else AmphoraTypography,
            shapes = if (compact) CompactAmphoraShapes else AmphoraShapes,
            content = content,
        )
    }
}
