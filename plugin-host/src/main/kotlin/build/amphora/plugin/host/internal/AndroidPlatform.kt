package build.amphora.plugin.host.internal

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.RemoteException
import android.os.storage.StorageManager
import android.util.Log
import build.amphora.plugin.IGameSourcePlugin
import build.amphora.plugin.PluginContract
import build.amphora.sdk.library.AddResult
import build.amphora.sdk.library.GameLibrary
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** [PluginPackages] on the real package manager. */
internal class AndroidPluginPackages(context: Context) : PluginPackages {
    private val pm: PackageManager = context.packageManager

    override fun query(): List<PluginPackage> {
        val intent = Intent(PluginContract.ACTION_GAME_SOURCE_PLUGIN)
        val flags = PackageManager.MATCH_ALL or PackageManager.GET_META_DATA
        val resolved: List<ResolveInfo> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(intent, flags)
            }
        return resolved.mapNotNull { it.serviceInfo }.map(::describe)
    }

    override fun hasSigningCertificate(packageName: String, sha256: ByteArray): Boolean = try {
        pm.hasSigningCertificate(packageName, sha256, PackageManager.CERT_INPUT_SHA256)
    } catch (e: RuntimeException) {
        Log.w(TAG, "certificate check of $packageName failed", e)
        false
    }

    private fun describe(service: ServiceInfo): PluginPackage {
        val meta: Bundle? = service.metaData
        return PluginPackage(
            packageName = service.packageName,
            serviceName = service.name,
            uid = service.applicationInfo.uid,
            exported = service.exported,
            apiVersion = meta?.getInt(PluginContract.META_API_VERSION, 0) ?: 0,
            pluginId = meta?.getString(PluginContract.META_PLUGIN_ID),
            displayName = displayName(service, meta),
            homepage = meta?.getString(PluginContract.META_HOMEPAGE),
            certSha256 = signers(service.packageName),
        )
    }

    /** `display_name` is a literal (`android:value`) or a string resource (`android:resource`). */
    private fun displayName(service: ServiceInfo, meta: Bundle?): String? {
        meta?.getString(PluginContract.META_DISPLAY_NAME)?.let { return it }
        val res = meta?.getInt(PluginContract.META_DISPLAY_NAME, 0) ?: 0
        if (res != 0) {
            try {
                return pm.getResourcesForApplication(service.applicationInfo).getString(res)
            } catch (e: PackageManager.NameNotFoundException) {
                Log.w(TAG, "display_name of ${service.packageName} is unreadable", e)
            } catch (e: android.content.res.Resources.NotFoundException) {
                Log.w(TAG, "display_name of ${service.packageName} is unreadable", e)
            }
        }
        return service.loadLabel(pm).toString()
    }

    private fun signers(packageName: String): List<String> {
        val info: PackageInfo =
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(
                        packageName,
                        PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                }
            } catch (_: PackageManager.NameNotFoundException) {
                return emptyList()
            }
        return info.signingInfo?.apkContentsSigners.orEmpty().map { PluginTrust.sha256Hex(it.toByteArray()) }
    }
}

/** [PluginConnector] on `bindService`, watching the binder with a `DeathRecipient`. */
internal class AndroidPluginConnector(private val context: Context) : PluginConnector {
    override suspend fun bind(packageName: String, serviceName: String, onDied: () -> Unit): PluginConnection? =
        withTimeoutOrNull(BIND_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val died = AtomicBoolean(false)
                val reportDeath = { if (died.compareAndSet(false, true)) onDied() }
                val connection =
                    object : ServiceConnection {
                        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                            // A restart after a death is ignored: the host unbinds dead connections and rebinds.
                            if (!cont.isActive) return
                            val recipient = IBinder.DeathRecipient { reportDeath() }
                            try {
                                binder.linkToDeath(recipient, 0)
                            } catch (_: RemoteException) {
                                reportDeath()
                            }
                            val plugin = IGameSourcePlugin.Stub.asInterface(binder)
                            cont.resume(
                                PluginConnection(plugin) {
                                    runCatching { binder.unlinkToDeath(recipient, 0) }
                                    runCatching { context.unbindService(this) }
                                },
                            )
                        }

                        override fun onServiceDisconnected(name: ComponentName) = reportDeath()

                        override fun onBindingDied(name: ComponentName) {
                            if (cont.isActive) {
                                runCatching { context.unbindService(this) }
                                cont.resume(null)
                            } else {
                                reportDeath()
                            }
                        }

                        override fun onNullBinding(name: ComponentName) {
                            runCatching { context.unbindService(this) }
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                val intent = Intent(PluginContract.ACTION_GAME_SOURCE_PLUGIN).setComponent(
                    ComponentName(packageName, serviceName),
                )
                val bound =
                    try {
                        context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
                    } catch (e: SecurityException) {
                        Log.w(TAG, "cannot bind $packageName/$serviceName", e)
                        false
                    }
                if (!bound) {
                    runCatching { context.unbindService(connection) }
                    cont.resume(null)
                }
                cont.invokeOnCancellation { runCatching { context.unbindService(connection) } }
            }
        }

    private companion object {
        const val BIND_TIMEOUT_MS = 10_000L
    }
}

/** [LibraryPort] on the SDK's public `GameLibrary`. */
internal class SdkLibraryPort(private val library: GameLibrary) : LibraryPort {
    override suspend fun add(exe: File, rootDir: File, detectedAppId: Long?): AddResult =
        library.add(exe = exe, rootDir = rootDir, detectedAppId = detectedAppId)

    override suspend fun remove(id: String): String? = library.remove(id)

    override suspend fun refresh(id: String): String? = library.refresh(id)

    override suspend fun rename(id: String, title: String): String? = library.rename(id, title)

    override fun title(id: String): String? = library.find(id)?.title
}

/** `StorageManager.getAllocatableBytes` for the volume holding a directory, else its usable space. */
internal fun storageAllocatable(context: Context): (File) -> Long {
    val storage = context.getSystemService(StorageManager::class.java)
    return { dir ->
        try {
            storage.getAllocatableBytes(storage.getUuidForPath(dir))
        } catch (_: IOException) {
            dir.usableSpace
        }
    }
}
