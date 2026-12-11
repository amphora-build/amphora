package build.amphora.artwork

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class ArtworkLookupResponse(
    val format: Int = 1,
    val matched: Boolean = false,
    val source: String? = null,
    val confidence: String? = null,
    val title: String? = null,
    val steamAppId: Long? = null,
    val sgdbId: Long? = null,
    val vndbId: String? = null,
    val bangumiId: Long? = null,
    val coverUrl: String? = null,
    val heroUrl: String? = null,
    val logoUrl: String? = null,
    val capsuleUrl: String? = null,
)

@Serializable
internal data class ArtworkSearchCandidate(
    val id: String,
    val source: String,
    val title: String,
    val subtitle: String? = null,
    val steamAppId: Long? = null,
    val sgdbId: Long? = null,
    val vndbId: String? = null,
    val bangumiId: Long? = null,
    val coverUrl: String? = null,
    val heroUrl: String? = null,
    val logoUrl: String? = null,
)

@Serializable
internal data class ArtworkSearchResponse(
    val format: Int = 1,
    val query: String = "",
    val results: List<ArtworkSearchCandidate> = emptyList(),
)

/**
 * Thin HTTPS client for `artwork.amphora.build` (isolated Cloudflare Worker aggregating Steam,
 * SteamGridDB, VNDB, and Bangumi). Returns null on transient transport / 429 / 5xx errors so
 * callers can distinguish a real `matched = false` from an offline/throttled failure.
 */
internal class ArtworkApiClient(private val baseUrl: String = DEFAULT_BASE_URL) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun lookup(
        appId: Long? = null,
        sgdbId: Long? = null,
        vndbId: String? = null,
        bgmId: Long? = null,
        title: String? = null,
        exe: String? = null,
    ): ArtworkLookupResponse? {
        val params = buildList {
            appId?.takeIf { it > 0L }?.let { add("appId=$it") }
            sgdbId?.takeIf { it > 0L }?.let { add("sgdbId=$it") }
            vndbId?.takeIf { it.isNotBlank() }?.let { add("vndbId=${enc(it)}") }
            bgmId?.takeIf { it > 0L }?.let { add("bgmId=$it") }
            title?.takeIf { it.isNotBlank() }?.let { add("title=${enc(it)}") }
            exe?.takeIf { it.isNotBlank() }?.let { add("exe=${enc(it)}") }
        }
        if (params.isEmpty()) return null
        val body = httpGetText("$baseUrl/v1/artwork/lookup?${params.joinToString("&")}") ?: return null
        return runCatching { json.decodeFromString<ArtworkLookupResponse>(body) }.getOrNull()
    }

    /**
     * Searches candidates by query, with direct-ID shortcuts so players can paste a Steam AppID
     * (`1366540`), VNDB ID (`v2002`), or Bangumi ID (`bgm:54898`) to lock an exact match.
     */
    suspend fun search(rawQuery: String, limit: Int = 8): List<ArtworkSearchCandidate>? {
        val trimmed = rawQuery.trim()
        if (trimmed.length < 2) return emptyList()

        val direct = parseDirectIdQuery(trimmed)
        if (direct != null) {
            val hit = lookup(
                appId = direct.appId,
                vndbId = direct.vndbId,
                bgmId = direct.bgmId,
            ) ?: return null
            if (!hit.matched) return emptyList()
            val src = when {
                hit.steamAppId != null -> "steam"
                hit.vndbId != null -> "vndb"
                hit.bangumiId != null -> "bangumi"
                else -> hit.source ?: "steamgriddb"
            }
            val id = when {
                hit.steamAppId != null -> "steam:${hit.steamAppId}"
                hit.vndbId != null -> "vndb:${hit.vndbId}"
                hit.bangumiId != null -> "bgm:${hit.bangumiId}"
                hit.sgdbId != null -> "sgdb:${hit.sgdbId}"
                else -> "direct:$trimmed"
            }
            return listOf(
                ArtworkSearchCandidate(
                    id = id,
                    source = src,
                    title = hit.title ?: trimmed,
                    subtitle = when {
                        hit.steamAppId != null -> "Steam · ${hit.steamAppId}"
                        hit.vndbId != null -> "VNDB · ${hit.vndbId}"
                        hit.bangumiId != null -> "Bangumi · ${hit.bangumiId}"
                        else -> hit.source
                    },
                    steamAppId = hit.steamAppId,
                    sgdbId = hit.sgdbId,
                    vndbId = hit.vndbId,
                    bangumiId = hit.bangumiId,
                    coverUrl = hit.coverUrl,
                    heroUrl = hit.heroUrl,
                    logoUrl = hit.logoUrl,
                ),
            )
        }

        val body = httpGetText("$baseUrl/v1/artwork/search?q=${enc(trimmed)}&limit=$limit") ?: return null
        return runCatching { json.decodeFromString<ArtworkSearchResponse>(body).results }.getOrNull()
    }

    suspend fun downloadImage(url: String, maxBytes: Int = MAX_IMAGE_BYTES): ByteArray? = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://")) return@withContext null
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = IMAGE_READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
            }
            if (conn.responseCode !in 200..299) return@withContext null
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) return@withContext null
                }
                out.toByteArray().takeIf { it.isNotEmpty() }
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private suspend fun httpGetText(url: String): String? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = API_READ_TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode != 200) return@withContext null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    internal data class DirectIdQuery(val appId: Long? = null, val vndbId: String? = null, val bgmId: Long? = null)

    companion object {
        const val DEFAULT_BASE_URL: String = "https://artwork.amphora.build"
        private const val USER_AGENT = "Amphora-Android/1.0"
        private const val CONNECT_TIMEOUT_MS = 6_000
        private const val API_READ_TIMEOUT_MS = 8_000
        private const val IMAGE_READ_TIMEOUT_MS = 12_000
        private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024

        private val STEAM_ID_RE = Regex("""^(?:steam:)?([1-9][0-9]{1,8})$""", RegexOption.IGNORE_CASE)
        private val VNDB_ID_RE = Regex("""^(?:vndb:)?(v[1-9][0-9]{0,7})$""", RegexOption.IGNORE_CASE)
        private val BGM_ID_RE = Regex("""^(?:bgm|bangumi):([1-9][0-9]{0,8})$""", RegexOption.IGNORE_CASE)

        internal fun parseDirectIdQuery(raw: String): DirectIdQuery? {
            val s = raw.trim()
            STEAM_ID_RE.matchEntire(s)?.let { return DirectIdQuery(appId = it.groupValues[1].toLong()) }
            VNDB_ID_RE.matchEntire(s)?.let { return DirectIdQuery(vndbId = it.groupValues[1].lowercase()) }
            BGM_ID_RE.matchEntire(s)?.let { return DirectIdQuery(bgmId = it.groupValues[1].toLong()) }
            return null
        }

        private fun enc(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
    }
}
