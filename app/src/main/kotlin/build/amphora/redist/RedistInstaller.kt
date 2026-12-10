package build.amphora.redist

import build.amphora.sdk.AmphoraSdk
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchExtras
import build.amphora.sdk.session.LaunchResult
import build.amphora.sdk.session.LaunchTarget
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Live status of downloading and launching an official Windows redistributable for a game. */
sealed interface RedistInstallState {
    data object Idle : RedistInstallState

    data class Downloading(val pack: RedistPackage, val gameId: String, val doneBytes: Long, val totalBytes: Long) :
        RedistInstallState {
        val progress: Float
            get() = if (totalBytes > 0L) (doneBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f) else 0f
    }

    data class Verifying(val pack: RedistPackage, val gameId: String) : RedistInstallState

    data class Launching(val pack: RedistPackage, val gameId: String) : RedistInstallState

    data class Started(val pack: RedistPackage, val gameId: String) : RedistInstallState

    data class Failed(val pack: RedistPackage, val gameId: String, val message: String) : RedistInstallState
}

/**
 * Downloads official Microsoft redistributable installers once into a shared cache under
 * `files/amphora/redist/`, verifies exact SHA-256 checksums, and launches them silently inside the
 * target game's Wine prefix via [LaunchExtras.executableOverride].
 */
class RedistInstaller(
    private val sdk: AmphoraSdk,
    private val scope: CoroutineScope,
    private val onNotice: (String, Boolean) -> Unit = { _, _ -> },
) {
    private val cacheDir = File(sdk.dataDir, "redist")
    private val _state = MutableStateFlow<RedistInstallState>(RedistInstallState.Idle)
    val state: StateFlow<RedistInstallState> = _state.asStateFlow()

    private var activeJob: Job? = null

    fun isBusy(): Boolean = activeJob?.isActive == true

    fun install(game: Game, pack: RedistPackage) {
        if (isBusy()) return
        activeJob =
            scope.launch {
                try {
                    val installerFile = ensureDownloaded(game.id, pack)
                    _state.value = RedistInstallState.Launching(pack, game.id)
                    val extras = buildLaunchExtras(installerFile, pack)
                    when (val result = sdk.sessions.launch(LaunchTarget.Play(game), extras = extras)) {
                        is LaunchResult.Started -> {
                            _state.value = RedistInstallState.Started(pack, game.id)
                            onNotice(pack.shortTitle, false)
                        }
                        is LaunchResult.Busy -> {
                            val msg = "Another session is running (${result.session.title})"
                            _state.value = RedistInstallState.Failed(pack, game.id, msg)
                            onNotice(msg, true)
                        }
                        LaunchResult.RuntimeNotReady -> {
                            val msg = "Runtime is not installed"
                            _state.value = RedistInstallState.Failed(pack, game.id, msg)
                            onNotice(msg, true)
                        }
                        is LaunchResult.Failed -> {
                            _state.value = RedistInstallState.Failed(pack, game.id, result.message)
                            onNotice(result.message, true)
                        }
                    }
                } catch (e: CancellationException) {
                    _state.value = RedistInstallState.Idle
                    throw e
                } catch (e: Exception) {
                    val msg = e.message ?: e.javaClass.simpleName
                    _state.value = RedistInstallState.Failed(pack, game.id, msg)
                    onNotice(msg, true)
                }
            }
    }

    private suspend fun ensureDownloaded(gameId: String, pack: RedistPackage): File = withContext(Dispatchers.IO) {
        cacheDir.mkdirs()
        val target = File(cacheDir, pack.fileName)
        if (target.isFile && target.length() == pack.size) {
            _state.value = RedistInstallState.Verifying(pack, gameId)
            if (sha256File(target).equals(pack.sha256, ignoreCase = true)) {
                return@withContext target
            }
            target.delete()
        }

        val part = File(cacheDir, "${pack.fileName}.part")
        part.delete()
        val digest = MessageDigest.getInstance("SHA-256")
        var downloaded = 0L

        val conn =
            (URL(pack.url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Amphora/1")
            }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code while downloading ${pack.fileName}")
            }
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: pack.size
            _state.value = RedistInstallState.Downloading(pack, gameId, 0L, total)
            conn.inputStream.use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var lastEmit = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 120L || downloaded >= total) {
                            lastEmit = now
                            _state.value = RedistInstallState.Downloading(pack, gameId, downloaded, total)
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            part.delete()
            throw e
        } finally {
            conn.disconnect()
        }

        _state.value = RedistInstallState.Verifying(pack, gameId)
        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actualSha.equals(pack.sha256, ignoreCase = true)) {
            part.delete()
            throw IOException("SHA-256 mismatch for ${pack.fileName}")
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.delete()
            throw IOException("Cannot commit ${pack.fileName}")
        }
        target
    }

    private suspend fun buildLaunchExtras(installerFile: File, pack: RedistPackage): LaunchExtras =
        when (val mode = pack.mode) {
            is RedistInstallMode.DirectExe ->
                LaunchExtras(
                    executableOverride = installerFile,
                    args = mode.args,
                    workingDirOverride = cacheDir,
                )
            RedistInstallMode.DirectXSelfExtractor -> {
                val bat = File(cacheDir, "install_${pack.id}.bat")
                val dosInstaller = RedistCatalog.toDosPath(installerFile)
                val script =
                    listOf(
                        "@echo off",
                        "if exist C:\\amphora_dxtmp rmdir /s /q C:\\amphora_dxtmp",
                        "mkdir C:\\amphora_dxtmp",
                        "\"$dosInstaller\" /Q /T:C:\\amphora_dxtmp",
                        "C:\\amphora_dxtmp\\DXSETUP.exe /silent",
                        "rmdir /s /q C:\\amphora_dxtmp",
                    ).joinToString("\r\n") + "\r\n"
                withContext(Dispatchers.IO) {
                    bat.writeText(script, Charsets.US_ASCII)
                }
                LaunchExtras(
                    executableOverride = bat,
                    workingDirOverride = cacheDir,
                )
            }
        }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 30_000
    }
}
