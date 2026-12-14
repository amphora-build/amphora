package build.amphora.sdk.engine

import android.content.Context
import android.os.StatFs
import build.amphora.sdk.R
import build.amphora.sdk.internal.AmphoraLog
import build.amphora.sdk.internal.AmphoraPaths
import build.amphora.sdk.internal.engine.Downloader
import build.amphora.sdk.internal.engine.HttpStatusException
import build.amphora.sdk.internal.engine.RuntimeChannelSync
import build.amphora.sdk.internal.engine.RuntimeInstaller
import build.amphora.sdk.internal.engine.RuntimeMismatchException
import build.amphora.sdk.internal.engine.TarFormatException
import build.amphora.sdk.internal.io.deleteTree
import build.amphora.sdk.internal.io.measureTree
import build.amphora.sdk.internal.io.sha256
import build.amphora.sdk.internal.sdkQuantityString
import build.amphora.sdk.internal.sdkString
import build.amphora.sdk.internal.session.ShaderCacheSync
import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Owns the runtime the recipe pins: finds it on disk, installs it (download
 * or side-loaded archive → verify → extract → check), and removes it.
 *
 * Side-loading: an archive named `<runtime>.tar.xz` in the app's external
 * files directory (`/sdcard/Android/data/<package>/files/`) is used instead of
 * downloading. It is verified exactly like a download.
 */
