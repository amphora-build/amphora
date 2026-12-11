package build.amphora.library

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import build.amphora.LocalAppGraph
import build.amphora.sdk.library.Game
import build.amphora.ui.components.CoverPalette
import build.amphora.ui.components.LocalArtKind
import build.amphora.ui.components.extractCoverPalette
import build.amphora.ui.components.loadLocalArtBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Decoded artwork & matte palette cached per game. [hero] (wide key art without a title) and
 * [logo] (transparent title mark) are optional: stages prefer "hero + logo" when both shapes are
 * there and fall back to [cover] + title text otherwise.
 */
@Immutable
data class GameArtwork(
    val icon: ImageBitmap? = null,
    val cover: ImageBitmap? = null,
    val palette: CoverPalette? = null,
    val hero: ImageBitmap? = null,
    val logo: ImageBitmap? = null,
) {
    /** The best wide art for a full-bleed stage. */
    val stageArt: ImageBitmap? get() = hero ?: cover
}

/** In-memory cache of decoded game artwork + extracted palettes, keyed by game id + exe fingerprint. */
private object GameArtworkCache {
    private val entries = LruCache<String, GameArtwork>(64)

    fun key(game: Game): String = "${game.id}:${game.exeSha256}"

    fun get(game: Game): GameArtwork? = entries.get(key(game))

    fun put(game: Game, artwork: GameArtwork) {
        entries.put(key(game), artwork)
    }
}

/**
 * Loads [game]'s cached/extracted PE icon, optional local `cover` / `hero` / `logo` images
 * ([LocalArtKind]), and icon-harmonized matte [CoverPalette] off the main thread.
 */
@Composable
fun rememberGameArtwork(game: Game): GameArtwork {
    val graph = LocalAppGraph.current
    val cacheKey = remember(game.id, game.exeSha256) { GameArtworkCache.key(game) }
    var artwork by remember(cacheKey) { mutableStateOf(GameArtworkCache.get(game)) }

    LaunchedEffect(cacheKey) {
        if (artwork != null) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            val iconBitmap = graph.sdk.library.ensureIcon(game)?.let { BitmapFactory.decodeFile(it.path) }
            val coverBitmap = loadLocalArtBitmap(game.exePath, LocalArtKind.Cover)
            val heroBitmap = loadLocalArtBitmap(game.exePath, LocalArtKind.Hero)
            val logoBitmap = loadLocalArtBitmap(game.exePath, LocalArtKind.Logo)
            val palette = (heroBitmap ?: coverBitmap ?: iconBitmap)?.let(::extractCoverPalette)
            GameArtwork(
                icon = iconBitmap?.asImageBitmap(),
                cover = coverBitmap?.asImageBitmap(),
                palette = palette,
                hero = heroBitmap?.asImageBitmap(),
                logo = logoBitmap?.asImageBitmap(),
            )
        }
        GameArtworkCache.put(game, loaded)
        artwork = loaded
    }
    return artwork ?: GameArtwork()
}

/** A game source's store cover for a plugin-installed game: which plugin, and which of its games. */
@Immutable
data class StoreCoverRef(val pluginId: String, val sourceGameId: String)

/**
 * [game]'s artwork, falling back to its store cover when the game came from a plugin and has no
 * local cover file. The store cover is read from [build.amphora.plugins.PluginArtworkCache]'s
 * memory and disk tiers only (the catalog fetched it), so the library never calls the plugin.
 */
@Composable
fun rememberGameArtwork(game: Game, store: StoreCoverRef?): GameArtwork {
    val base = rememberGameArtwork(game)
    val graph = LocalAppGraph.current
    val storeArt by produceState<Pair<ImageBitmap, CoverPalette?>?>(null, store) {
        val ref = store ?: return@produceState
        val bitmap = graph.pluginArtwork.peekOrDisk(ref.pluginId, ref.sourceGameId) ?: return@produceState
        value = bitmap to withContext(Dispatchers.Default) { extractCoverPalette(bitmap.asAndroidBitmap()) }
    }
    val art = storeArt
    return if (base.cover != null ||
        art == null
    ) {
        base
    } else {
        base.copy(cover = art.first, palette = art.second ?: base.palette)
    }
}

/** Convenience accessor when only the PE icon is needed. */
@Composable
fun rememberGameIcon(game: Game): ImageBitmap? = rememberGameArtwork(game).icon
