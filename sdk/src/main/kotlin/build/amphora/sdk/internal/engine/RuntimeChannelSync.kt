package build.amphora.sdk.internal.engine

import build.amphora.sdk.engine.AddonArtifact
import build.amphora.sdk.engine.Component
import build.amphora.sdk.engine.Recipe
import build.amphora.sdk.engine.RuntimeArtifact
import build.amphora.sdk.internal.AmphoraJson
import build.amphora.sdk.internal.AmphoraLog
import build.amphora.sdk.internal.io.writeAtomically
import build.amphora.sdk.internal.io.writeTextAtomically
import build.amphora.sdk.internal.session.Ed25519Verifier
import build.amphora.sdk.internal.session.ShaderCacheSync
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.serialization.Serializable

/**
 * Syncs Ed25519-signed protocol-scoped runtime channel manifests from `amphora-cache`
 * (`<baseUrl>/v1/runtime/p<protocol>.{meta.json,json}`).
 *
 * Wire format (parallel to `amphora-foz-v1` and `amphora-fixes-v1`):
 * - `GET <baseUrl>/v1/runtime/p<protocol>.meta.json`: [RemoteRuntimeMeta] signed over UTF-8
 *   `amphora-runtime-v1\n{protocol}\n{format}\n{sha256_lower}\n{size}\n{updatedAt}` (no trailing newline).
 * - `GET <baseUrl>/v1/runtime/p<protocol>.json`: [RemoteRuntimeManifest] whose raw bytes must match
 *   `meta.sha256` and `meta.size`, and whose `protocol` must match [PROTOCOL_VERSION].
 *
 * Separating runtime updates by host↔`wineandroid.drv` [PROTOCOL_VERSION] guarantees an older APK
 * never receives a runtime whose JNI/socket ABI changed, while compatible Mesa/DXVK/vkd3d/FEX/Wine
 * updates can ship independently of APK releases.
 */
internal object RuntimeChannelSync {
    /** Current host↔`wineandroid.drv` JNI/socket compatibility protocol version. */
    internal const val PROTOCOL_VERSION: Int = 1
    internal const val MANIFEST_FORMAT: Int = Recipe.FORMAT
    private const val SIGNATURE_DOMAIN = "amphora-runtime-v1"
    private const val MAX_META_BYTES = 16 * 1024
    private const val MAX_MANIFEST_BYTES = 256 * 1024
    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val READ_TIMEOUT_MS = 8_000
    internal const val SUCCESS_TTL_MS: Long = 6L * 60L * 60L * 1000L // 6 hours
    internal const val ERROR_BACKOFF_MS: Long = 30L * 60L * 1000L // 30 minutes
    internal const val DISABLED_503_BACKOFF_MS: Long = 6L * 60L * 60L * 1000L // 6 hours

    private val SHA256_REGEX = Regex("""^[0-9a-f]{64}$""")
    private val SIGNATURE_REGEX = Regex("""^[0-9a-f]{128}$""")

    @Serializable
    internal data class RemoteRuntimeMeta(
        val format: Int = MANIFEST_FORMAT,
        val protocol: Int = PROTOCOL_VERSION,
        val id: String = "",
        val sha256: String,
        val size: Long,
        val updatedAt: String = "",
        val signature: String? = null,
        val keyId: String? = null,
    )

    @Serializable
    internal data class RemoteRuntimeManifest(
        val format: Int = MANIFEST_FORMAT,
        val protocol: Int = PROTOCOL_VERSION,
        val id: String,
        val updatedAt: String = "",
        val runtime: RuntimeArtifact,
        val components: Set<Component>,
        val mono: AddonArtifact? = null,
        val notes: String? = null,
    ) {
        /** Overlays this channel's runtime/mono/components onto [base], preserving fixes and cloud URL. */
        fun toRecipe(base: Recipe): Recipe = base.copy(
            format = format,
            id = id,
            runtime = runtime,
            components = components,
            mono = mono,
        )
    }

    internal data class SyncOutcome(val status: String, val manifest: RemoteRuntimeManifest? = null)

    internal fun signedPayload(protocol: Int, format: Int, sha256: String, size: Long, updatedAt: String): ByteArray =
        listOf(
            SIGNATURE_DOMAIN,
            protocol.toString(),
            format.toString(),
            sha256.lowercase(),
            size.toString(),
            updatedAt,
        ).joinToString("\n").toByteArray(Charsets.UTF_8)

