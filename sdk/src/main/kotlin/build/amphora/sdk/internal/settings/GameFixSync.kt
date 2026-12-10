package build.amphora.sdk.internal.settings

import build.amphora.sdk.engine.GameFix
import build.amphora.sdk.internal.AmphoraJson
import build.amphora.sdk.internal.AmphoraLog
import build.amphora.sdk.internal.io.writeAtomically
import build.amphora.sdk.internal.io.writeTextAtomically
import build.amphora.sdk.internal.session.Ed25519Verifier
import build.amphora.sdk.internal.session.ShaderCacheSync
import build.amphora.sdk.settings.SettingsCatalog
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.serialization.Serializable

/**
 * Syncs Ed25519-signed maintained per-game fixes from `amphora-cache` (`<baseUrl>/v1/fixes/`).
 *
 * Wire format (parallel to `amphora-foz-v1` in [ShaderCacheSync]):
 * - `GET <baseUrl>/v1/fixes/v1.meta.json`: [RemoteFixMeta] signed over UTF-8
 *   `amphora-fixes-v1\n{format}\n{sha256_lower}\n{size}\n{updatedAt}` (no trailing newline).
 * - `GET <baseUrl>/v1/fixes/v1.json`: [RemoteFixBundle] whose raw bytes must match `meta.sha256`
 *   and `meta.size`.
 *
 * Every fix is additionally sanitized against [SettingsCatalog] so a newer catalog introducing a
 * future setting ID degrades gracefully instead of breaking an older SDK build. All network I/O is
 * strictly bounded and non-fatal: offline devices keep their last verified local copy.
 */
internal object GameFixSync {
    internal const val BUNDLE_FORMAT: Int = 1
    private const val SIGNATURE_DOMAIN = "amphora-fixes-v1"
    private const val META_FILE = "v1.meta.json"
    private const val BUNDLE_FILE = "v1.json"
    private const val CHECKED_FILE = "v1.checked"
    private const val MAX_META_BYTES = 16 * 1024
    private const val MAX_BUNDLE_BYTES = 1024 * 1024 // 1 MiB
    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val READ_TIMEOUT_MS = 8_000
    internal const val SUCCESS_TTL_MS: Long = 6L * 60L * 60L * 1000L // 6 hours
    internal const val ERROR_BACKOFF_MS: Long = 30L * 60L * 1000L // 30 minutes
    internal const val DISABLED_503_BACKOFF_MS: Long = 6L * 60L * 60L * 1000L // 6 hours

    private val SHA256_REGEX = Regex("""^[0-9a-f]{64}$""")
    private val SIGNATURE_REGEX = Regex("""^[0-9a-f]{128}$""")

    @Serializable
    internal data class RemoteFixMeta(
        val format: Int = BUNDLE_FORMAT,
        val sha256: String,
        val size: Long,
        val updatedAt: String = "",
        val signature: String? = null,
        val keyId: String? = null,
    )

    @Serializable
    internal data class RemoteFixBundle(
        val format: Int = BUNDLE_FORMAT,
        val updatedAt: String = "",
        val fixes: List<GameFix> = emptyList(),
    )

    @Serializable
    private data class RemoteFixRuleBundle(
        val format: Int = BUNDLE_FORMAT,
        val updatedAt: String = "",
        val fixes: List<GameFixRule> = emptyList(),
    )

    internal data class SyncOutcome(
        val status: String,
        val fixes: List<GameFix>? = null,
        val rules: List<GameFixRule>? = null,
    )

    /** Canonical bytes signed by the publisher (`amphora-fixes-v1\n{format}\n{sha256_lower}\n{size}\n{updatedAt}`). */
    internal fun signedPayload(format: Int, sha256: String, size: Long, updatedAt: String): ByteArray =
        listOf(SIGNATURE_DOMAIN, format.toString(), sha256.lowercase(), size.toString(), updatedAt)
            .joinToString("\n")
            .toByteArray(Charsets.UTF_8)

    /** Returns `null` when [meta] carries a valid signature by a trusted key, else the rejection reason. */
    internal fun verifyMeta(meta: RemoteFixMeta, trustedPublicKeys: Map<String, ByteArray>): String? {
        if (meta.format != BUNDLE_FORMAT) return "unsupported_format"
        if (!SHA256_REGEX.matches(meta.sha256.lowercase())) return "malformed_sha256"
        if (meta.size !in 2L..MAX_BUNDLE_BYTES.toLong()) return "invalid_size"
        val signature = meta.signature ?: return "unsigned"
        val key = meta.keyId?.let { trustedPublicKeys[it] } ?: return "untrusted_key"
        if (!SIGNATURE_REGEX.matches(signature)) return "malformed_signature"
        val payload = signedPayload(meta.format, meta.sha256, meta.size, meta.updatedAt)
        return if (Ed25519Verifier.verify(key, payload, hexBytes(signature))) null else "bad_signature"
    }

