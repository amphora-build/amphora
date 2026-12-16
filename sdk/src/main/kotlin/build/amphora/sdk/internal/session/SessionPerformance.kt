package build.amphora.sdk.internal.session

import android.app.GameManager
import android.app.GameState
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.PowerManager
import androidx.annotation.RequiresApi
import build.amphora.sdk.internal.AmphoraLog
import java.util.Locale

/**
 * Android-sanctioned performance & thermal coordinator for a `:wine` session:
 * - Signals [GameManager.setGameState] (Android 13+) across lifecycle transitions (`Loading` during
 *   prefix/shader warmup and boot → `Playing` once the game window settles → `Paused`/`Idle` when
 *   backgrounded via `SIGSTOP` or exited), so PowerHAL and OEM game engines boost loading and
 *   release boost cleanly when suspended.
 * - Observes [PowerManager.OnThermalStatusChangedListener] and rate-limited
 *   [PowerManager.getThermalHeadroom] forecasts (Android 11+) so the HUD and session log surface
 *   real SoC thermal throttling before frame drops become mysterious.
 *
 * Note: Android's `PerformanceHintManager.createHintSession(tids)` strictly requires every TID to
 * belong to the calling process's TGID (`:wine` JVM), so it cannot govern threads inside child
 * `game.exe` processes (and `game.exe` must never load `libandroid.so`, invariant H6). Rather than
 * feeding fake frame-interval timings for `:wine`'s idle UI thread, we use UID-wide [GameManager]
 * and SoC-wide [PowerManager] APIs.
 */
