package build.amphora.plugin.host.internal

import android.app.PendingIntent
import build.amphora.plugin.PluginContract
import build.amphora.plugin.PluginInfo
import build.amphora.plugin.host.DiscoveredPlugin
import build.amphora.plugin.host.TrustStatus
import java.security.MessageDigest

/** Trust decisions (17 §3.1, §5.3), free of Android so they are unit-tested directly. */
internal object PluginTrust {
    /** The host speaks protocol major N and N-1 (17 §3.2 rule 5). */
    val SUPPORTED_API: IntRange = maxOf(1, PluginContract.API_VERSION - 1)..PluginContract.API_VERSION

    class Evaluation(val plugins: List<DiscoveredPlugin>, val registry: List<RegistryEntry>)

    /**
     * Classifies every [found] service against the [registry]:
     * - one APK may declare multiple plugin services with distinct `plugin_id`s, enabled independently;
     * - services sharing a `plugin_id` (across APKs or within one APK) conflict; an enabled one keeps
     *   it, otherwise all of them conflict;
     * - an enabled service whose package certificate fails [hasCert] is auto-disabled: its entry is
     *   marked `signatureChanged` in the returned registry and it reports [TrustStatus.SignatureChanged].
     */
    fun evaluate(
        found: List<PluginPackage>,
        registry: List<RegistryEntry>,
        hasCert: (String, ByteArray) -> Boolean,
    ): Evaluation {
        val mutableEntries = registry.toMutableList()
        val foundIdsByPackage =
            found.groupBy { it.packageName }.mapValues { (_, list) -> list.mapNotNull { it.pluginId }.toSet() }

        fun findEntryIndex(pkg: PluginPackage): Int {
            // 1. Exact (packageName, pluginId) match.
            val id = pkg.pluginId
            if (!id.isNullOrBlank()) {
                val exact = mutableEntries.indexOfFirst { it.packageName == pkg.packageName && it.pluginId == id }
                if (exact >= 0) return exact
            }
            // 2. Same bound service renamed its plugin_id.
            val byService =
                mutableEntries.indexOfFirst { it.packageName == pkg.packageName && it.serviceName == pkg.serviceName }
            if (byService >= 0) return byService
            // 3. Legacy entry without serviceName whose plugin_id disappeared from this package (renamed).
            val declaredIds = foundIdsByPackage[pkg.packageName].orEmpty()
            return mutableEntries.indexOfFirst {
                it.packageName == pkg.packageName && it.serviceName == null && it.pluginId !in declaredIds
            }
        }

        val claimants = found.filter { problem(it) == null }.groupBy { it.pluginId!! }
        // A shared plugin_id goes to the enabled claimant; with none enabled nobody gets it, so an
        // impostor cannot win by its package name or install order.
        val owners = claimants.mapValues { (id, packages) ->
            packages.firstOrNull { pkg ->
                val idx = findEntryIndex(pkg)
                idx >= 0 && mutableEntries[idx].let { e -> e.pluginId == id && !e.signatureChanged }
            }
        }
        val sortedFound = found.sortedWith(
            compareBy<PluginPackage>({ it.packageName }, { it.pluginId.orEmpty() }, { it.serviceName }),
        )
        val plugins =
            sortedFound.map { pkg ->
                val entryIdx = findEntryIndex(pkg)
                val entry = if (entryIdx >= 0) mutableEntries[entryIdx] else null
                val rivals = pkg.pluginId?.let(claimants::get).orEmpty().filter { it !== pkg }
                val owner = pkg.pluginId?.let(owners::get)
                val trust =
                    problem(pkg) ?: when {
                        rivals.isNotEmpty() && owner !== pkg ->
                            TrustStatus.Conflict((owner ?: rivals.minBy { it.packageName }).packageName)
                        entry == null -> TrustStatus.Available
                        entry.pluginId != pkg.pluginId ->
                            TrustStatus.Invalid("plugin_id changed from ${entry.pluginId} to ${pkg.pluginId}")
                        entry.signatureChanged -> TrustStatus.SignatureChanged
                        !hasCert(pkg.packageName, hexToBytes(entry.certSha256)) -> {
                            mutableEntries[entryIdx] = entry.copy(signatureChanged = true)
                            TrustStatus.SignatureChanged
                        }
                        else -> TrustStatus.Enabled
                    }
                DiscoveredPlugin(
                    packageName = pkg.packageName,
                    serviceName = pkg.serviceName,
                    pluginId = pkg.pluginId.orEmpty(),
                    displayName = pkg.displayName?.takeIf { it.isNotBlank() } ?: pkg.pluginId ?: pkg.packageName,
                    homepage = pkg.homepage,
                    apiVersion = pkg.apiVersion,
                    uid = pkg.uid,
                    certSha256 = pkg.certSha256,
                    pinnedCertSha256 = entry?.certSha256,
                    trust = trust,
                )
            }
        return Evaluation(plugins, mutableEntries)
    }

    private fun problem(pkg: PluginPackage): TrustStatus? = when {
        pkg.pluginId.isNullOrBlank() -> TrustStatus.Invalid("missing ${PluginContract.META_PLUGIN_ID} meta-data")
        pkg.apiVersion !in SUPPORTED_API -> TrustStatus.Unsupported(pkg.apiVersion)
        !pkg.exported -> TrustStatus.Invalid("service ${pkg.serviceName} is not exported")
        else -> null
    }

    /**
     * Keeps [info]'s `setupIntent` only when the plugin itself created it ([creatorUid] == [pluginUid]);
     * otherwise strips it so the host never launches another app's activity for the plugin.
     * Returns whether the intent (if any) was accepted.
     */
    fun verifySetupIntent(info: PluginInfo, pluginUid: Int, creatorUid: (PendingIntent) -> Int): Boolean {
        val intent = info.setupIntent ?: return true
        if (creatorUid(intent) == pluginUid) return true
        info.setupIntent = null
        return false
    }

    /** [hex] as 64 lowercase hex digits; `:` separators and whitespace are ignored. */
    fun normalizeCert(hex: String): String {
        val clean = hex.filterNot { it == ':' || it.isWhitespace() }.lowercase()
        require(clean.length == 64 && clean.all { it in '0'..'9' || it in 'a'..'f' }) {
            "Not a SHA-256 certificate digest: $hex"
        }
        return clean
    }

    fun hexToBytes(hex: String): ByteArray = ByteArray(hex.length / 2) {
        hex.substring(it * 2, it * 2 + 2).toInt(16).toByte()
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/**
 * A directory name for an untrusted id: kept as is when it is plain ASCII `[A-Za-z0-9._-]` not
 * starting with `.`; otherwise sanitized and suffixed with a hash so distinct ids never collide.
 */
internal fun safeDirName(id: String): String {
    val clean =
        id.map { if ((it in 'a'..'z') || (it in 'A'..'Z') || (it in '0'..'9') || it in "._-") it else '_' }
            .joinToString("").trimStart('.')
    if (clean == id && clean.isNotEmpty() && clean.length <= 64) return clean
    return "${clean.ifEmpty { "id" }.take(48)}-${PluginTrust.sha256Hex(id.encodeToByteArray()).take(12)}"
}