    /**
     * Filters [fixes] so only entries matching a real target with valid per-game [SettingsCatalog]
     * values survive. Unknown or invalid keys are dropped per entry for forward compatibility.
     */
    internal fun sanitizeFixes(fixes: List<GameFix>): List<GameFix> = fixes.mapNotNull { fix ->
        val m = fix.match
        val hasTarget =
            !m.exeSha256.isNullOrBlank() || !m.exeName.isNullOrBlank() || (m.steamAppId != null && m.steamAppId > 0L)
        if (!hasTarget || fix.reason.isBlank()) return@mapNotNull null
        val validValues =
            fix.values.filter { (id, value) ->
                val spec = SettingsCatalog[id] ?: return@filter false
                spec.scope.game && spec.type.validate(value) == null
            }
        if (validValues.isEmpty()) return@mapNotNull null
        fix.copy(values = validValues)
    }

    /**
     * Loads previously synced fixes from [fixesDir] only if both the stored Ed25519 signature and
     * raw SHA-256 still verify. Corrupt or tampered files are purged.
     */
    fun loadCached(
        fixesDir: File,
        trustedPublicKeys: Map<String, ByteArray> = ShaderCacheSync.TRUSTED_PUBLIC_KEYS,
    ): List<GameFix> = loadCachedRules(fixesDir, trustedPublicKeys).map { it.toGameFix() }.let(::sanitizeFixes)

    /**
     * Loads full [GameFixRule]s (including declarative `registry`, `iniPatches`, `exeRewrite`,
     * `addons`) from [fixesDir] after verifying both Ed25519 signature and SHA-256 digest.
     */
    fun loadCachedRules(
        fixesDir: File,
        trustedPublicKeys: Map<String, ByteArray> = ShaderCacheSync.TRUSTED_PUBLIC_KEYS,
    ): List<GameFixRule> {
        val metaFile = File(fixesDir, META_FILE)
        val bundleFile = File(fixesDir, BUNDLE_FILE)
        if (!metaFile.isFile || !bundleFile.isFile) return emptyList()
        return runCatching {
            val meta = AmphoraJson.decodeFromString(RemoteFixMeta.serializer(), metaFile.readText())
            val reject = verifyMeta(meta, trustedPublicKeys)
            if (reject != null) {
                AmphoraLog.w("fixes-sync: purging cached fixes ($reject)")
                purgeCached(fixesDir)
                return emptyList()
            }
            val bytes = bundleFile.readBytes()
            if (bytes.size.toLong() != meta.size || sha256Hex(bytes) != meta.sha256.lowercase()) {
                AmphoraLog.w("fixes-sync: purging cached fixes (digest_mismatch)")
                purgeCached(fixesDir)
                return emptyList()
            }
            val bundle = AmphoraJson.decodeFromString(RemoteFixRuleBundle.serializer(), bytes.toString(Charsets.UTF_8))
            if (bundle.format != BUNDLE_FORMAT) {
                purgeCached(fixesDir)
                return emptyList()
            }
            GameFixActions.sanitizeRules(bundle.fixes)
        }.getOrElse { err ->
            AmphoraLog.w("fixes-sync: failed to load cached fixes; purging", err)
            purgeCached(fixesDir)
            emptyList()
        }
    }

