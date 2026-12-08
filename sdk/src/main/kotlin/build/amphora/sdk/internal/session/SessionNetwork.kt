package build.amphora.sdk.internal.session

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import build.amphora.sdk.internal.AmphoraLog
import build.amphora.sdk.internal.io.writeTextAtomically
import java.io.File

/**
 * Publishes Android's active network DNS configuration (`LinkProperties`) to
 * `<prefix>/.amphora/resolv.conf` so Wine's Android `dnsapi.so` resolves DNS
 * and reports live servers without linking or `dlopen`ing `libandroid.so`.
 *
 * Writes a launch-time snapshot before Wine starts and keeps it updated via
 * [ConnectivityManager.registerDefaultNetworkCallback] when Wi-Fi, cellular,
 * or VPN links change mid-session.
 */
internal class SessionNetwork(
    private val context: Context,
    private val resolvFile: File,
    private val log: (String) -> Unit,
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val writeLock = Any()
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var lastStateKey: String? = null

    fun start() {
        val cm = connectivity ?: return
        val active = runCatching { cm.activeNetwork }.getOrNull()
        writeFrom(
            props = runCatching { cm.getLinkProperties(active) }.getOrNull(),
            caps = runCatching { cm.getNetworkCapabilities(active) }.getOrNull(),
        )
        val cb =
            object : ConnectivityManager.NetworkCallback() {
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    writeFrom(
                        props = linkProperties,
                        caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull(),
                    )
                }

                override fun onAvailable(network: Network) {
                    writeFrom(
                        props = runCatching { cm.getLinkProperties(network) }.getOrNull(),
                        caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull(),
                    )
                }

                override fun onLost(network: Network) {
                    val current = runCatching { cm.activeNetwork }.getOrNull()
                    writeFrom(
                        props = runCatching { cm.getLinkProperties(current) }.getOrNull(),
                        caps = runCatching { cm.getNetworkCapabilities(current) }.getOrNull(),
                    )
                }
            }
        runCatching {
            cm.registerDefaultNetworkCallback(cb)
            callback = cb
        }.onFailure { e ->
            AmphoraLog.w("failed to register network callback", e)
            log("warn: network callback unavailable: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun stop() {
        val cb = callback ?: return
        callback = null
        runCatching { connectivity?.unregisterNetworkCallback(cb) }
            .onFailure { AmphoraLog.w("failed to unregister network callback", it) }
    }

    private fun writeFrom(props: LinkProperties?, caps: NetworkCapabilities?) {
        synchronized(writeLock) {
            val servers = props?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty()
            val content = formatResolvConf(servers, props?.domains, props?.interfaceName)
            val privateDns = props?.isPrivateDnsActive == true
            val privateDnsHost = props?.privateDnsServerName?.takeIf { it.isNotBlank() }
            val vpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            val stateKey = "$content|vpn=$vpn|pdns=$privateDns:${privateDnsHost.orEmpty()}"
            if (stateKey == lastStateKey) return
            runCatching {
                writeTextAtomically(resolvFile, content)
                lastStateKey = stateKey
                val written = content.lineSequence().count { it.startsWith("nameserver ") }
                val suffix = if (servers.size > written) " (capped from ${servers.size})" else ""
                val flags = buildString {
                    if (vpn) append(" vpn")
                    if (privateDns) append(" privateDns=").append(privateDnsHost ?: "auto")
                }
                log("dns updated: $written server(s)$suffix$flags")
            }.onFailure { e ->
                AmphoraLog.w("failed to write ${resolvFile.path}", e)
            }
        }
    }

    companion object {
        private const val RESOLV_REL_PATH = ".amphora/resolv.conf"

        // Cap to 3 nameservers (matching glibc MAXNS=3): the upstream Wine iphlpapi
        // dns_info_alloc() 3-slot overflow was fixed in proton-wine 5bd1d72eabce (m3.23);
        // keeping the cap bounds worst-case sequential UDP/TCP timeout chains in dnsapi.so.
        private const val MAX_SERVERS = 3
        private const val MAX_SEARCH_DOMAINS = 6

        fun resolvFile(prefixDir: File): File = File(prefixDir, RESOLV_REL_PATH)

        /** Writes an initial snapshot before `:wine` starts (safe when [context] is null in JVM tests). */
        fun writeSnapshot(context: Context?, resolvFile: File) {
            val cm = context?.getSystemService(ConnectivityManager::class.java) ?: return
            val props = runCatching { cm.getLinkProperties(cm.activeNetwork) }.getOrNull()
            val servers = props?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty()
            runCatching {
                writeTextAtomically(resolvFile, formatResolvConf(servers, props?.domains, props?.interfaceName))
            }
                .onFailure { AmphoraLog.w("failed to write initial ${resolvFile.path}", it) }
        }

        internal fun formatResolvConf(
            dnsServers: List<String>,
            domains: String?,
            interfaceName: String? = null,
        ): String = buildString {
            appendLine("# Generated by Amphora from Android LinkProperties")
            val validIface = interfaceName?.trim()?.takeIf(::isValidInterfaceName)
            val seen = LinkedHashSet<String>()
            for (raw in dnsServers) {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) continue
                val base = trimmed.substringBefore('%').trim()
                if (base.isEmpty() || base.any(Char::isWhitespace)) continue
                val entry =
                    if (isLinkLocalIpv6(base)) {
                        val rawScope = trimmed.substringAfter('%', "").trim()
                        val scopeIface = rawScope.takeIf(::isValidInterfaceName) ?: validIface ?: continue
                        "$base%$scopeIface"
                    } else {
                        base
                    }
                if (seen.add(entry)) {
                    append("nameserver ").appendLine(entry)
                    if (seen.size >= MAX_SERVERS) break
                }
            }
            val search =
                domains
                    .orEmpty()
                    .split(',', ' ', '\t', '\r', '\n')
                    .map { it.trim().trimEnd('.') }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .take(MAX_SEARCH_DOMAINS)
            if (search.isNotEmpty()) {
                append("search ").appendLine(search.joinToString(" "))
            }
        }

        private fun isValidInterfaceName(name: String): Boolean =
            name.isNotEmpty() && name.none(Char::isWhitespace) && !name.all(Char::isDigit)

        /** Matches IPv6 link-local addresses (`fe80::/10`, first hextet `fe80`..`febf`). */
        private fun isLinkLocalIpv6(ip: String): Boolean {
            if (ip.length < 4 || !ip.contains(':')) return false
            val first = ip.substringBefore(':')
            if (first.length != 4) return false
            val value = first.toIntOrNull(16) ?: return false
            return (value and 0xffc0) == 0xfe80
        }
    }
}
