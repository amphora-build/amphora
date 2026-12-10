package build.amphora.sdk.engine

import build.amphora.sdk.internal.container.InstallScriptParser
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchExtras
import build.amphora.sdk.session.LaunchResult
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionController
import build.amphora.sdk.settings.SettingsRepository
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Live status of downloading and launching an official Windows redistributable for a game. */
public sealed interface RedistInstallState {
    public data object Idle : RedistInstallState

    public data class Downloading(
        val pack: RedistPackage,
        val gameId: String,
        val doneBytes: Long,
        val totalBytes: Long,
    ) : RedistInstallState {
        public val progress: Float
            get() = if (totalBytes > 0L) (doneBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f) else 0f
    }

    public data class Verifying(val pack: RedistPackage, val gameId: String) : RedistInstallState

    public data class Launching(val pack: RedistPackage, val gameId: String) : RedistInstallState

    public data class Started(val pack: RedistPackage, val gameId: String) : RedistInstallState

    public data class Failed(val pack: RedistPackage, val gameId: String, val message: String) : RedistInstallState
}

/**
 * On-demand official Microsoft Windows redistributable manager (`sdk.redist`).
 *
 * Downloads installers once into a shared cache under `files/amphora/redist/`, verifies exact
 * SHA-256 checksums, launches them silently inside the target game's Wine prefix, and surfaces
 * proactive per-game recommendations from `installscript.vdf` and maintained per-game fixes.
 */
public class RedistManager internal constructor(
    private val cacheDir: File,
    private val scope: CoroutineScope,
    private val io: CoroutineContext,
    private val settings: SettingsRepository,
    private val sessions: () -> SessionController,
    private val userAgent: String,
) {
    private val _state = MutableStateFlow<RedistInstallState>(RedistInstallState.Idle)

    /** Current download/verification/launch state of any active redistributable installation. */
    public val state: StateFlow<RedistInstallState> = _state.asStateFlow()

    private var activeJob: Job? = null

    /** True while a redistributable is actively downloading, verifying, or launching. */
    public fun isBusy(): Boolean = activeJob?.isActive == true

    /**
     * Proactively detects recommended Windows redistributables for [game] by combining:
     * 1. `Run Process` entries inside `installscript.vdf` / `*_install.vdf` in the game folder.
     * 2. Maintained per-game fix `addons` (both bundled in `recipe.json` and synced OTA).
     */
    public suspend fun recommendedFor(game: Game): List<RedistRecommendation> = withContext(io) {
        val byPackId = LinkedHashMap<String, Pair<RedistPackage, MutableList<RedistSource>>>()

        fun add(slug: String, source: RedistSource) {
            val pack = RedistCatalog.forAddonSlug(slug, game.arch) ?: return
            val entry = byPackId.getOrPut(pack.id) { pack to ArrayList() }
            if (source !in entry.second) entry.second += source
        }

        val scriptResult = InstallScriptParser.parseGameDir(game.directory, game.exeDirectory, "")
        for (slug in scriptResult.redistSlugs) {
            add(slug, RedistSource.InstallScript)
        }
        val resolved = settings.resolve(game)
        val appId = resolved.items.firstOrNull { it.spec.id == "steam.appId" }?.value?.let {
            SettingsRepository.effectiveAppId(it, game.detectedAppId)
        } ?: game.detectedAppId
        for (fix in settings.matchingFixes(game, appId)) {
            val source = RedistSource.MaintainedFix(fix.reason)
            for (slug in fix.addons) {
                add(slug, source)
            }
        }
        byPackId.values.map { (pack, sources) -> RedistRecommendation(pack, sources.toList()) }
    }

    /** Downloads (if needed), verifies SHA-256, and silently installs [pack] into [game]'s prefix. */
    public fun install(
        game: Game,
        pack: RedistPackage,
        onComplete: (result: LaunchResult?, errorMessage: String?) -> Unit = { _, _ -> },
    ) {
        if (isBusy()) return
        activeJob =
            scope.launch {
                try {
                    val installerFile = ensureDownloaded(game.id, pack)
                    _state.value = RedistInstallState.Launching(pack, game.id)
                    val extras = buildLaunchExtras(installerFile, pack)
                    when (val result = sessions().launch(LaunchTarget.Play(game), extras = extras)) {
                        is LaunchResult.Started -> {
                            _state.value = RedistInstallState.Started(pack, game.id)
                            onComplete(result, null)
                        }
                        is LaunchResult.Busy -> {
                            val msg = "Another session is running (${result.session.title})"
                            _state.value = RedistInstallState.Failed(pack, game.id, msg)
                            onComplete(result, msg)
                        }
                        LaunchResult.RuntimeNotReady -> {
                            val msg = "Runtime is not installed"
                            _state.value = RedistInstallState.Failed(pack, game.id, msg)
                            onComplete(result, msg)
                        }
                        is LaunchResult.Failed -> {
                            _state.value = RedistInstallState.Failed(pack, game.id, result.message)
                            onComplete(result, result.message)
                        }
                    }
                } catch (e: CancellationException) {
                    _state.value = RedistInstallState.Idle
                    throw e
                } catch (e: Exception) {
                    val msg = e.message ?: e.javaClass.simpleName
                    _state.value = RedistInstallState.Failed(pack, game.id, msg)
                    onComplete(null, msg)
                }
            }
    }

    private suspend fun ensureDownloaded(gameId: String, pack: RedistPackage): File = withContext(io) {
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
                setRequestProperty("User-Agent", userAgent)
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
                withContext(io) {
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