internal class SessionPerformance(
    context: Context,
    private val log: (String) -> Unit,
    private val onThermalChanged: (status: Int) -> Unit = {},
) {
    private val appContext: Context = context.applicationContext
    private val powerManager: PowerManager? = appContext.getSystemService(PowerManager::class.java)
    private var started = false
    private var currentState: State? = null

    @Volatile
    private var lastThermalStatus: Int = PowerManager.THERMAL_STATUS_NONE
    private var peakThermalStatus: Int = PowerManager.THERMAL_STATUS_NONE
    private var lastHeadroomPollNs: Long = 0L

    /** Most recent SoC thermal status observed via [PowerManager]. */
    val thermalStatus: Int get() = lastThermalStatus

    private val thermalListener =
        PowerManager.OnThermalStatusChangedListener { status ->
            handleThermalStatus(status)
        }

    enum class State { Loading, Playing, Paused }

    fun start() {
        if (started) return
        started = true
        val mode = gameMode(appContext)
        if (appContext.applicationInfo.category != ApplicationInfo.CATEGORY_GAME) {
            log(
                "performance: warning host android:appCategory is not \"game\" " +
                    "(GameManager.setGameState and OEM high-refresh boosts may be ignored)",
            )
        }
        val initialStatus = runCatching { powerManager?.currentThermalStatus }.getOrNull()
            ?: PowerManager.THERMAL_STATUS_NONE
        lastThermalStatus = initialStatus
        peakThermalStatus = initialStatus
        val headroom = sampleHeadroom(force = true)
        log(
            "performance: gameMode=${gameModeName(mode)} thermal=${thermalStatusName(initialStatus)} " +
                "headroom=${formatHeadroom(headroom)}",
        )
        onThermalChanged(initialStatus)
        runCatching { powerManager?.addThermalStatusListener(thermalListener) }
            .onFailure { AmphoraLog.w("addThermalStatusListener failed", it) }
        setState(State.Loading)
    }

    fun setLoading() {
        setState(State.Loading)
    }

    fun setPlaying() {
        setState(State.Playing)
    }

    fun setPaused() {
        setState(State.Paused)
    }

    /** Rate-limited predictive thermal headroom check (at most once every 10 s per Android guidance). */
    fun pollHeadroom() {
        if (!started) return
        val headroom = sampleHeadroom(force = false) ?: return
        if (headroom >= HEADROOM_WARN_THRESHOLD) {
            log(
                "thermal: headroom=${formatHeadroom(headroom)} " +
                    "status=${thermalStatusName(lastThermalStatus)}",
            )
        }
    }

    fun close() {
        if (!started) return
        started = false
        runCatching { powerManager?.removeThermalStatusListener(thermalListener) }
            .onFailure { AmphoraLog.w("removeThermalStatusListener failed", it) }
        if (peakThermalStatus > PowerManager.THERMAL_STATUS_NONE) {
            log("thermal: peak=${thermalStatusName(peakThermalStatus)}")
        }
        setState(State.Paused)
    }

    private fun setState(state: State) {
        if (currentState == state) return
        currentState = state
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            applyGameStateApi33(appContext, state)
        }
    }

    private fun handleThermalStatus(status: Int) {
        if (status > peakThermalStatus) peakThermalStatus = status
        if (status == lastThermalStatus) return
        val prev = lastThermalStatus
        lastThermalStatus = status
        val headroom = sampleHeadroom(force = false)
        log(
            "thermal: ${thermalStatusName(prev)} -> ${thermalStatusName(status)} " +
                "(headroom=${formatHeadroom(headroom)})",
        )
        onThermalChanged(status)
    }

    private fun sampleHeadroom(force: Boolean): Float? {
        val pm = powerManager ?: return null
        val now = System.nanoTime()
        if (!force && lastHeadroomPollNs > 0L && now - lastHeadroomPollNs < HEADROOM_MIN_INTERVAL_NS) {
            return null
        }
        lastHeadroomPollNs = now
        val v = runCatching { pm.getThermalHeadroom(HEADROOM_FORECAST_SECONDS) }.getOrNull() ?: return null
        return v.takeIf { it.isFinite() && it >= 0f }
    }

    companion object {
        private const val HEADROOM_FORECAST_SECONDS = 10
        private const val HEADROOM_MIN_INTERVAL_NS = 10_000_000_000L
        private const val HEADROOM_WARN_THRESHOLD = 0.85f

        /** Returns Android's active [GameManager] mode (`STANDARD`, `PERFORMANCE`, `BATTERY`, or `UNSUPPORTED`). */
        fun gameMode(context: Context?): Int {
            val mgr = context?.getSystemService(GameManager::class.java) ?: return GameManager.GAME_MODE_UNSUPPORTED
            return runCatching { mgr.gameMode }.getOrDefault(GameManager.GAME_MODE_UNSUPPORTED)
        }

        /** Signals pre-launch loading boost (prefix / Fossilize shader replay) on Android 13+. */
        fun setLoadingHint(context: Context?, loading: Boolean) {
            val app = context?.applicationContext ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                applyGameStateApi33(app, if (loading) State.Loading else State.Paused)
            }
        }

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        private fun applyGameStateApi33(context: Context, state: State) {
            val mgr = context.getSystemService(GameManager::class.java) ?: return
            val gameState =
                when (state) {
                    State.Loading -> GameState(true, GameState.MODE_GAMEPLAY_INTERRUPTIBLE)
                    State.Playing -> GameState(false, GameState.MODE_GAMEPLAY_INTERRUPTIBLE)
                    State.Paused -> GameState(false, GameState.MODE_NONE)
                }
            runCatching { mgr.setGameState(gameState) }
                .onFailure { AmphoraLog.w("GameManager.setGameState($state) failed", it) }
        }

        internal fun gameModeName(mode: Int): String = when (mode) {
            GameManager.GAME_MODE_STANDARD -> "STANDARD"
            GameManager.GAME_MODE_PERFORMANCE -> "PERFORMANCE"
            GameManager.GAME_MODE_BATTERY -> "BATTERY"
            else -> "UNSUPPORTED"
        }

        internal fun thermalStatusName(status: Int): String = when (status) {
            PowerManager.THERMAL_STATUS_NONE -> "NONE"
            PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
            PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
            PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
            PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
            else -> "UNKNOWN($status)"
        }

        private fun formatHeadroom(headroom: Float?): String =
            if (headroom == null) "na" else String.format(Locale.US, "%.2f", headroom)
    }
}
