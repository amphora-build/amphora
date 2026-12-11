package build.amphora.artwork

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import build.amphora.library.GameArtwork
import build.amphora.library.StoreCoverRef
import build.amphora.plugin.ArtworkKind
import build.amphora.plugin.PluginException
import build.amphora.plugin.host.PluginHost
import build.amphora.plugins.PluginArtworkCache
import build.amphora.sdk.library.Game
import build.amphora.ui.components.LocalArtKind
import build.amphora.ui.components.extractCoverPalette
import build.amphora.ui.components.loadLocalArtBitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal enum class ArtworkSlot(val customFile: String, val autoFile: String, val maxDim: Int) {
    Cover("custom_cover.img", "auto_cover.img", 1024),
    Hero("custom_hero.img", "auto_hero.img", 1920),
    Logo("custom_logo.img", "auto_logo.img", 960),
}

@Serializable
internal data class GameArtworkMeta(
    val source: String? = null,
    val matchedTitle: String? = null,
    val steamAppId: Long? = null,
    val sgdbId: Long? = null,
    val vndbId: String? = null,
    val bangumiId: Long? = null,
    val autoFetchedAtMs: Long = 0L,
    val negativeUntilMs: Long = 0L,
    val pluginStageFetchedAtMs: Long = 0L,
)

/**
 * Multi-slot persistent artwork store (`cover`, `hero`, `logo`) with non-destructive merge:
 *
 * Priority per slot:
 *   1. User custom override (`custom_*.img`, via manual search or system Photo Picker — never overwritten)
 *   2. Plugin-provided art (`cover` from [PluginArtworkCache], plus `hero` & `logo` streamed via `openArtwork`)
 *   3. Silent background auto-scraped art (`auto_*.img`, via `artwork.amphora.build` + L0 local fingerprints)
 *   4. Offline files next to the `.exe` (`cover`/`hero`/`logo`)
 *   5. PE icon fallback
 */
