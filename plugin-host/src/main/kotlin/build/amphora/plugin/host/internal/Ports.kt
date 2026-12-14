package build.amphora.plugin.host.internal

import android.app.PendingIntent
import android.os.ParcelFileDescriptor
import build.amphora.plugin.IGameSourcePlugin
import build.amphora.sdk.library.AddResult
import java.io.File
import java.util.Locale

/** A resolved plugin service as the package manager describes it. */
internal data class PluginPackage(
    val packageName: String,
    val serviceName: String,
    val uid: Int,
    val exported: Boolean,
    val apiVersion: Int,
    val pluginId: String?,
    val displayName: String?,
    val homepage: String?,
    /** Lowercase hex SHA-256 of each current signing certificate. */
    val certSha256: List<String>,
)

/** Package-manager queries, behind a seam so trust decisions run in JVM tests. */
internal interface PluginPackages {
    /** Every service exposing `ACTION_GAME_SOURCE_PLUGIN`. */
    fun query(): List<PluginPackage>

    /** `PackageManager.hasSigningCertificate(packageName, sha256, CERT_INPUT_SHA256)`. */
    fun hasSigningCertificate(packageName: String, sha256: ByteArray): Boolean
}

/** A bound plugin service. */
internal class PluginConnection(val plugin: IGameSourcePlugin, private val onUnbind: () -> Unit) {
    fun unbind() {
        onUnbind()
    }
}

/** Binds plugin services by explicit component. */
internal fun interface PluginConnector {
    /** Binds, or null when the service cannot be bound; [onDied] runs (at most once) when it dies. */
    suspend fun bind(packageName: String, serviceName: String, onDied: () -> Unit): PluginConnection?
}

/** The slice of `GameLibrary` the host uses. */
internal interface LibraryPort {
    suspend fun add(exe: File, rootDir: File, detectedAppId: Long?): AddResult

    suspend fun remove(id: String): String?

    suspend fun refresh(id: String): String?

    suspend fun rename(id: String, title: String): String?

    /** The entry's current title, or null when it is not in the library. */
    fun title(id: String): String?
}

/** Process-level hooks with production defaults; tests replace the Binder- and framework-backed ones. */
internal class HostEnvironment(
    val callingUid: () -> Int = android.os.Binder::getCallingUid,
    val opener: (File, Int) -> ParcelFileDescriptor = ParcelFileDescriptor::open,
    val allocatable: (File) -> Long = File::getUsableSpace,
    val creatorUid: (PendingIntent) -> Int = { it.creatorUid },
    val clock: () -> Long = System::currentTimeMillis,
    val locale: () -> String = { Locale.getDefault().toLanguageTag() },
    val reconnectDelayMs: Long = 1_000L,
    val handshakeTimeoutMs: Long = 15_000L,
    val controlTimeoutMs: Long = 30_000L,
)
