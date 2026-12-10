package build.amphora.sdk.internal.engine

import build.amphora.sdk.engine.AddonArtifact
import build.amphora.sdk.engine.Component
import build.amphora.sdk.engine.Recipe
import build.amphora.sdk.engine.RuntimeArtifact
import build.amphora.sdk.internal.AmphoraJson
import build.amphora.sdk.internal.session.ShaderCacheSync
import java.io.File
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
    private const val MAX_MANIFEST_BYTES = 256 * 1024
    internal const val SUCCESS_TTL_MS: Long = SignedChannelStore.SUCCESS_TTL_MS
    internal const val ERROR_BACKOFF_MS: Long = SignedChannelStore.ERROR_BACKOFF_MS
    internal const val DISABLED_503_BACKOFF_MS: Long = SignedChannelStore.DISABLED_503_BACKOFF_MS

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
        if (!SignedChannelStore.SHA256_REGEX.matches(meta.sha256.lowercase())) return "malformed_sha256"
        if (meta.size !in 2L..MAX_MANIFEST_BYTES.toLong()) return "invalid_size"
        val payload = signedPayload(meta.protocol, meta.format, meta.sha256, meta.size, meta.updatedAt)
        return SignedChannelStore.verifyEd25519(meta.signature, meta.keyId, payload, trustedPublicKeys)
    }

    internal fun validateManifest(manifest: RemoteRuntimeManifest, expectedProtocol: Int = PROTOCOL_VERSION): String? {
        if (manifest.format != MANIFEST_FORMAT) return "unsupported_format"
        if (manifest.protocol != expectedProtocol) return "protocol_mismatch"
        if (manifest.id.isBlank()) return "blank_id"
        if (Component.Wine !in manifest.components) return "missing_wine_component"
        val rt = manifest.runtime
        if (!rt.url.startsWith("https://") || !rt.url.endsWith("/${rt.archiveName}")) return "invalid_runtime_url"
        if (!SignedChannelStore.SHA256_REGEX.matches(rt.sha256.lowercase())) return "invalid_runtime_sha256"
        if (rt.size <= 0L || rt.files <= 0 || rt.bytes <= 0L) return "invalid_runtime_totals"
        manifest.mono?.let { mono ->
            if (!mono.url.startsWith("https://")) return "invalid_mono_url"
            if (!SignedChannelStore.SHA256_REGEX.matches(mono.sha256.lowercase())) return "invalid_mono_sha256"
            if (mono.size <= 0L || mono.files <= 0 || mono.bytes <= 0L) return "invalid_mono_totals"
        }
        return null
    }

    private fun channelSpec(protocol: Int) = SignedChannelStore.ChannelSpec<RemoteRuntimeMeta, RemoteRuntimeManifest>(
        logTag = "runtime-channel",
        remotePrefix = "v1/runtime",
        metaFileName = "p$protocol.meta.json",
        bodyFileName = "p$protocol.json",
        checkedFileName = "p$protocol.checked",
        bodyErrorPrefix = "manifest",
        maxBodyBytes = MAX_MANIFEST_BYTES,
        decodeMeta = { AmphoraJson.decodeFromString(RemoteRuntimeMeta.serializer(), it) },
        verifyMeta = { meta, keys -> verifyMeta(meta, protocol, keys) },
        metaSha256 = { it.sha256 },
        metaSize = { it.size },
        parseAndValidateBody = { bytes ->
            val manifest =
                AmphoraJson.decodeFromString(RemoteRuntimeManifest.serializer(), bytes.toString(Charsets.UTF_8))
            val invalid = validateManifest(manifest, protocol)
            if (invalid != null) null to invalid else manifest to null
        },
        logUpdated = { _, manifest -> "synced p$protocol ${manifest.id} (${manifest.runtime.name})" },
    )

    /** Loads a previously synced manifest from [channelDir] only if its signature and digest still verify. */
    fun loadCached(
        channelDir: File,
        protocol: Int = PROTOCOL_VERSION,
        trustedPublicKeys: Map<String, ByteArray> = ShaderCacheSync.TRUSTED_PUBLIC_KEYS,
    ): RemoteRuntimeManifest? = SignedChannelStore.loadCached(channelDir, channelSpec(protocol), trustedPublicKeys)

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
        val (status, manifest) =
            SignedChannelStore.sync(baseUrl, channelDir, channelSpec(protocol), nowMs, trustedPublicKeys)
        return SyncOutcome(status, manifest)
    }
}