    internal fun verifyMeta(
        meta: RemoteRuntimeMeta,
        expectedProtocol: Int = PROTOCOL_VERSION,
        trustedPublicKeys: Map<String, ByteArray>,
    ): String? {
        if (meta.format != MANIFEST_FORMAT) return "unsupported_format"
        if (meta.protocol != expectedProtocol) return "protocol_mismatch"
        if (!SHA256_REGEX.matches(meta.sha256.lowercase())) return "malformed_sha256"
        if (meta.size !in 2L..MAX_MANIFEST_BYTES.toLong()) return "invalid_size"
        val signature = meta.signature ?: return "unsigned"
        val key = meta.keyId?.let { trustedPublicKeys[it] } ?: return "untrusted_key"
        if (!SIGNATURE_REGEX.matches(signature)) return "malformed_signature"
        val payload = signedPayload(meta.protocol, meta.format, meta.sha256, meta.size, meta.updatedAt)
        return if (Ed25519Verifier.verify(key, payload, hexBytes(signature))) null else "bad_signature"
    }

    internal fun validateManifest(manifest: RemoteRuntimeManifest, expectedProtocol: Int = PROTOCOL_VERSION): String? {
        if (manifest.format != MANIFEST_FORMAT) return "unsupported_format"
        if (manifest.protocol != expectedProtocol) return "protocol_mismatch"
        if (manifest.id.isBlank()) return "blank_id"
        if (Component.Wine !in manifest.components) return "missing_wine_component"
        val rt = manifest.runtime
        if (!rt.url.startsWith("https://") || !rt.url.endsWith("/${rt.archiveName}")) return "invalid_runtime_url"
        if (!SHA256_REGEX.matches(rt.sha256.lowercase())) return "invalid_runtime_sha256"
        if (rt.size <= 0L || rt.files <= 0 || rt.bytes <= 0L) return "invalid_runtime_totals"
        manifest.mono?.let { mono ->
            if (!mono.url.startsWith("https://")) return "invalid_mono_url"
            if (!SHA256_REGEX.matches(mono.sha256.lowercase())) return "invalid_mono_sha256"
            if (mono.size <= 0L || mono.files <= 0 || mono.bytes <= 0L) return "invalid_mono_totals"
        }
        return null
    }

    /** Loads a previously synced manifest from [channelDir] only if its signature and digest still verify. */
    fun loadCached(
        channelDir: File,
        protocol: Int = PROTOCOL_VERSION,
        trustedPublicKeys: Map<String, ByteArray> = ShaderCacheSync.TRUSTED_PUBLIC_KEYS,
    ): RemoteRuntimeManifest? {
        val metaFile = File(channelDir, metaFileName(protocol))
        val manifestFile = File(channelDir, manifestFileName(protocol))
        if (!metaFile.isFile || !manifestFile.isFile) return null
        return runCatching {
            val meta = AmphoraJson.decodeFromString(RemoteRuntimeMeta.serializer(), metaFile.readText())
            val reject = verifyMeta(meta, protocol, trustedPublicKeys)
            if (reject != null) {
                AmphoraLog.w("runtime-channel: purging cached p$protocol ($reject)")
                purgeCached(channelDir, protocol)
                return null
            }
            val bytes = manifestFile.readBytes()
            if (bytes.size.toLong() != meta.size || sha256Hex(bytes) != meta.sha256.lowercase()) {
                AmphoraLog.w("runtime-channel: purging cached p$protocol (digest_mismatch)")
                purgeCached(channelDir, protocol)
                return null
            }
            val manifest =
                AmphoraJson.decodeFromString(RemoteRuntimeManifest.serializer(), bytes.toString(Charsets.UTF_8))
            val invalid = validateManifest(manifest, protocol)
            if (invalid != null) {
                AmphoraLog.w("runtime-channel: purging cached p$protocol ($invalid)")
                purgeCached(channelDir, protocol)
                return null
            }
            manifest
        }.getOrElse { err ->
            AmphoraLog.w("runtime-channel: failed to load cached p$protocol; purging", err)
            purgeCached(channelDir, protocol)
            null
        }
    }

