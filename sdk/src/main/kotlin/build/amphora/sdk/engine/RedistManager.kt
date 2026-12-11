package build.amphora.sdk.engine

import build.amphora.sdk.internal.AmphoraJson
import build.amphora.sdk.internal.AmphoraLog
import build.amphora.sdk.internal.AmphoraPaths
import build.amphora.sdk.internal.container.InstallScriptParser
import build.amphora.sdk.internal.engine.Downloader
import build.amphora.sdk.internal.io.readTextOrNull
import build.amphora.sdk.internal.io.sha256
import build.amphora.sdk.internal.io.writeTextAtomically
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchExtras
import build.amphora.sdk.session.LaunchResult
import build.amphora.sdk.session.LaunchTarget
import build.amphora.sdk.session.SessionState
import build.amphora.sdk.settings.SettingsRepository
import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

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
 * Downloads installers once into a shared cache under `files/amphora/redist/` via resumable
 * [Downloader], verifies exact SHA-256 checksums, launches them silently inside the target game's
 * Wine prefix, records cleanly completed installations in `<prefix>/.amphora/redists.json`, and
 * surfaces proactive per-game recommendations from `installscript.vdf` and maintained per-game fixes.
 */
public class RedistManager internal constructor(
    private val paths: AmphoraPaths,
    private val scope: CoroutineScope,
    private val io: CoroutineContext,
    private val downloader: Downloader,
    private val settings: SettingsRepository,
    private val launchSession: suspend (LaunchTarget, LaunchExtras) -> LaunchResult,
    private val sessionState: () -> StateFlow<SessionState>,
) {
    private val cacheDir: File get() = paths.redist

    private val _state = MutableStateFlow<RedistInstallState>(RedistInstallState.Idle)

    /** Current download/verification/launch state of any active redistributable installation. */
    public val state: StateFlow<RedistInstallState> = _state.asStateFlow()

    private val recordLock = Mutex()

    @Volatile
    private var activeJob: Job? = null

    /** True while a redistributable is actively downloading, verifying, or launching. */
    public fun isBusy(): Boolean = activeJob?.isActive == true

    /**
     * Returns the set of [RedistPackage.id] values previously installed cleanly into [game]'s
     * Wine prefix (`<prefix>/.amphora/redists.json`).
     */
    public suspend fun installedFor(game: Game): Set<String> = installedForPrefix(game.prefixId)

    internal suspend fun installedForPrefix(prefixId: String): Set<String> = withContext(io) {
        readInstalled(paths.prefix(prefixId))
    }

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
        synchronized(this) {
            if (activeJob?.isActive == true) return
            activeJob =
                scope.launch {
                    try {
                        val installerFile = ensureDownloaded(game.id, pack)
                        _state.value = RedistInstallState.Launching(pack, game.id)
                        val extras = buildLaunchExtras(installerFile, pack)
                        val stateFlow = sessionState()
                        val previousLastId = (stateFlow.value as? SessionState.Idle)?.last?.id
                        when (val result = launchSession(LaunchTarget.Play(game), extras)) {
                            is LaunchResult.Started -> {
                                _state.value = RedistInstallState.Started(pack, game.id)
                                onComplete(result, null)
                                watchSessionCompletion(stateFlow, result.sessionId, previousLastId, game, pack)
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
    }

    private fun watchSessionCompletion(
        stateFlow: StateFlow<SessionState>,
        sessionId: String,
        previousLastId: String?,
        game: Game,
        pack: RedistPackage,
    ) {
        scope.launch {
            val settled =
                withTimeoutOrNull(INSTALL_WATCH_TIMEOUT_MS) {
                    stateFlow.first { s ->
                        when (s) {
                            is SessionState.Idle ->
                                s.last?.id == sessionId || (s.last != null && s.last.id != previousLastId)
                            is SessionState.Live -> s.session.id != sessionId
                            is SessionState.Launching -> false
                        }
                    }
                }
            val ended = (settled as? SessionState.Idle)?.last
            if (ended != null && ended.id == sessionId && ended.problem == null) {
                runCatching { recordInstalled(game.prefixId, pack.id) }
                    .onFailure { AmphoraLog.w("failed to record installed redist ${pack.id} for ${game.prefixId}", it) }
            }
            if (_state.value == RedistInstallState.Started(pack, game.id)) {
                _state.value = RedistInstallState.Idle
            }
        }
    }

    private suspend fun recordInstalled(prefixId: String, packId: String) {
        recordLock.withLock {
            withContext(io) {
                val prefixDir = paths.prefix(prefixId)
                if (!prefixDir.isDirectory) return@withContext
                val current = readInstalled(prefixDir)
                if (packId in current) return@withContext
                val updated = (current + packId).sorted()
                writeTextAtomically(
                    File(prefixDir, MARKER_FILE),
                    AmphoraJson.encodeToString(ID_LIST_SERIALIZER, updated),
                )
            }
        }
    }

    private fun readInstalled(prefixDir: File): Set<String> {
        val text = File(prefixDir, MARKER_FILE).readTextOrNull() ?: return emptySet()
        return try {
            AmphoraJson.decodeFromString(ID_LIST_SERIALIZER, text).toSet()
        } catch (_: SerializationException) {
            emptySet()
        } catch (_: IllegalArgumentException) {
            emptySet()
        }
    }

    private suspend fun ensureDownloaded(gameId: String, pack: RedistPackage): File = withContext(io) {
        cacheDir.mkdirs()
        val target = File(cacheDir, pack.fileName)
        if (target.isFile && target.length() == pack.size) {
            _state.value = RedistInstallState.Verifying(pack, gameId)
            if (sha256(target).equals(pack.sha256, ignoreCase = true)) {
                return@withContext target
            }
            target.delete()
        }

        val part = File(cacheDir, "${pack.fileName}.part")
        var published = 0L
        _state.value = RedistInstallState.Downloading(pack, gameId, part.length().coerceAtMost(pack.size), pack.size)
        downloader.download(pack.url, part, pack.size) { done ->
            val now = System.nanoTime()
            if (now - published >= PUBLISH_NANOS || done >= pack.size) {
                published = now
                _state.value = RedistInstallState.Downloading(pack, gameId, done, pack.size)
            }
        }

        _state.value = RedistInstallState.Verifying(pack, gameId)
        val actualSha = sha256(part)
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
                    auxiliary = true,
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
                    writeTextAtomically(bat, script)
                }
                LaunchExtras(
                    executableOverride = bat,
                    workingDirOverride = cacheDir,
                    auxiliary = true,
                )
            }
            is RedistInstallMode.CabDll -> {
                val bat = File(cacheDir, "install_${pack.id}.bat")
                val dosCab = RedistCatalog.toDosPath(installerFile)
                val tmpDir = "C:\\amphora_cabtmp_${pack.id}"
                val targetDll = "C:\\windows\\${mode.targetSubdir}\\${mode.dllName}"
                val overrideKey = mode.dllName.removeSuffix(".dll").lowercase()
                val script =
                    listOf(
                        "@echo off",
                        "if exist $tmpDir rmdir /s /q $tmpDir",
                        "mkdir $tmpDir",
                        "expand.exe \"$dosCab\" -F:${mode.cabEntry} $tmpDir",
                        "if exist $tmpDir\\${mode.cabEntry} copy /y $tmpDir\\${mode.cabEntry} $targetDll",
                        "reg add \"HKCU\\Software\\Wine\\DllOverrides\" /v $overrideKey /t REG_SZ /d native /f",
                        "rmdir /s /q $tmpDir",
                    ).joinToString("\r\n") + "\r\n"
                withContext(io) {
                    writeTextAtomically(bat, script)
                }
                LaunchExtras(
                    executableOverride = bat,
                    workingDirOverride = cacheDir,
                    auxiliary = true,
                )
            }
        }

    internal companion object {
        const val MARKER_FILE = ".amphora/redists.json"
        private const val PUBLISH_NANOS = 100_000_000L
        private const val INSTALL_WATCH_TIMEOUT_MS = 30L * 60L * 1000L
        private val ID_LIST_SERIALIZER = ListSerializer(String.serializer())
    }
}
