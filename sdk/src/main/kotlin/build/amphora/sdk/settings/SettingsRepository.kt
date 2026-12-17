package build.amphora.sdk.settings

import android.content.Context
import build.amphora.sdk.R
import build.amphora.sdk.engine.GameFix
import build.amphora.sdk.engine.Recipe
import build.amphora.sdk.internal.LocaleWrap
import build.amphora.sdk.internal.sdkString
import build.amphora.sdk.library.Game
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine

/**
 * Read and change settings. Everything the settings screen shows comes from
 * [global] or [game]; launching uses the same resolution, so what the screen
 * says is what the game gets.
 */
public class SettingsRepository internal constructor(
    private val store: SettingsStore,
    recipe: Recipe,
    private val context: Context? = null,
    recipeFlow: StateFlow<Recipe>? = null,
) {
    private val initialRecipe: Recipe = recipe
    private val activeRecipe: StateFlow<Recipe> = recipeFlow ?: MutableStateFlow(initialRecipe)
    private val recipe: Recipe get() = activeRecipe.value
    private val fixIndex = MutableStateFlow(buildFixIndex(initialRecipe.fixes))

    internal fun updateExtraFixes(fixes: List<GameFix>) {
        // A verified OTA catalog supersedes the entire bundled layer, including removed rules.
        fixIndex.value = buildFixIndex(fixes.ifEmpty { initialRecipe.fixes })
    }

    /** The whole catalog, in display order. */
    public val specs: List<SettingSpec> get() = SettingsCatalog.all

    /** Global context: recipe default < user global. */
    public fun global(): Flow<ResolvedSettings> = combine(store.global(), activeRecipe) { global, current ->
        SettingsResolver.resolve(specs, current.components, global, null)
    }

    /** One game: all four layers. */
    public fun game(game: Game): Flow<ResolvedSettings> =
        combine(store.global(), store.game(game.id), fixIndex, activeRecipe) { global, values, index, current ->
            SettingsResolver.resolve(specs, current.components, global, layer(game, values, index))
        }

    /** One-shot resolution, for launching. */
    public suspend fun resolve(game: Game?): ResolvedSettings {
        val global = store.globalNow()
        val layer = game?.let { layer(it, store.gameNow(it.id), fixIndex.value) }
        return SettingsResolver.resolve(specs, recipe.components, global, layer)
    }

    /** All active [GameFix] entries currently matching [game] (O(1) hash lookup). */
    public fun matchingFixes(game: Game, resolvedAppId: Long? = game.detectedAppId): List<GameFix> =
        fixIndex.value.matching(game, resolvedAppId)

    /** Live flow of all active [GameFix] entries matching [game]. */
    public fun fixesFor(game: Game): Flow<List<GameFix>> = combine(store.game(game.id), fixIndex) { values, index ->
        val appId = effectiveAppId(values[SettingsCatalog.STEAM_APP_ID].orEmpty(), game.detectedAppId)
        index.matching(game, appId)
    }

    /**
     * Sets (or with null, clears) the user's global value. Returns why the
     * value was refused, or null. Choosing the default clears the entry, so
     * "modified" keeps meaning "differs from the recipe".
     */
    public suspend fun setGlobal(id: String, value: String?): String? {
        val spec =
            SettingsCatalog[id]
                ?: return context.sdkString(R.string.amphora_err_unknown_setting, "Unknown setting: $id", id)
        if (!spec.scope.global) {
            val title = context?.let { spec.doc.title(LocaleWrap.wrap(it)) } ?: spec.doc.title
            return context.sdkString(
                R.string.amphora_err_setting_game_only,
                "\"$title\" can only be set per game",
                title,
            )
        }
        if (value != null) validate(spec, value)?.let { return it }
        store.updateGlobal { values ->
            if (value == null || value == spec.default) values - id else values + (id to value)
        }
        return null
    }

    /** Per-game counterpart of [setGlobal]; choosing what the game would get anyway clears the entry. */
    public suspend fun setGame(game: Game, id: String, value: String?): String? {
        val spec =
            SettingsCatalog[id]
                ?: return context.sdkString(R.string.amphora_err_unknown_setting, "Unknown setting: $id", id)
        if (!spec.scope.game) {
            val title = context?.let { spec.doc.title(LocaleWrap.wrap(it)) } ?: spec.doc.title
            return context.sdkString(
                R.string.amphora_err_setting_global_only,
                "\"$title\" can only be set globally",
                title,
            )
        }
        if (value != null) validate(spec, value)?.let { return it }
        // The game's other values count: its AppID setting decides which fixes apply.
        val others = store.gameNow(game.id) - id
        val inherited =
            SettingsResolver
                .resolve(listOf(spec), recipe.components, store.globalNow(), layer(game, others, fixIndex.value))
                .value(id)
        store.updateGame(game.id) { values ->
            if (value == null || value == inherited) values - id else values + (id to value)
        }
        return null
    }

    /**
     * Atomically replaces all per-game setting overrides for [game]. Evaluates
     * [SettingsCatalog.STEAM_APP_ID] first so matching fixes reflect the restored AppID before
     * deduplicating remaining values, and commits in a single store write. Returns the number
     * of valid per-game entries applied from [values].
     */
    public suspend fun replaceGame(game: Game, values: Map<String, String>): Int {
        val validated = LinkedHashMap<String, String>()
        for ((id, value) in values) {
            val spec = SettingsCatalog[id] ?: continue
            if (!spec.scope.game) continue
            if (validate(spec, value) != null) continue
            validated[id] = value
        }
        val global = store.globalNow()
        val index = fixIndex.value
        val next = LinkedHashMap<String, String>()

        val appIdSpec = SettingsCatalog[SettingsCatalog.STEAM_APP_ID]
        val appIdValue = validated[SettingsCatalog.STEAM_APP_ID]
        if (appIdSpec != null && appIdValue != null) {
            val inheritedAppId =
                SettingsResolver
                    .resolve(listOf(appIdSpec), recipe.components, global, layer(game, emptyMap(), index))
                    .value(SettingsCatalog.STEAM_APP_ID)
            if (appIdValue != inheritedAppId) {
                next[SettingsCatalog.STEAM_APP_ID] = appIdValue
            }
        }

        val targetLayer = layer(game, next, index)
        for ((id, value) in validated) {
            if (id == SettingsCatalog.STEAM_APP_ID) continue
            val spec = SettingsCatalog[id] ?: continue
            val inherited =
                SettingsResolver
                    .resolve(listOf(spec), recipe.components, global, targetLayer)
                    .value(id)
            if (value != inherited) {
                next[id] = value
            }
        }

        store.updateGame(game.id) { next }
        return validated.size
    }

    /** Clears global values: all, or only [ids] (one setting, one group). */
    public suspend fun resetGlobal(ids: Collection<String>? = null) {
        store.updateGlobal { values -> if (ids == null) emptyMap() else values - ids.toSet() }
    }

    /** Clears per-game values: all, or only [ids] (one setting, one group). */
    public suspend fun resetGame(game: Game, ids: Collection<String>? = null) {
        store.updateGame(game.id) { values -> if (ids == null) emptyMap() else values - ids.toSet() }
    }

    internal suspend fun forget(gameId: String) {
        store.deleteGame(gameId)
    }

    private fun validate(spec: SettingSpec, value: String): String? =
        context?.let { spec.type.validate(LocaleWrap.wrap(it), value) } ?: spec.type.validate(value)

    private fun layer(game: Game, values: Map<String, String>, index: FixIndex): GameLayer {
        val appId = effectiveAppId(values[SettingsCatalog.STEAM_APP_ID].orEmpty(), game.detectedAppId)
        return GameLayer(game.id, values, index.matching(game, appId))
    }

    /**
     * Immutable in-memory O(1) hash index over bundled + OTA [GameFix] entries, preserving original
     * declaration order (`bundled < extra`) when multiple buckets match the same game.
     */
    private class FixIndex(
        private val ordered: List<GameFix>,
        private val bySteamAppId: Map<Long, List<Int>>,
        private val byExeName: Map<String, List<Int>>,
        private val byExeSha256: Map<String, List<Int>>,
    ) {
        fun matching(game: Game, appId: Long?): List<GameFix> {
            if (ordered.isEmpty()) return emptyList()
            val shaHits = game.exeSha256.takeIf { it.isNotEmpty() }?.let { byExeSha256[it.lowercase(Locale.ROOT)] }
            val nameHits = game.exeName.takeIf { it.isNotEmpty() }?.let { byExeName[it.lowercase(Locale.ROOT)] }
            val appHits = appId?.takeIf { it > 0L }?.let { bySteamAppId[it] }
            if (shaHits == null && nameHits == null && appHits == null) return emptyList()
            // Fast path: only one bucket matched (common case for steamAppId-keyed fixes).
            val nonNullCount =
                (if (shaHits != null) 1 else 0) + (if (nameHits != null) 1 else 0) + (if (appHits != null) 1 else 0)
            if (nonNullCount == 1) {
                val single = shaHits ?: nameHits ?: appHits!!
                return single.map { ordered[it] }
            }
            val merged = LinkedHashSet<Int>()
            shaHits?.let { merged.addAll(it) }
            nameHits?.let { merged.addAll(it) }
            appHits?.let { merged.addAll(it) }
            return merged.sorted().map { ordered[it] }
        }
    }

    private fun buildFixIndex(fixes: List<GameFix>): FixIndex {
        if (fixes.isEmpty()) {
            return FixIndex(emptyList(), emptyMap(), emptyMap(), emptyMap())
        }
        val byApp = HashMap<Long, MutableList<Int>>()
        val byName = HashMap<String, MutableList<Int>>()
        val bySha = HashMap<String, MutableList<Int>>()
        fixes.forEachIndexed { idx, fix ->
            val m = fix.match
            m.steamAppId?.takeIf { it > 0L }?.let { id ->
                byApp.getOrPut(id) { ArrayList(2) } += idx
            }
            m.exeName?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT)?.let { name ->
                byName.getOrPut(name) { ArrayList(2) } += idx
            }
            m.exeSha256?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT)?.let { sha ->
                bySha.getOrPut(sha) { ArrayList(2) } += idx
            }
        }
        return FixIndex(fixes, byApp, byName, bySha)
    }

    internal companion object {
        /** The AppID setting: empty = detected, "none" = none, digits = that. */
        fun effectiveAppId(setting: String, detected: Long?): Long? = when {
            setting.isEmpty() -> detected
            setting == "none" -> null
            else -> setting.toLongOrNull()
        }
    }
}
