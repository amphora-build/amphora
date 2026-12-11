package build.amphora.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import build.amphora.LocalAppGraph
import build.amphora.R
import build.amphora.sdk.engine.Component
import build.amphora.sdk.library.Game
import build.amphora.sdk.settings.ResolvedSettings
import build.amphora.sdk.settings.SettingType
import build.amphora.sdk.settings.SettingsCatalog

/**
 * Single source of truth for formatting a game's resolved runtime profile across
 * Home Spotlight, Game Detail's read-only spec card, and the Game Menu summary row.
 */
internal object RunProfile {
    @Composable
    fun resolution(resolved: ResolvedSettings): String = when (val raw = resolved.value(SettingsCatalog.RESOLUTION)) {
        "screen" -> stringResource(R.string.game_profile_res_screen)
        "custom" -> resolved.value(SettingsCatalog.RESOLUTION_CUSTOM).ifEmpty { "1280x720" }.replace('x', '×')
        else -> raw.replace('x', '×')
    }

    @Composable
    fun shortResolution(resolved: ResolvedSettings): String =
        when (val raw = resolved.value(SettingsCatalog.RESOLUTION)) {
            "screen" -> stringResource(R.string.game_profile_res_screen)
            "960x540" -> "540p"
            "1280x720" -> "720p"
            "1600x900" -> "900p"
            "1920x1080" -> "1080p"
            "custom" -> resolved.value(SettingsCatalog.RESOLUTION_CUSTOM).ifEmpty { "720p" }.replace('x', '×')
            else -> raw.replace('x', '×')
        }

    @Composable
    fun scale(resolved: ResolvedSettings): String = when (resolved.value(SettingsCatalog.SCALE)) {
        "stretch" -> stringResource(R.string.game_profile_scale_stretch)
        "integer" -> stringResource(R.string.game_profile_scale_integer)
        else -> stringResource(R.string.game_profile_scale_fit)
    }

    @Composable
    fun displayWithScale(resolved: ResolvedSettings?): String =
        if (resolved == null) "—" else "${resolution(resolved)} · ${scale(resolved)}"

    @Composable
    fun frameRate(resolved: ResolvedSettings): String = when (val raw = resolved.value("display.frameRate")) {
        "screen" -> stringResource(R.string.game_profile_fps_screen)
        "game" -> stringResource(R.string.game_profile_fps_game)
        "unlimited" -> stringResource(R.string.game_profile_fps_unlimited)
        else -> stringResource(R.string.game_profile_fps_cap, raw)
    }

    @Composable
    fun touchMode(resolved: ResolvedSettings): String {
        val context = LocalContext.current
        val item = resolved[SettingsCatalog.TOUCH_MODE]
        val type = item.spec.type as? SettingType.Choice ?: return item.value
        return type.options.firstOrNull { it.key == item.value }?.label(context) ?: item.value
    }

    fun graphics(resolved: ResolvedSettings?, withDriver: Boolean = false): String = when {
        resolved == null -> "—"
        resolved.value("d3d.d3d11") == "wined3d" -> "WineD3D"
        withDriver -> "DXVK · Turnip"
        else -> "DXVK"
    }

    fun sync(resolved: ResolvedSettings?): String = when {
        resolved == null -> "—"
        resolved.value("wine.sync") == "wineserver" -> "wineserver"
        else -> "fsync"
    }

    @Composable
    fun arch(game: Game): String {
        val graph = LocalAppGraph.current
        val canTranslate = remember(graph) { Component.Fex in graph.sdk.recipe.components }
        return if (!game.arch.native && canTranslate) "${game.arch.label} · FEX" else game.arch.label
    }

    /** One-line summary for the home spotlight ("1280×720 · DXVK · x64 · FEX"). */
    @Composable
    fun spotlightLine(game: Game, resolved: ResolvedSettings?): String {
        val archLabel = arch(game)
        if (resolved == null) return archLabel
        return listOf(resolution(resolved), graphics(resolved), archLabel).joinToString(" · ")
    }

    /** Concise one-line summary for the Game Menu settings row ("720p · 60 fps · Direct touch"). */
    @Composable
    fun menuSummary(resolved: ResolvedSettings?): String {
        if (resolved == null) return ""
        return listOf(shortResolution(resolved), frameRate(resolved), touchMode(resolved))
            .filter { it.isNotBlank() }
            .joinToString(" · ")
    }
}
