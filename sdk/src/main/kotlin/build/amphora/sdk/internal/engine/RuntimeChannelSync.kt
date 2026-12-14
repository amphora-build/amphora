package build.amphora.sdk.internal.engine

import build.amphora.sdk.engine.AddonArtifact
import build.amphora.sdk.engine.Component
import build.amphora.sdk.engine.Recipe
import build.amphora.sdk.engine.RuntimeArtifact
import build.amphora.sdk.internal.AmphoraJson
import build.amphora.sdk.internal.AmphoraLog
import build.amphora.sdk.internal.io.writeTextAtomically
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
        val channelSeq: Int = 0,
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
            channelSeq = channelSeq,
            runtime = runtime,
            components = components,
            mono = mono,
        )

        /** True only when this manifest is strictly newer than [current] and changes the runtime or recipe id. */
        fun isNewerThan(current: Recipe): Boolean {
            if (runtime.name == current.runtime.name && id == current.id) return false
            return isNewer(channelSeq, id, current.channelSeq, current.id)
        }
    }

    private val RECIPE_ID_REGEX = Regex("""^(\d{4})\.(\d{2})-m(\d+)\.(\d+)$""")

    /**
     * Strict monotonic ordering to prevent stale remote manifests from downgrading a newer APK.
     * Uses explicit positive [candidateSeq] vs [currentSeq] when both are present, falling back to
     * structured `YYYY.MM-m<major>.<minor>` recipe ids; fails safe (`false`) on unparseable ids.
     */
    internal fun isNewer(candidateSeq: Int, candidateId: String, currentSeq: Int, currentId: String): Boolean {
        if (candidateSeq > 0 && currentSeq > 0) return candidateSeq > currentSeq
        val cand = parseRecipeVersion(candidateId) ?: return false
        val curr = parseRecipeVersion(currentId) ?: return false
        for (i in cand.indices) {
            if (cand[i] != curr[i]) return cand[i] > curr[i]
        }
        return false
    }

    private fun parseRecipeVersion(id: String): IntArray? {
        val m = RECIPE_ID_REGEX.matchEntire(id.trim()) ?: return null
        return intArrayOf(
            m.groupValues[1].toIntOrNull() ?: return null,
            m.groupValues[2].toIntOrNull() ?: return null,
            m.groupValues[3].toIntOrNull() ?: return null,
            m.groupValues[4].toIntOrNull() ?: return null,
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

    private fun channelSpec(protocol: Int, active: Boolean = false) =
        SignedChannelStore.ChannelSpec<RemoteRuntimeMeta, RemoteRuntimeManifest>(
            logTag = if (active) "runtime-channel-active" else "runtime-channel",
            remotePrefix = "v1/runtime",
            metaFileName = if (active) "p$protocol.active.meta.json" else "p$protocol.meta.json",
            bodyFileName = if (active) "p$protocol.active.json" else "p$protocol.json",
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

    @Serializable
    private data class ActiveEnvelope(val format: Int = 1, val metaJson: String, val bodyJson: String)

    /**
     * Loads the user-accepted active channel override (`p<protocol>.active.json` single-file
     * atomic envelope, with backward-compatible fallback to legacy two-file `p<protocol>.active.{meta.json,json}`),
     * re-verifying its Ed25519 signature and SHA-256 digest on every read.
     */
    fun loadActive(
        channelDir: File,
        protocol: Int = PROTOCOL_VERSION,
        trustedPublicKeys: Map<String, ByteArray> = ShaderCacheSync.TRUSTED_PUBLIC_KEYS,
    ): RemoteRuntimeManifest? {
        val activeSpec = channelSpec(protocol, active = true)
        val activeFile = File(channelDir, activeSpec.bodyFileName)
        val legacyMetaFile = File(channelDir, activeSpec.metaFileName)
        if (!activeFile.isFile) return null
        if (legacyMetaFile.isFile) {
            return SignedChannelStore.loadCached(channelDir, activeSpec, trustedPublicKeys)
        }
        return runCatching {
            val raw = activeFile.readText()
            val envelope = AmphoraJson.decodeFromString(ActiveEnvelope.serializer(), raw)
            val meta = AmphoraJson.decodeFromString(RemoteRuntimeMeta.serializer(), envelope.metaJson)
            val reject = verifyMeta(meta, protocol, trustedPublicKeys)
            if (reject != null) {
                AmphoraLog.w("runtime-channel-active: purging active envelope ($reject)")
                clearActive(channelDir, protocol)
                return null
            }
            val bodyBytes = envelope.bodyJson.toByteArray(Charsets.UTF_8)
            if (bodyBytes.size.toLong() != meta.size ||
                SignedChannelStore.sha256Hex(bodyBytes) != meta.sha256.lowercase()
            ) {
                AmphoraLog.w("runtime-channel-active: purging active envelope (digest_mismatch)")
                clearActive(channelDir, protocol)
                return null
            }
            val manifest = AmphoraJson.decodeFromString(RemoteRuntimeManifest.serializer(), envelope.bodyJson)
            val invalid = validateManifest(manifest, protocol)
            if (invalid != null) {
                AmphoraLog.w("runtime-channel-active: purging active envelope ($invalid)")
                clearActive(channelDir, protocol)
                return null
            }
            manifest
        }.getOrElse { err ->
            AmphoraLog.w("runtime-channel-active: failed to load active envelope; purging", err)
            clearActive(channelDir, protocol)
            null
        }
    }

    /**
     * Re-verifies the cached synced manifest in [channelDir] and promotes it to the active
     * override via a single atomic file rename (`p<protocol>.active.json` holding both verified
     * `metaJson` and `bodyJson`), eliminating two-file tear states on mid-commit crash.
     */
    fun commitCachedAsActive(
        channelDir: File,
        protocol: Int = PROTOCOL_VERSION,
        trustedPublicKeys: Map<String, ByteArray> = ShaderCacheSync.TRUSTED_PUBLIC_KEYS,
    ): RemoteRuntimeManifest? {
        loadCached(channelDir, protocol, trustedPublicKeys) ?: return null
        val cachedSpec = channelSpec(protocol, active = false)
        val activeSpec = channelSpec(protocol, active = true)
        val bodyText = File(channelDir, cachedSpec.bodyFileName).readText()
        val metaText = File(channelDir, cachedSpec.metaFileName).readText()
        val envelope =
            AmphoraJson.encodeToString(
                ActiveEnvelope.serializer(),
                ActiveEnvelope(metaJson = metaText, bodyJson = bodyText),
            )
        channelDir.mkdirs()
        writeTextAtomically(File(channelDir, activeSpec.bodyFileName), envelope)
        runCatching { File(channelDir, activeSpec.metaFileName).delete() }
        return loadActive(channelDir, protocol, trustedPublicKeys)
    }

    /** Removes any persisted active channel override so the SDK reverts to its bundled recipe. */
    fun clearActive(channelDir: File, protocol: Int = PROTOCOL_VERSION) {
        val activeSpec = channelSpec(protocol, active = true)
        runCatching { File(channelDir, activeSpec.metaFileName).delete() }
        runCatching { File(channelDir, activeSpec.bodyFileName).delete() }
    }

    /**
     * Resolves the startup recipe by checking `p<protocol>.active.{json,meta.json}` against [bundled].
     * Automatically clears the active override when the bundled APK has caught up or overtaken it.
     */
    fun resolveStartupRecipe(
        bundled: Recipe,
        channelDir: File,
        protocol: Int = PROTOCOL_VERSION,
        trustedPublicKeys: Map<String, ByteArray> = ShaderCacheSync.TRUSTED_PUBLIC_KEYS,
    ): Pair<Recipe, Boolean> {
        val active = loadActive(channelDir, protocol, trustedPublicKeys) ?: return bundled to false
        if (!active.isNewerThan(bundled)) {
            AmphoraLog.i(
                "runtime-channel: bundled ${bundled.id} caught up with active ${active.id}; clearing override",
            )
            clearActive(channelDir, protocol)
            return bundled to false
        }
        return active.toRecipe(bundled) to true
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
        force: Boolean = false,
    ): SyncOutcome {
        val (status, manifest) =
            SignedChannelStore.sync(baseUrl, channelDir, channelSpec(protocol), nowMs, trustedPublicKeys, force)
        return SyncOutcome(status, manifest)
    }
}