public class RuntimeManager internal constructor(
    recipe: Recipe,
    private val paths: AmphoraPaths,
    private val scope: CoroutineScope,
    private val io: CoroutineContext,
    private val downloader: Downloader,
    private val installer: RuntimeInstaller,
    private val sessionBusy: suspend () -> Boolean = { false },
    private val freeSpace: (File) -> Long = { StatFs(it.path).availableBytes },
    private val context: Context? = null,
    private val activeRecipe: MutableStateFlow<Recipe> = MutableStateFlow(recipe),
    initialSource: RuntimeSource = RuntimeSource.Bundled,
    private val onRecipeChanged: suspend (Recipe) -> Unit = {},
    private val trustedPublicKeys: Map<String, ByteArray> = ShaderCacheSync.TRUSTED_PUBLIC_KEYS,
) {
    private val bundledRecipe: Recipe = recipe

    /** The active recipe currently in effect (bundled APK recipe, or a verified OTA channel override). */
    public val recipe: StateFlow<Recipe> = activeRecipe.asStateFlow()

    /** The runtime build the active recipe pins. */
    public val artifact: RuntimeArtifact get() = activeRecipe.value.runtime

    private val _source = MutableStateFlow(initialSource)

    /** Whether the active recipe is the APK's bundled recipe or a user-accepted signed channel update. */
    public val source: StateFlow<RuntimeSource> = _source.asStateFlow()

    private val _canRollback = MutableStateFlow(initialSource == RuntimeSource.Channel)

    /** True when running a channel override and the user can roll back to the bundled APK recipe. */
    public val canRollback: StateFlow<Boolean> = _canRollback.asStateFlow()

    private val _availableUpdate = MutableStateFlow<RuntimeUpdate?>(null)

    /** Verified, protocol-compatible runtime update strictly newer than [recipe], or null if up to date. */
    public val availableUpdate: StateFlow<RuntimeUpdate?> = _availableUpdate.asStateFlow()

    private val _state = MutableStateFlow<RuntimeState>(RuntimeState.Checking)

    /** Where the runtime is in its life; [RuntimeState.Checking] until the first disk read settles. */
    public val state: StateFlow<RuntimeState> = _state.asStateFlow()

    private val lock = Any()
    private val lifecycleMutex = Mutex()
    private var job: Job? = null
    private var installing: Boolean = false
    private var uninstalling: Boolean = false

    /** The installed runtime, if ready. */
    public val current: InstalledRuntime? get() = (state.value as? RuntimeState.Ready)?.runtime

    init {
        refresh()
    }

    /** Re-reads the disk. Does nothing while an install or uninstall is running. */
    public fun refresh() {
        synchronized(lock) {
            if (uninstalling || job?.isActive == true) return
            installing = false
            job = scope.launch {
                val inspected = withContext(io) {
                    val state = inspect()
                    if (state is RuntimeState.Ready) cleanStale(state.runtime.manifest.name)
                    state
                }
                _state.value = inspected
            }
        }
    }

    /**
     * Checks the signed runtime channel for a newer protocol-compatible runtime.
     * When [force] is false, respects the 6-hour sync TTL (used for background startup checks).
     */
    public suspend fun checkForUpdates(force: Boolean = true): UpdateCheckResult = withContext(io) {
        val current = activeRecipe.value
        val outcome =
            RuntimeChannelSync.sync(
                baseUrl = bundledRecipe.shaderCacheUrl,
                channelDir = paths.runtimeChannel,
                trustedPublicKeys = trustedPublicKeys,
                force = force,
            )
        val cached =
            outcome.manifest ?: RuntimeChannelSync.loadCached(
                paths.runtimeChannel,
                trustedPublicKeys = trustedPublicKeys,
            )
        val update = cached?.takeIf { it.isNewerThan(current) }?.toPublicUpdate()
        _availableUpdate.value = update
        if (update != null) {
            AmphoraLog.i("runtime-channel: update available ${update.recipeId} (${update.runtime.name})")
            return@withContext UpdateCheckResult.Available(update)
        }
        when (outcome.status) {
            "updated", "up_to_date", "ttl_skip", "not_found" -> UpdateCheckResult.UpToDate
            else -> UpdateCheckResult.Failed(outcome.status)
        }
    }

    /** Loads any already-cached verified channel update and then runs a TTL-governed background check. */
    internal suspend fun syncChannelInBackground() {
        withContext(io) {
            val cached = RuntimeChannelSync.loadCached(paths.runtimeChannel, trustedPublicKeys = trustedPublicKeys)
            val update = cached?.takeIf { it.isNewerThan(activeRecipe.value) }?.toPublicUpdate()
            _availableUpdate.value = update
        }
        checkForUpdates(force = false)
    }

    /**
     * Transactionally downloads, verifies, and extracts the cached channel update into its own
     * directory before flipping the active recipe or persisting `p1.active.json`. Any failure,
     * cancellation, or concurrent session launch leaves the previous runtime intact and ready.
     * The bundled runtime is retained on disk as the N-1 fallback slot for offline [rollback].
     */
    public suspend fun applyUpdate(): RuntimeSwitchResult = lifecycleMutex.withLock {
        if (sessionBusy()) {
            return@withLock RuntimeSwitchResult.Busy(
                context.sdkString(
                    R.string.amphora_err_runtime_busy_switch,
                    "Cannot switch runtime while a session is running",
                ),
            )
        }
        val activeOp = synchronized(lock) { uninstalling || installing }
        if (activeOp) {
            return@withLock RuntimeSwitchResult.Busy(
                context.sdkString(
                    R.string.amphora_err_runtime_busy_install,
                    "Another runtime operation is already in progress",
                ),
            )
        }
        val currentRecipe = activeRecipe.value
        val cached =
            withContext(io) {
                RuntimeChannelSync.loadCached(paths.runtimeChannel, trustedPublicKeys = trustedPublicKeys)
            }
        if (cached == null || !cached.isNewerThan(currentRecipe)) {
            _availableUpdate.value = null
            return@withLock RuntimeSwitchResult.Unavailable(
                context.sdkString(
                    R.string.amphora_err_runtime_no_update,
                    "No newer compatible runtime update is available",
                ),
            )
        }

        val target = cached.runtime
        val nextRecipe = cached.toRecipe(bundledRecipe)
        val keepDuringStage = setOf(currentRecipe.runtime.name, bundledRecipe.runtime.name)

        // Stage (download -> verify -> extract) into an independent runtime directory before flipping activeRecipe.
        val stagedState: RuntimeState =
            withContext(io) { installer.installed(target)?.let { RuntimeState.Ready(it) } }
                ?: run {
                    val prior = synchronized(lock) {
                        if (uninstalling || installing) null else job.also { installing = true }
                    }
                    if (!synchronized(lock) { installing }) {
                        return@withLock RuntimeSwitchResult.Busy(
                            context.sdkString(
                                R.string.amphora_err_runtime_busy_install,
                                "Another runtime operation is already in progress",
                            ),
                        )
                    }
                    var outcome: RuntimeState? = null
                    val stageJob =
                        scope.launch {
                            try {
                                prior?.join()
                                outcome = withContext(io) { runInstall(target, keepExtra = keepDuringStage) }
                            } finally {
                                synchronized(lock) { installing = false }
                            }
                        }
                    synchronized(lock) { job = stageJob }
                    try {
                        stageJob.join()
                    } catch (e: CancellationException) {
                        stageJob.cancel()
                        stageJob.join()
                        _state.value = withContext(io) { inspect() }
                        throw e
                    }
                    outcome ?: run {
                        _state.value = withContext(io) { inspect() }
                        return@withLock RuntimeSwitchResult.Failed("Runtime update cancelled")
                    }
                }

        if (stagedState !is RuntimeState.Ready) {
            _state.value = withContext(io) { inspect() }
            val reason =
                when (stagedState) {
                    is RuntimeState.Failed -> context?.let { stagedState.error.message(it) }
                        ?: stagedState.error.message
                    else -> "Runtime update failed"
                }
            return@withLock RuntimeSwitchResult.Failed(reason)
        }

        if (sessionBusy()) {
            _state.value = withContext(io) { inspect() }
            return@withLock RuntimeSwitchResult.Busy(
                context.sdkString(
                    R.string.amphora_err_runtime_busy_switch,
                    "Cannot switch runtime while a session is running",
                ),
            )
        }

        val promoted =
            withContext(io) {
                RuntimeChannelSync.commitCachedAsActive(paths.runtimeChannel, trustedPublicKeys = trustedPublicKeys)
            }
        if (promoted == null) {
            _state.value = withContext(io) { inspect() }
            return@withLock RuntimeSwitchResult.Failed("Failed to verify cached runtime update")
        }

        val committedRecipe = promoted.toRecipe(bundledRecipe)
        activeRecipe.value = committedRecipe
        _source.value = RuntimeSource.Channel
        _canRollback.value = true
        _availableUpdate.value = null
        _state.value = stagedState
        onRecipeChanged(committedRecipe)
        withContext(io) { cleanStale(committedRecipe.runtime) }
        AmphoraLog.i("runtime-channel: activated ${committedRecipe.id} (${committedRecipe.runtime.name})")
        RuntimeSwitchResult.Switched(committedRecipe.id, committedRecipe.runtime.name)
    }

    /**
     * Reverts from a channel override back to the APK's bundled recipe. When the N-1 bundled
     * runtime is still present on disk, readiness is restored immediately without downloading;
     * otherwise installation of the bundled runtime is triggered automatically. Reclaims the
     * superseded channel runtime directory.
     */
    public suspend fun rollback(): RuntimeSwitchResult = lifecycleMutex.withLock {
        if (sessionBusy()) {
            return@withLock RuntimeSwitchResult.Busy(
                context.sdkString(
                    R.string.amphora_err_runtime_busy_switch,
                    "Cannot switch runtime while a session is running",
                ),
            )
        }
        if (_source.value != RuntimeSource.Channel) {
            return@withLock RuntimeSwitchResult.Unavailable(
                context.sdkString(
                    R.string.amphora_err_runtime_no_rollback,
                    "Already using the bundled runtime",
                ),
            )
        }
        val activeJob =
            synchronized(lock) {
                val prev = job
                if (installing) prev?.cancel()
                prev
            }
        activeJob?.join()
        withContext(io) { RuntimeChannelSync.clearActive(paths.runtimeChannel) }
        activeRecipe.value = bundledRecipe
        _source.value = RuntimeSource.Bundled
        _canRollback.value = false
        onRecipeChanged(bundledRecipe)
        val inspected =
            withContext(io) {
                cleanStale(bundledRecipe.runtime)
                inspect()
            }
        _state.value = inspected
        if (inspected !is RuntimeState.Ready) {
            install()
        }
        val cached =
            withContext(io) {
                RuntimeChannelSync.loadCached(paths.runtimeChannel, trustedPublicKeys = trustedPublicKeys)
            }
        _availableUpdate.value = cached?.takeIf { it.isNewerThan(bundledRecipe) }?.toPublicUpdate()
        AmphoraLog.i("runtime-channel: rolled back to bundled ${bundledRecipe.id} (${bundledRecipe.runtime.name})")
        RuntimeSwitchResult.Switched(bundledRecipe.id, bundledRecipe.runtime.name)
    }

    /** Starts (or resumes) installing. Idempotent while running, uninstalling, or ready. */
    public fun install() {
        synchronized(lock) {
            if (uninstalling || installing || state.value is RuntimeState.Ready) return
            val prior = job
            installing = true
            job = scope.launch {
                try {
                    prior?.join()
                    _state.value = withContext(io) { runInstall() }
                } finally {
                    synchronized(lock) { installing = false }
                }
            }
        }
    }

    /** Stops an install. The partial download is kept and resumed next time. */
    public fun cancel() {
        synchronized(lock) { if (installing) job?.cancel() }
    }

    /** Deletes the installed runtime and any downloads. Prefixes stay. */
    public suspend fun uninstall() {
        lifecycleMutex.withLock {
            check(!sessionBusy()) {
                context.sdkString(
                    R.string.amphora_err_runtime_busy_uninstall,
                    "Cannot uninstall runtime while a session is running",
                )
            }
            val active =
                synchronized(lock) {
                    uninstalling = true
                    val prev = job
                    job?.cancel()
                    prev
                }
            try {
                active?.join()
                check(!sessionBusy()) {
                    context.sdkString(
                        R.string.amphora_err_runtime_busy_uninstall,
                        "Cannot uninstall runtime while a session is running",
                    )
                }
                // Clear Ready state before deleting files so concurrent launches never observe a deleted runtime.
                _state.value = RuntimeState.Checking
                withContext(io) {
                    RuntimeChannelSync.clearActive(paths.runtimeChannel)
                    runCatching { deleteTree(paths.runtimes) }.onFailure { AmphoraLog.w("uninstall runtime", it) }
                    runCatching { deleteTree(paths.templates) }.onFailure { AmphoraLog.w("uninstall templates", it) }
                    runCatching { deleteTree(paths.downloads) }
                }
                if (_source.value != RuntimeSource.Bundled) {
                    activeRecipe.value = bundledRecipe
                    _source.value = RuntimeSource.Bundled
                    _canRollback.value = false
                    onRecipeChanged(bundledRecipe)
                }
                val cached =
                    withContext(io) {
                        RuntimeChannelSync.loadCached(paths.runtimeChannel, trustedPublicKeys = trustedPublicKeys)
                    }
                _availableUpdate.value = cached?.takeIf { it.isNewerThan(bundledRecipe) }?.toPublicUpdate()
                _state.value = withContext(io) { inspect() }
            } finally {
                synchronized(lock) { uninstalling = false }
            }
        }
    }

    /** Deep check of the installed tree: every file present, totals as the manifest says. */
    public suspend fun verify(): VerifyResult = withContext(io) {
        val runtime =
            current ?: return@withContext VerifyResult(
                false,
                context.sdkString(R.string.amphora_verify_not_installed, "Runtime is not installed"),
            )
        val tree = measureTree(runtime.dir)
        val manifestSize = File(runtime.dir, RuntimeManifest.FILE_NAME).length()
        val files = tree.files - 1
        val bytes = tree.bytes - manifestSize
        when {
            files != runtime.manifest.files ->
                VerifyResult(
                    false,
                    context.sdkString(
                        R.string.amphora_verify_file_mismatch,
                        "File count mismatch: found $files, expected ${runtime.manifest.files}",
                        files,
                        runtime.manifest.files,
                    ),
                )
            bytes != runtime.manifest.bytes ->
                VerifyResult(
                    false,
                    context.sdkString(
                        R.string.amphora_verify_size_mismatch,
                        "Total size mismatch: found $bytes B, expected ${runtime.manifest.bytes} B",
                        bytes,
                        runtime.manifest.bytes,
                    ),
                )
            else ->
                VerifyResult(
                    true,
                    context.sdkQuantityString(
                        R.plurals.amphora_verify_ok,
                        runtime.manifest.files,
                        "${runtime.manifest.files} files verified, size matches",
                        runtime.manifest.files,
                    ),
                )
        }
    }

    private fun sideloaded(target: RuntimeArtifact = artifact): File? = paths.sideload
        ?.let { File(it, target.archiveName) }
        ?.takeIf { it.isFile && it.length() == target.size }

    private fun partial(target: RuntimeArtifact = artifact): File = File(paths.downloads, "${target.archiveName}.part")

    private fun inspect(): RuntimeState {
        val target = artifact
        installer.installed(target)?.let { return RuntimeState.Ready(it) }
        return RuntimeState.Missing(
            target,
            sideloaded = sideloaded(target) != null,
            downloaded = partial(target).length(),
        )
    }

    private suspend fun runInstall(
        target: RuntimeArtifact = artifact,
        keepExtra: Set<String> = emptySet(),
    ): RuntimeState {
        installer.installed(target)?.let { return RuntimeState.Ready(it) }
        val meter = Meter(target)
        return try {
            cleanStale(target, keepExtra)
            val local = sideloaded(target)
            val part = partial(target)
            val needed = target.bytes + (if (local == null) target.size - part.length() else 0) + HEADROOM
            val available = freeSpace(paths.root.apply { mkdirs() })
            if (available < needed) return RuntimeState.Failed(target, RuntimeError.Storage(needed, available))

            val archive =
                local ?: run {
                    meter.start(InstallPhase.Downloading, target.size, part.length())
                    downloader.download(target.url, part, target.size) { meter.update(it) }
                    part
                }

            meter.start(InstallPhase.Verifying, target.size)
            val actual = sha256(archive) { meter.update(it) }
            if (!actual.equals(target.sha256, ignoreCase = true)) {
                if (archive == part) part.delete()
                return RuntimeState.Failed(target, RuntimeError.Integrity(target.sha256, actual))
            }

            meter.start(InstallPhase.Extracting, target.size)
            val runtime = installer.install(archive, target) { meter.update(it) }

            meter.start(InstallPhase.Finalizing, 1)
            part.delete()
            cleanStale(target, keepExtra)
            AmphoraLog.i(
                "runtime ${target.name} installed from ${if (local != null) "side-loaded archive" else "download"}",
            )
            RuntimeState.Ready(runtime)
        } catch (e: CancellationException) {
            _state.value = inspect()
            throw e
        } catch (e: HttpStatusException) {
            RuntimeState.Failed(
                target,
                RuntimeError.Network(
                    context.sdkString(R.string.amphora_err_http_status, "Server returned HTTP ${e.status}", e.status),
                ),
            )
        } catch (e: RuntimeMismatchException) {
            RuntimeState.Failed(
                target,
                RuntimeError.Corrupt(
                    e.message ?: context.sdkString(
                        R.string.amphora_err_runtime_mismatch,
                        "Runtime package contents do not match recipe",
                    ),
                ),
            )
        } catch (e: TarFormatException) {
            RuntimeState.Failed(
                target,
                RuntimeError.Corrupt(
                    e.message ?: context.sdkString(R.string.amphora_err_runtime_tar, "Malformed runtime archive"),
                ),
            )
        } catch (e: IOException) {
            AmphoraLog.w("runtime install failed in ${meter.phase}", e)
            val error =
                if (meter.phase == InstallPhase.Downloading) {
                    RuntimeError.Network(e.message ?: e.javaClass.simpleName)
                } else {
                    RuntimeError.Io(e.message ?: e.javaClass.simpleName)
                }
            RuntimeState.Failed(target, error)
        } catch (e: Exception) {
            AmphoraLog.w("runtime install failed unexpectedly in ${meter.phase}", e)
            RuntimeState.Failed(target, RuntimeError.Io(e.message ?: e.javaClass.simpleName))
        }
    }

    /**
     * Removes stale runtime versions and interrupted staging directories. When running a channel
     * override, retains the bundled runtime as the N-1 known-good fallback slot for instant rollback.
     */
    private fun cleanStale(target: RuntimeArtifact = artifact, keepExtra: Set<String> = emptySet()) {
        cleanStale(target.name, keepExtra, keepPartName = "${target.archiveName}.part")
    }

    private fun cleanStale(
        targetName: String,
        keepExtra: Set<String> = emptySet(),
        keepPartName: String? = "${artifact.archiveName}.part",
    ) {
        val keep =
            buildSet {
                add(targetName)
                addAll(keepExtra)
                if (_source.value == RuntimeSource.Channel && installer.installed(bundledRecipe.runtime) != null) {
                    add(bundledRecipe.runtime.name)
                }
            }
        installer.stale(keep = keep).forEach { dir ->
            runCatching { deleteTree(dir) }.onFailure { AmphoraLog.w("cannot remove $dir", it) }
        }
        paths.downloads.listFiles()?.filter { it.name != keepPartName }?.forEach { it.delete() }
    }

    private fun RuntimeChannelSync.RemoteRuntimeManifest.toPublicUpdate(): RuntimeUpdate = RuntimeUpdate(
        recipeId = id,
        channelSeq = channelSeq,
        runtime = runtime,
        updatedAt = updatedAt,
        notes = notes,
    )

    /** Publishes progress at most every 100 ms, with a smoothed rate. */
    private inner class Meter(private val target: RuntimeArtifact) {
        var phase: InstallPhase = InstallPhase.Downloading
            private set
        private var total = 0L
        private var lastPublish = 0L
        private var lastBytes = 0L
        private var lastTime = 0L
        private var rate = 0.0

        fun start(phase: InstallPhase, total: Long, done: Long = 0) {
            this.phase = phase
            this.total = total
            lastBytes = done
            lastTime = System.nanoTime()
            lastPublish = 0
            rate = 0.0
            publish(done)
        }

        fun update(done: Long) {
            val now = System.nanoTime()
            if (now - lastPublish < 100_000_000 && done < total) return
            val dt = (now - lastTime) / 1e9
            if (dt > 0) {
                val instant = (done - lastBytes) / dt
                rate = if (rate == 0.0) instant else rate * 0.8 + instant * 0.2
            }
            lastBytes = done
            lastTime = now
            publish(done)
        }

        private fun publish(done: Long) {
            lastPublish = System.nanoTime()
            _state.value = RuntimeState.Working(target, phase, done, total, rate.toLong())
        }
    }

    private companion object {
        /** Room for the prefix template to be built on the first launch: Wine copies its system files once. */
        const val HEADROOM = 768L shl 20
    }
}

