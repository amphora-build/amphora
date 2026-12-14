package build.amphora.sdk.internal.settings

import build.amphora.sdk.engine.GameFix
import build.amphora.sdk.engine.Recipe
import build.amphora.sdk.internal.AmphoraJson
import build.amphora.sdk.internal.AmphoraLog
import build.amphora.sdk.internal.engine.SignedChannelStore
import build.amphora.sdk.internal.io.readTextOrNull
import build.amphora.sdk.internal.io.writeTextAtomically
import build.amphora.sdk.internal.session.ShaderCacheSync
import build.amphora.sdk.settings.SettingsCatalog
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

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
    private const val BUNDLED_STAMP_FILE = "v1.bundled-stamp"
    private const val MAX_BUNDLE_BYTES = 1024 * 1024 // 1 MiB
    internal const val SUCCESS_TTL_MS: Long = SignedChannelStore.SUCCESS_TTL_MS
    internal const val ERROR_BACKOFF_MS: Long = SignedChannelStore.ERROR_BACKOFF_MS
    internal const val DISABLED_503_BACKOFF_MS: Long = SignedChannelStore.DISABLED_503_BACKOFF_MS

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

    internal data class SyncOutcome(val status: String, val fixes: List<GameFix>? = null)

    /** Canonical bytes signed by the publisher (`amphora-fixes-v1\n{format}\n{sha256_lower}\n{size}\n{updatedAt}`). */
    internal fun signedPayload(format: Int, sha256: String, size: Long, updatedAt: String): ByteArray =
        listOf(SIGNATURE_DOMAIN, format.toString(), sha256.lowercase(), size.toString(), updatedAt)
            .joinToString("\n")
            .toByteArray(Charsets.UTF_8)

    /** Returns `null` when [meta] carries a valid signature by a trusted key, else the rejection reason. */
    internal fun verifyMeta(meta: RemoteFixMeta, trustedPublicKeys: Map<String, ByteArray>): String? {
        if (meta.format != BUNDLE_FORMAT) return "unsupported_format"
        if (!SignedChannelStore.SHA256_REGEX.matches(meta.sha256.lowercase())) return "malformed_sha256"
        if (meta.size !in 2L..MAX_BUNDLE_BYTES.toLong()) return "invalid_size"
        val payload = signedPayload(meta.format, meta.sha256, meta.size, meta.updatedAt)
        return SignedChannelStore.verifyEd25519(meta.signature, meta.keyId, payload, trustedPublicKeys)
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
        val cleaned = GameFixActions.sanitizeActions(fix).copy(values = validValues)
        if (cleaned.values.isEmpty() && !cleaned.hasActions) return@mapNotNull null
        cleaned
    }

    private val channelSpec =
        SignedChannelStore.ChannelSpec<RemoteFixMeta, List<GameFix>>(
            logTag = "fixes-sync",
            remotePrefix = "v1/fixes",
            metaFileName = META_FILE,
            bodyFileName = BUNDLE_FILE,
            checkedFileName = CHECKED_FILE,
            bodyErrorPrefix = "bundle",
            maxBodyBytes = MAX_BUNDLE_BYTES,
            decodeMeta = { AmphoraJson.decodeFromString(RemoteFixMeta.serializer(), it) },
            verifyMeta = ::verifyMeta,
            metaSha256 = { it.sha256 },
            metaSize = { it.size },
            parseAndValidateBody = { bytes ->
                val bundle =
                    AmphoraJson.decodeFromString(RemoteFixBundle.serializer(), bytes.toString(Charsets.UTF_8))
                if (bundle.format != BUNDLE_FORMAT) {
                    null to "format"
                } else {
                    sanitizeFixes(bundle.fixes) to null
                }
            },
            logUpdated = { meta, fixes -> "updated ${fixes.size} per-game fix(es) (${meta.updatedAt})" },
        )

    /** Deterministic fingerprint of the APK's bundled per-game fixes layer (recipe id + seq + fixes digest). */
    internal fun bundledStamp(recipe: Recipe): String {
        val bytes =
            AmphoraJson.encodeToString(ListSerializer(GameFix.serializer()), recipe.fixes)
                .toByteArray(Charsets.UTF_8)
        return "${recipe.id}:${recipe.channelSeq}:${SignedChannelStore.sha256Hex(bytes)}"
    }

    /**
     * Loads previously synced fixes from [fixesDir] only if both the stored Ed25519 signature and
     * raw SHA-256 still verify, and (when [bundledStamp] is supplied) the cached bundle was synced
     * for the same bundled APK fixes layer so an APK upgrade is never downgraded by a stale cache.
     */
    fun loadCached(
        fixesDir: File,
        trustedPublicKeys: Map<String, ByteArray> = ShaderCacheSync.TRUSTED_PUBLIC_KEYS,
        bundledStamp: String? = null,
    ): List<GameFix> {
        if (bundledStamp != null) {
            val stampFile = File(fixesDir, BUNDLED_STAMP_FILE)
            val metaFile = File(fixesDir, META_FILE)
            val bodyFile = File(fixesDir, BUNDLE_FILE)
            if (metaFile.isFile || bodyFile.isFile) {
                val stored = stampFile.readTextOrNull()?.trim()
                if (stored != bundledStamp) {
                    AmphoraLog.i("fixes-sync: bundled fixes changed; purging stale cached OTA fixes")
                    metaFile.delete()
                    bodyFile.delete()
                    File(fixesDir, CHECKED_FILE).delete()
                    stampFile.delete()
                    return emptyList()
                }
            }
        }
        return SignedChannelStore.loadCached(fixesDir, channelSpec, trustedPublicKeys).orEmpty()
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
        bundledStamp: String? = null,
    ): SyncOutcome {
        val (status, fixes) = SignedChannelStore.sync(baseUrl, fixesDir, channelSpec, nowMs, trustedPublicKeys)
        if (bundledStamp != null && (status == "updated" || status == "up_to_date")) {
            runCatching {
                fixesDir.mkdirs()
                writeTextAtomically(File(fixesDir, BUNDLED_STAMP_FILE), bundledStamp)
            }
        }
        return SyncOutcome(status, fixes)
    }
}