    /**
     * Checks `<baseUrl>/v1/runtime/p<protocol>.meta.json` and, when newer and verified, downloads and
     * persists `p<protocol>.json`. Never swaps an active runtime mid-session.
     */
    fun sync(
        baseUrl: String?,
        channelDir: File,
        protocol: Int = PROTOCOL_VERSION,
        nowMs: Long = System.currentTimeMillis(),
        trustedPublicKeys: Map<String, ByteArray> = ShaderCacheSync.TRUSTED_PUBLIC_KEYS,
    ): SyncOutcome {
        val cleanBase = baseUrl?.trim()?.trimEnd('/').orEmpty()
        if (cleanBase.isEmpty()) return SyncOutcome("no_url")

        val nextAllowed = readNextCheckAt(channelDir, protocol)
        if (nextAllowed > nowMs) return SyncOutcome("ttl_skip")

        return runCatching {
            val metaName = metaFileName(protocol)
            val manifestName = manifestFileName(protocol)
            val metaResp = httpGet("$cleanBase/v1/runtime/$metaName", MAX_META_BYTES)
            when (metaResp.code) {
                404 -> {
                    writeNextCheckAt(channelDir, protocol, nowMs + SUCCESS_TTL_MS)
                    return SyncOutcome("not_found")
                }
                503 -> {
                    writeNextCheckAt(channelDir, protocol, nowMs + DISABLED_503_BACKOFF_MS)
                    return SyncOutcome("disabled")
                }
                !in 200..299 -> {
                    writeNextCheckAt(channelDir, protocol, nowMs + ERROR_BACKOFF_MS)
                    return SyncOutcome("http_${metaResp.code}")
                }
            }
            val metaText = metaResp.bytes.toString(Charsets.UTF_8)
            val meta = AmphoraJson.decodeFromString(RemoteRuntimeMeta.serializer(), metaText)
            val reject = verifyMeta(meta, protocol, trustedPublicKeys)
            if (reject != null) {
                AmphoraLog.w("runtime-channel: rejected remote p$protocol meta ($reject)")
                writeNextCheckAt(channelDir, protocol, nowMs + ERROR_BACKOFF_MS)
                return SyncOutcome("rejected_$reject")
            }

            val cachedMeta =
                runCatching {
                    val f = File(channelDir, metaName)
                    if (f.isFile && File(channelDir, manifestName).isFile) {
                        AmphoraJson.decodeFromString(RemoteRuntimeMeta.serializer(), f.readText())
                    } else {
                        null
                    }
                }.getOrNull()
            if (cachedMeta != null && cachedMeta.sha256.equals(meta.sha256, ignoreCase = true)) {
                writeNextCheckAt(channelDir, protocol, nowMs + SUCCESS_TTL_MS)
                return SyncOutcome("up_to_date")
            }

            val bodyResp = httpGet("$cleanBase/v1/runtime/$manifestName", MAX_MANIFEST_BYTES)
            if (bodyResp.code !in 200..299) {
                writeNextCheckAt(channelDir, protocol, nowMs + ERROR_BACKOFF_MS)
                return SyncOutcome("manifest_http_${bodyResp.code}")
            }
            val bytes = bodyResp.bytes
            if (bytes.size.toLong() != meta.size || sha256Hex(bytes) != meta.sha256.lowercase()) {
                AmphoraLog.w("runtime-channel: rejected remote p$protocol manifest (digest_mismatch)")
                writeNextCheckAt(channelDir, protocol, nowMs + ERROR_BACKOFF_MS)
                return SyncOutcome("rejected_digest_mismatch")
            }
            val manifest =
                AmphoraJson.decodeFromString(RemoteRuntimeManifest.serializer(), bytes.toString(Charsets.UTF_8))
            val invalid = validateManifest(manifest, protocol)
            if (invalid != null) {
                AmphoraLog.w("runtime-channel: rejected remote p$protocol manifest ($invalid)")
                writeNextCheckAt(channelDir, protocol, nowMs + ERROR_BACKOFF_MS)
                return SyncOutcome("rejected_$invalid")
            }

            channelDir.mkdirs()
            writeAtomically(File(channelDir, manifestName), bytes)
            writeTextAtomically(File(channelDir, metaName), metaText)
            writeNextCheckAt(channelDir, protocol, nowMs + SUCCESS_TTL_MS)
            AmphoraLog.i("runtime-channel: synced p$protocol ${manifest.id} (${manifest.runtime.name})")
            SyncOutcome("updated", manifest)
        }.getOrElse { err ->
            AmphoraLog.w("runtime-channel: sync failed", err)
            runCatching { writeNextCheckAt(channelDir, protocol, nowMs + ERROR_BACKOFF_MS) }
            SyncOutcome("error")
        }
    }

    private fun metaFileName(protocol: Int): String = "p$protocol.meta.json"

    private fun manifestFileName(protocol: Int): String = "p$protocol.json"

    private fun checkedFileName(protocol: Int): String = "p$protocol.checked"

    private fun purgeCached(channelDir: File, protocol: Int) {
        File(channelDir, metaFileName(protocol)).delete()
        File(channelDir, manifestFileName(protocol)).delete()
    }

    private fun readNextCheckAt(channelDir: File, protocol: Int): Long = runCatching {
        File(channelDir, checkedFileName(protocol)).takeIf { it.isFile }?.readText()?.trim()?.toLong() ?: 0L
    }.getOrDefault(0L)

    private fun writeNextCheckAt(channelDir: File, protocol: Int, nextMs: Long) {
        channelDir.mkdirs()
        writeTextAtomically(File(channelDir, checkedFileName(protocol)), nextMs.toString())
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

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun hexBytes(hex: String): ByteArray = ByteArray(hex.length / 2) { i ->
        hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }
}
