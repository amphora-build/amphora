package build.amphora.plugin.tck

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import build.amphora.plugin.IGameSourcePlugin
import build.amphora.plugin.PluginContract
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A plugin service as a host discovers it: component, UID and the `META_*` meta-data. */
public class PluginMetadata(
    public val service: ServiceInfo,
    public val apiVersion: Int?,
    public val pluginId: String?,
    public val displayName: String?,
    public val homepage: String?,
) {
    public val component: ComponentName get() = ComponentName(service.packageName, service.name)
    public val uid: Int get() = service.applicationInfo.uid
}

/** Host-side discovery (17 §3.1): `queryIntentServices(ACTION, GET_META_DATA)`. */
public object PluginDiscovery {
    /** Plugin services visible to [context], optionally only those of [packageName]. */
    public fun find(context: Context, packageName: String? = null): List<PluginMetadata> {
        val pm = context.packageManager
        val intent = Intent(PluginContract.ACTION_GAME_SOURCE_PLUGIN).setPackage(packageName)
        val found = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentServices(intent, PackageManager.GET_META_DATA)
        }
        return found.map { metadata(pm, it.serviceInfo) }
    }

    private fun metadata(pm: PackageManager, service: ServiceInfo): PluginMetadata {
        val meta = service.metaData ?: Bundle.EMPTY

        // android:value="…" arrives as a String (or Int for numbers), android:resource as a resource id.
        fun text(key: String): String? = meta.getString(key) ?: meta.getInt(key, 0).takeIf { it != 0 }?.let {
            runCatching { pm.getResourcesForApplication(service.applicationInfo).getString(it) }.getOrNull()
        }
        val api = meta.getInt(PluginContract.META_API_VERSION, -1).takeIf { it >= 0 }
            ?: meta.getString(PluginContract.META_API_VERSION)?.toIntOrNull()
        return PluginMetadata(
            service,
            api,
            meta.getString(PluginContract.META_PLUGIN_ID),
            text(PluginContract.META_DISPLAY_NAME),
            meta.getString(PluginContract.META_HOMEPAGE),
        )
    }
}

/** An explicit bind to a plugin service that notices when the plugin process dies. */
public class PluginConnection private constructor(private val context: Context, private val binder: IBinder) :
    Closeable {
    private var connection: ServiceConnection? = null

    @Volatile private var died = false

    private val recipient = IBinder.DeathRecipient { died = true }

    /** The plugin's interface. */
    public val plugin: IGameSourcePlugin = IGameSourcePlugin.Stub.asInterface(binder)

    /** False once the plugin process died or disconnected. */
    public val isAlive: Boolean get() = !died && binder.isBinderAlive

    override fun close() {
        runCatching { binder.unlinkToDeath(recipient, 0) }
        connection?.let(context::unbindService)
        connection = null
    }

    public companion object {
        /** Binds [component] with `BIND_AUTO_CREATE`; throws `IllegalStateException` after [timeoutMs]. */
        public fun bind(context: Context, component: ComponentName, timeoutMs: Long = 10_000): PluginConnection {
            val latch = CountDownLatch(1)
            var bound: PluginConnection? = null
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    bound = PluginConnection(context, service).also { it.connection = this }
                    service.linkToDeath(bound!!.recipient, 0)
                    latch.countDown()
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    bound?.died = true
                }
            }
            check(context.bindService(Intent().setComponent(component), connection, Context.BIND_AUTO_CREATE)) {
                "bindService($component) refused"
            }
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                context.unbindService(connection)
                throw IllegalStateException("$component did not connect within $timeoutMs ms")
            }
            return bound!!
        }
    }
}