    /**
     * Checks `<baseUrl>/v1/fixes/v1.meta.json` and, if newer and verified, downloads and persists
     * `v1.json`. Returns a non-null [SyncOutcome.fixes] only when fresh fixes were persisted.
     */
    fun sync(
        baseUrl: String?,
        fixesDir: File,
        nowMs: Long = System.currentTimeMillis(),
        trustedPublicKeys: Map<String, ByteArray> = ShaderCacheSync.TRUSTED_PUBLIC_KEYS,
    ): SyncOutcome {
        val cleanBase = baseUrl?.trim()?.trimEnd('/').orEmpty()
        if (cleanBase.isEmpty()) return SyncOutcome("no_url")

        val nextAllowed = readNextCheckAt(fixesDir)
        if (nextAllowed > nowMs) return SyncOutcome("ttl_skip")

        return runCatching {
            val metaResp = httpGet("$cleanBase/v1/fixes/$META_FILE", MAX_META_BYTES)
            when (metaResp.code) {
                404 -> {
                    writeNextCheckAt(fixesDir, nowMs + SUCCESS_TTL_MS)
                    return SyncOutcome("not_found")
                }
                503 -> {
                    writeNextCheckAt(fixesDir, nowMs + DISABLED_503_BACKOFF_MS)
                    return SyncOutcome("disabled")
                }
                !in 200..299 -> {
                    writeNextCheckAt(fixesDir, nowMs + ERROR_BACKOFF_MS)
                    return SyncOutcome("http_${metaResp.code}")
                }
            }
            val metaText = metaResp.bytes.toString(Charsets.UTF_8)
            val meta = AmphoraJson.decodeFromString(RemoteFixMeta.serializer(), metaText)
            val reject = verifyMeta(meta, trustedPublicKeys)
            if (reject != null) {
                AmphoraLog.w("fixes-sync: rejected remote meta ($reject)")
                writeNextCheckAt(fixesDir, nowMs + ERROR_BACKOFF_MS)
                return SyncOutcome("rejected_$reject")
            }

            val cachedMeta =
                runCatching {
                    val f = File(fixesDir, META_FILE)
                    if (f.isFile && File(fixesDir, BUNDLE_FILE).isFile) {
                        AmphoraJson.decodeFromString(RemoteFixMeta.serializer(), f.readText())
                    } else {
                        null
                    }
                }.getOrNull()
            if (cachedMeta != null && cachedMeta.sha256.equals(meta.sha256, ignoreCase = true)) {
                writeNextCheckAt(fixesDir, nowMs + SUCCESS_TTL_MS)
                return SyncOutcome("up_to_date")
            }

            val bundleResp = httpGet("$cleanBase/v1/fixes/$BUNDLE_FILE", MAX_BUNDLE_BYTES)
            if (bundleResp.code !in 200..299) {
                writeNextCheckAt(fixesDir, nowMs + ERROR_BACKOFF_MS)
                return SyncOutcome("bundle_http_${bundleResp.code}")
            }
            val bundleBytes = bundleResp.bytes
            if (bundleBytes.size.toLong() != meta.size || sha256Hex(bundleBytes) != meta.sha256.lowercase()) {
                AmphoraLog.w("fixes-sync: rejected remote bundle (digest_mismatch)")
                writeNextCheckAt(fixesDir, nowMs + ERROR_BACKOFF_MS)
                return SyncOutcome("rejected_digest_mismatch")
            }
            val bundle =
                AmphoraJson.decodeFromString(RemoteFixRuleBundle.serializer(), bundleBytes.toString(Charsets.UTF_8))
            if (bundle.format != BUNDLE_FORMAT) {
                writeNextCheckAt(fixesDir, nowMs + ERROR_BACKOFF_MS)
                return SyncOutcome("rejected_format")
            }

            val sanitizedRules = GameFixActions.sanitizeRules(bundle.fixes)
            val sanitized = sanitizeFixes(sanitizedRules.map { it.toGameFix() })
            fixesDir.mkdirs()
            writeAtomically(File(fixesDir, BUNDLE_FILE), bundleBytes)
            writeTextAtomically(File(fixesDir, META_FILE), metaText)
            writeNextCheckAt(fixesDir, nowMs + SUCCESS_TTL_MS)
            AmphoraLog.i("fixes-sync: updated ${sanitizedRules.size} per-game fix(es) (${meta.updatedAt})")
            SyncOutcome("updated", sanitized, sanitizedRules)
        }.getOrElse { err ->
            AmphoraLog.w("fixes-sync: sync failed", err)
            runCatching { writeNextCheckAt(fixesDir, nowMs + ERROR_BACKOFF_MS) }
            SyncOutcome("error")
        }
    }

    private data class HttpResponse(val code: Int, val bytes: ByteArray)

    private fun httpGet(url: String, maxBytes: Int): HttpResponse {
        val conn =
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Amphora-SDK/1")
                setRequestProperty("Accept", "application/json")
            }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            if (stream == null) return HttpResponse(code, ByteArray(0))
            val out = ByteArrayOutputStream()
            stream.use { input ->
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) error("response exceeds $maxBytes bytes")
                    out.write(buf, 0, n)
                }
            }
            return HttpResponse(code, out.toByteArray())
        } finally {
            conn.disconnect()
        }
    }

    private fun purgeCached(fixesDir: File) {
        File(fixesDir, META_FILE).delete()
        File(fixesDir, BUNDLE_FILE).delete()
    }

    private fun readNextCheckAt(fixesDir: File): Long =
        runCatching { File(fixesDir, CHECKED_FILE).takeIf { it.isFile }?.readText()?.trim()?.toLong() ?: 0L }
            .getOrDefault(0L)

    private fun writeNextCheckAt(fixesDir: File, nextMs: Long) {
        fixesDir.mkdirs()
        writeTextAtomically(File(fixesDir, CHECKED_FILE), nextMs.toString())
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun hexBytes(hex: String): ByteArray = ByteArray(hex.length / 2) { i ->
        hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }
}