internal class GameArtworkStore(
    private val rootDir: File,
    private val scope: CoroutineScope,
    private val pluginArtwork: PluginArtworkCache,
    private val plugins: () -> PluginHost,
    private val ensureIcon: suspend (Game) -> File?,
    private val autoFetchEnabled: () -> Boolean,
    val api: ArtworkApiClient = ArtworkApiClient(),
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val bgDispatcher = Dispatchers.IO.limitedParallelism(2)
    private val inflight = ConcurrentHashMap<String, Job>()
    private val transientBackoffUntil = ConcurrentHashMap<String, Long>()
    private val memoryCache = ConcurrentHashMap<String, GameArtwork>()

    private val _revisions = MutableStateFlow<Map<String, Long>>(emptyMap())
    val revisions: StateFlow<Map<String, Long>> = _revisions.asStateFlow()

    fun peekCached(gameId: String): GameArtwork? = memoryCache[gameId]

    fun hasCustomArtwork(gameId: String): Boolean {
        val dir = gameDir(gameId)
        return ArtworkSlot.entries.any { File(dir, it.customFile).isFile }
    }

    fun readMeta(gameId: String): GameArtworkMeta? {
        val file = File(gameDir(gameId), META_FILE)
        if (!file.isFile) return null
        return runCatching { json.decodeFromString<GameArtworkMeta>(file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    /** Loads the best available multi-slot [GameArtwork] off the main thread without blocking on network. */
    suspend fun load(game: Game, store: StoreCoverRef?): GameArtwork = withContext(Dispatchers.IO) {
        val dir = gameDir(game.id)
        val iconBitmap = runCatching { ensureIcon(game) }.getOrNull()?.let { BitmapFactory.decodeFile(it.path) }

        val customCover = decodeFile(File(dir, ArtworkSlot.Cover.customFile), ArtworkSlot.Cover.maxDim)
        val customHero = decodeFile(File(dir, ArtworkSlot.Hero.customFile), ArtworkSlot.Hero.maxDim)
        val customLogo = decodeFile(File(dir, ArtworkSlot.Logo.customFile), ArtworkSlot.Logo.maxDim)

        val pluginCoverImg = if (customCover == null && store != null) {
            pluginArtwork.peekOrDisk(store.pluginId, store.sourceGameId)
        } else {
            null
        }

        val autoCover = if (customCover == null && pluginCoverImg == null) {
            decodeFile(File(dir, ArtworkSlot.Cover.autoFile), ArtworkSlot.Cover.maxDim)
        } else {
            null
        }
        val autoHero = if (customHero == null) {
            decodeFile(File(dir, ArtworkSlot.Hero.autoFile), ArtworkSlot.Hero.maxDim)
        } else {
            null
        }
        val autoLogo = if (customLogo == null) {
            decodeFile(File(dir, ArtworkSlot.Logo.autoFile), ArtworkSlot.Logo.maxDim)
        } else {
            null
        }

        val localCover = if (customCover == null && pluginCoverImg == null && autoCover == null) {
            loadLocalArtBitmap(game.exePath, LocalArtKind.Cover)
        } else {
            null
        }
        val localHero = if (customHero == null && autoHero == null) {
            loadLocalArtBitmap(game.exePath, LocalArtKind.Hero)
        } else {
            null
        }
        val localLogo = if (customLogo == null && autoLogo == null) {
            loadLocalArtBitmap(game.exePath, LocalArtKind.Logo)
        } else {
            null
        }

        val coverBmp = customCover ?: autoCover ?: localCover
        val heroBmp = customHero ?: autoHero ?: localHero
        val logoBmp = customLogo ?: autoLogo ?: localLogo

        val coverImg = coverBmp?.asImageBitmap() ?: pluginCoverImg
        val heroImg = heroBmp?.asImageBitmap()
        val logoImg = logoBmp?.asImageBitmap()

        val paletteSource = heroBmp ?: coverBmp ?: pluginCoverImg?.asAndroidBitmap() ?: iconBitmap
        val palette = paletteSource?.let(::extractCoverPalette)

        GameArtwork(
            icon = iconBitmap?.asImageBitmap(),
            cover = coverImg,
            palette = palette,
            hero = heroImg,
            logo = logoImg,
        ).also { memoryCache[game.id] = it }
    }

    /**
     * Triggers silent background enrichment for missing `cover` / `hero` / `logo` slots:
     * - Plugin-managed games fetch `"hero"` and `"logo"` via plugin IPC (and fill any still-missing
     *   slots via `artwork.amphora.build` when enabled).
     * - Local games extract L0 directory/PE fingerprints and query `artwork.amphora.build` silently,
     *   persisting a 14-day negative cache on miss and never overwriting custom artwork.
     */
    fun scheduleEnrichment(game: Game, store: StoreCoverRef?) {
        if (inflight[game.id]?.isActive == true) return
        val now = nowMs()
        if ((transientBackoffUntil[game.id] ?: 0L) > now) return

        val job = scope.launch(bgDispatcher) {
            try {
                if (store != null) {
                    enrichPluginGame(game, store)
                } else if (autoFetchEnabled()) {
                    enrichLocalGame(game)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "artwork enrichment failed for ${game.id}", e)
                transientBackoffUntil[game.id] = nowMs() + TRANSIENT_BACKOFF_MS
            } finally {
                inflight.remove(game.id)
            }
        }
        inflight[game.id] = job
    }

    /** Downloads and saves a user-chosen online candidate as custom artwork (replaces previous custom set). */
    suspend fun applyCandidate(game: Game, candidate: ArtworkSearchCandidate): Boolean = withContext(Dispatchers.IO) {
        val resolved = api.lookup(
            appId = candidate.steamAppId,
            sgdbId = candidate.sgdbId,
            vndbId = candidate.vndbId,
            bgmId = candidate.bangumiId,
            title = if (candidate.steamAppId == null && candidate.sgdbId == null && candidate.vndbId == null &&
                candidate.bangumiId == null
            ) {
                candidate.title
            } else {
                null
            },
        )
        val coverUrl = resolved?.coverUrl ?: candidate.coverUrl
        val heroUrl = resolved?.heroUrl ?: candidate.heroUrl
        val logoUrl = resolved?.logoUrl ?: candidate.logoUrl

        val coverBytes = coverUrl?.let { api.downloadImage(it) }?.takeIf { isDecodable(it) }
        val heroBytes = heroUrl?.let { api.downloadImage(it) }?.takeIf { isDecodable(it) }
        val logoBytes = logoUrl?.let { api.downloadImage(it) }?.takeIf { isDecodable(it) }

        if (coverBytes == null && heroBytes == null && logoBytes == null) return@withContext false

        val dir = gameDir(game.id).apply { mkdirs() }
        // Clear previous custom slots cleanly when picking a new game identity.
        ArtworkSlot.entries.forEach { File(dir, it.customFile).delete() }
        if (coverBytes != null) atomicWrite(File(dir, ArtworkSlot.Cover.customFile), coverBytes)
        if (heroBytes != null) atomicWrite(File(dir, ArtworkSlot.Hero.customFile), heroBytes)
        if (logoBytes != null) atomicWrite(File(dir, ArtworkSlot.Logo.customFile), logoBytes)

        val prev = readMeta(game.id) ?: GameArtworkMeta()
        writeMeta(
            game.id,
            prev.copy(
                source = resolved?.source ?: candidate.source,
                matchedTitle = resolved?.title ?: candidate.title,
                steamAppId = resolved?.steamAppId ?: candidate.steamAppId,
                sgdbId = resolved?.sgdbId ?: candidate.sgdbId,
                vndbId = resolved?.vndbId ?: candidate.vndbId,
                bangumiId = resolved?.bangumiId ?: candidate.bangumiId,
                negativeUntilMs = 0L,
            ),
        )
        invalidate(game.id)
        true
    }

    /** Copies & downsamples a user-picked image from Android Photo Picker into a custom slot. */
    suspend fun applyCustomUri(game: Game, slot: ArtworkSlot, resolver: ContentResolver, uri: Uri): Boolean =
        withContext(Dispatchers.IO) {
            val raw = runCatching {
                resolver.openInputStream(uri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_PICKER_BYTES) return@use null
                    }
                    out.toByteArray()
                }
            }.getOrNull() ?: return@withContext false
            val encoded = normalizePickedImage(raw, slot.maxDim) ?: return@withContext false
            val dir = gameDir(game.id).apply { mkdirs() }
            atomicWrite(File(dir, slot.customFile), encoded)
            invalidate(game.id)
            true
        }

    /** Clears user custom overrides and negative cache so default plugin/auto artwork takes over. */
    suspend fun resetCustomArtwork(game: Game, store: StoreCoverRef?) = withContext(Dispatchers.IO) {
        val dir = gameDir(game.id)
        ArtworkSlot.entries.forEach { File(dir, it.customFile).delete() }
        val prev = readMeta(game.id)
        if (prev != null) {
            writeMeta(game.id, prev.copy(negativeUntilMs = 0L, autoFetchedAtMs = 0L, pluginStageFetchedAtMs = 0L))
        }
        transientBackoffUntil.remove(game.id)
        invalidate(game.id)
        scheduleEnrichment(game, store)
    }

    private suspend fun enrichPluginGame(game: Game, store: StoreCoverRef) {
        val dir = gameDir(game.id)
        val meta = readMeta(game.id) ?: GameArtworkMeta()
        val hasHero = File(dir, ArtworkSlot.Hero.customFile).isFile || File(dir, ArtworkSlot.Hero.autoFile).isFile
        val hasLogo = File(dir, ArtworkSlot.Logo.customFile).isFile || File(dir, ArtworkSlot.Logo.autoFile).isFile
        if (hasHero && hasLogo) return
        if (meta.pluginStageFetchedAtMs > 0L && nowMs() - meta.pluginStageFetchedAtMs < PLUGIN_STAGE_RETRY_MS) return

        var changed = false
        val session = runCatching { plugins().connect(store.pluginId) }.getOrNull()
        if (session != null) {
            if (!hasHero) {
                fetchPluginArtBytes(session, store.sourceGameId, ArtworkKind.HERO)?.let { bytes ->
                    dir.mkdirs()
                    atomicWrite(File(dir, ArtworkSlot.Hero.autoFile), bytes)
                    changed = true
                }
            }
            if (!hasLogo) {
                fetchPluginArtBytes(session, store.sourceGameId, KIND_LOGO)?.let { bytes ->
                    dir.mkdirs()
                    atomicWrite(File(dir, ArtworkSlot.Logo.autoFile), bytes)
                    changed = true
                }
            }
        }

        // If plugin didn't supply hero or logo, optionally top up from artwork.amphora.build when Steam AppID is known.
        val stillNeedsHero =
            !File(dir, ArtworkSlot.Hero.customFile).isFile && !File(dir, ArtworkSlot.Hero.autoFile).isFile
        val stillNeedsLogo =
            !File(dir, ArtworkSlot.Logo.customFile).isFile && !File(dir, ArtworkSlot.Logo.autoFile).isFile
        if ((stillNeedsHero || stillNeedsLogo) && autoFetchEnabled()) {
            val steamId = game.detectedAppId ?: store.sourceGameId.toLongOrNull()
            val hit = if (steamId != null) {
                api.lookup(appId = steamId, title = game.title)
            } else {
                api.lookup(title = game.title, exe = game.exeName)
            }
            if (hit != null && hit.matched) {
                if (stillNeedsHero && hit.heroUrl != null) {
                    api.downloadImage(hit.heroUrl)?.takeIf(::isDecodable)?.let {
                        dir.mkdirs()
                        atomicWrite(File(dir, ArtworkSlot.Hero.autoFile), it)
                        changed = true
                    }
                }
                if (stillNeedsLogo && hit.logoUrl != null) {
                    api.downloadImage(hit.logoUrl)?.takeIf(::isDecodable)?.let {
                        dir.mkdirs()
                        atomicWrite(File(dir, ArtworkSlot.Logo.autoFile), it)
                        changed = true
                    }
                }
            }
        }

        writeMeta(game.id, meta.copy(pluginStageFetchedAtMs = nowMs()))
        if (changed) invalidate(game.id)
    }

    private suspend fun enrichLocalGame(game: Game) {
        val dir = gameDir(game.id)
        val meta = readMeta(game.id) ?: GameArtworkMeta()
        val now = nowMs()
        if (meta.autoFetchedAtMs > 0L) return
        if (meta.negativeUntilMs > now) return

        val needCover = !File(dir, ArtworkSlot.Cover.customFile).isFile && !File(dir, ArtworkSlot.Cover.autoFile).isFile
        val needHero = !File(dir, ArtworkSlot.Hero.customFile).isFile && !File(dir, ArtworkSlot.Hero.autoFile).isFile
        val needLogo = !File(dir, ArtworkSlot.Logo.customFile).isFile && !File(dir, ArtworkSlot.Logo.autoFile).isFile
        if (!needCover && !needHero && !needLogo) return

        val fp = LocalGameFingerprint.inspect(game)
        var result: ArtworkLookupResponse? = null
        if (fp.steamAppId != null) {
            result = api.lookup(appId = fp.steamAppId, title = fp.primaryQuery)
        }
        if (result == null || !result.matched) {
            for (candidateTitle in fp.titleCandidates.take(2)) {
                val attempt = api.lookup(title = candidateTitle, exe = fp.exeName)
                if (attempt == null) {
                    // Transient network / 429 error: back off in memory without poisoning 14-day negative cache.
                    transientBackoffUntil[game.id] = nowMs() + TRANSIENT_BACKOFF_MS
                    return
                }
                result = attempt
                if (attempt.matched) break
            }
        }

        if (result == null) {
            transientBackoffUntil[game.id] = nowMs() + TRANSIENT_BACKOFF_MS
            return
        }
        if (!result.matched) {
            writeMeta(game.id, meta.copy(negativeUntilMs = now + NEGATIVE_CACHE_MS))
            return
        }

        var changed = false
        if (needCover && result.coverUrl != null) {
            api.downloadImage(result.coverUrl)?.takeIf(::isDecodable)?.let {
                dir.mkdirs()
                atomicWrite(File(dir, ArtworkSlot.Cover.autoFile), it)
                changed = true
            }
        }
        if (needHero && result.heroUrl != null) {
            api.downloadImage(result.heroUrl)?.takeIf(::isDecodable)?.let {
                dir.mkdirs()
                atomicWrite(File(dir, ArtworkSlot.Hero.autoFile), it)
                changed = true
            }
        }
        if (needLogo && result.logoUrl != null) {
            api.downloadImage(result.logoUrl)?.takeIf(::isDecodable)?.let {
                dir.mkdirs()
                atomicWrite(File(dir, ArtworkSlot.Logo.autoFile), it)
                changed = true
            }
        }

        writeMeta(
            game.id,
            meta.copy(
                source = result.source,
                matchedTitle = result.title,
                steamAppId = result.steamAppId,
                sgdbId = result.sgdbId,
                vndbId = result.vndbId,
                bangumiId = result.bangumiId,
                autoFetchedAtMs = nowMs(),
                negativeUntilMs = 0L,
            ),
        )
        if (changed) invalidate(game.id)
    }

    private suspend fun fetchPluginArtBytes(
        session: build.amphora.plugin.host.PluginSession,
        sourceGameId: String,
        kind: String,
    ): ByteArray? = try {
        session.openArtwork(sourceGameId, kind)?.let { pfd ->
            withContext(Dispatchers.IO) {
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use(PluginArtworkCache::readBounded)
            }
        }?.takeIf(::isDecodable)
    } catch (e: CancellationException) {
        throw e
    } catch (_: PluginException) {
        null
    } catch (_: IOException) {
        null
    }

    private fun invalidate(gameId: String) {
        memoryCache.remove(gameId)
        _revisions.update { map -> map + (gameId to ((map[gameId] ?: 0L) + 1L)) }
    }

    private fun gameDir(gameId: String): File =
        File(rootDir, gameId.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "game" })

    private fun writeMeta(gameId: String, meta: GameArtworkMeta) {
        val dir = gameDir(gameId).apply { mkdirs() }
        atomicWrite(File(dir, META_FILE), json.encodeToString(meta).toByteArray(Charsets.UTF_8))
    }

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        runCatching {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
        }
    }

    private fun isDecodable(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        return opts.outWidth > 0 && opts.outHeight > 0
    }

    private fun decodeFile(file: File, maxDim: Int): Bitmap? {
        if (!file.isFile || !file.canRead() || file.length() <= 0L) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val largest = maxOf(bounds.outWidth, bounds.outHeight)
        while (largest / sample > maxDim) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun normalizePickedImage(raw: ByteArray, maxDim: Int): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val largest = maxOf(bounds.outWidth, bounds.outHeight)
        while (largest / (sample * 2) >= maxDim) sample *= 2
        val bmp =
            BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
        return try {
            val out = ByteArrayOutputStream()
            val format = if (bmp.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            bmp.compress(format, 90, out)
            out.toByteArray().takeIf { it.isNotEmpty() }
        } finally {
            bmp.recycle()
        }
    }

    companion object {
        private const val TAG = "GameArtworkStore"
        private const val KIND_LOGO = "logo"
        private const val META_FILE = "meta.json"
        private const val NEGATIVE_CACHE_MS = 14L * 24 * 60 * 60 * 1000
        private const val TRANSIENT_BACKOFF_MS = 10L * 60 * 1000
        private const val PLUGIN_STAGE_RETRY_MS = 7L * 24 * 60 * 60 * 1000
        private const val MAX_PICKER_BYTES = 24 * 1024 * 1024
    }
}