/** Outcome of [RuntimeManager.verify]: whether the installed tree is complete, and what was found. */
public data class VerifyResult(val ok: Boolean, val detail: String)

/** A verified, protocol-compatible runtime update offered by the signed runtime channel. */
public data class RuntimeUpdate(
    val recipeId: String,
    val channelSeq: Int,
    val runtime: RuntimeArtifact,
    val updatedAt: String,
    val notes: String? = null,
)

/** Origin of the currently active runtime recipe. */
public enum class RuntimeSource { Bundled, Channel }

/** Outcome of [RuntimeManager.checkForUpdates]. */
public sealed interface UpdateCheckResult {
    public data class Available(val update: RuntimeUpdate) : UpdateCheckResult

    public data object UpToDate : UpdateCheckResult

    public data class Failed(val status: String) : UpdateCheckResult
}

/** Outcome of [RuntimeManager.applyUpdate] or [RuntimeManager.rollback]. */
public sealed interface RuntimeSwitchResult {
    /** Active recipe switched; observe [RuntimeManager.state] for install progress or instant readiness. */
    public data class Switched(val recipeId: String, val runtimeName: String) : RuntimeSwitchResult

    /** Refused because a session or another runtime operation is active. */
    public data class Busy(val reason: String) : RuntimeSwitchResult

    /** Nothing newer to apply, or already on the bundled runtime. */
    public data class Unavailable(val reason: String) : RuntimeSwitchResult

    /** Failed to verify or activate the target runtime. */
    public data class Failed(val reason: String) : RuntimeSwitchResult
}
