package build.amphora.sdk.internal.session

import build.amphora.sdk.internal.AmphoraJson
import build.amphora.sdk.internal.AmphoraLog
import build.amphora.sdk.internal.io.readTextOrNull
import build.amphora.sdk.internal.io.writeTextAtomically
import build.amphora.sdk.session.LaunchEstimate
import build.amphora.sdk.session.LaunchStep
import java.io.File
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

/**
 * How long each part of a launch took on this device, for [LaunchEstimate]s: the last
 * [MAX_SAMPLES] measurements of every [Phase], device-wide and (for per-game phases) per game.
 * An estimate is the median of those samples, so one unusually slow launch does not move it much.
 *
 * App process only (the controller records preparation steps as they finish and the session's
 * boot when it is finalized), so there is a single writer; `sessions/launch-history.json` is
 * rewritten atomically.
 */
internal class LaunchHistory(private val file: File) {
    /** A part of a launch whose duration is recorded. */
    enum class Phase(val key: String, val defaultMs: Long, val perGame: Boolean) {
        /** Planning and the light preparation every launch does. */
        Base("base", 1_500L, perGame = false),

        /** [LaunchStep.Template]: once per installed runtime. */
        Template("template", 20_000L, perGame = false),

        /** [LaunchStep.Prefix]: once per game and runtime. */
        Prefix("prefix", 3_000L, perGame = false),

        /** [LaunchStep.Mono]. */
        Mono("mono", 10_000L, perGame = false),

        /** [LaunchStep.Shaders]: cloud pool sync and Fossilize replay. */
        Shaders("shaders", 5_000L, perGame = true),

        /** From [LaunchStep.Starting] to the session process starting its boot. */
        Handoff("handoff", 800L, perGame = false),

        /** From the session process starting to the game's first frame. */
        Boot("boot", 15_000L, perGame = true),
    }

    /** An expected duration, and whether it comes from this device's own measurements. */
    data class Guess(val ms: Long, val measured: Boolean)

    @Serializable
    private data class Stored(
        val device: Map<String, List<Long>> = emptyMap(),
        val games: Map<String, Map<String, List<Long>>> = emptyMap(),
    )

    private var loaded: Stored? = null

    /** The median of [phase]'s samples (the game's own first, then the device's), or its default. */
    @Synchronized
    fun guess(phase: Phase, gameId: String? = null): Guess {
        val stored = load()
        val own = if (phase.perGame && gameId != null) stored.games[gameId]?.get(phase.key) else null
        val samples = own?.takeIf { it.isNotEmpty() } ?: stored.device[phase.key].orEmpty()
        return median(samples)?.let { Guess(it, measured = true) } ?: Guess(phase.defaultMs, measured = false)
    }

    /** Adds a measurement of [phase]; implausible values are dropped. */
    @Synchronized
    fun record(phase: Phase, ms: Long, gameId: String? = null) {
        if (ms <= 0L || ms > MAX_SAMPLE_MS) return
        val stored = load()
        val device = stored.device + (phase.key to (stored.device[phase.key].orEmpty() + ms).takeLast(MAX_SAMPLES))
        val games =
            if (phase.perGame && gameId != null) {
                val game = stored.games[gameId].orEmpty()
                val updated = game + (phase.key to (game[phase.key].orEmpty() + ms).takeLast(MAX_SAMPLES))
                // Most recently updated last, so the oldest games are the ones dropped.
                (stored.games - gameId + (gameId to updated)).entries.toList().takeLast(MAX_GAMES)
                    .associate { it.key to it.value }
            } else {
                stored.games
            }
        val next = Stored(device, games)
        loaded = next
        try {
            writeTextAtomically(file, AmphoraJson.encodeToString(Stored.serializer(), next))
        } catch (e: IOException) {
            AmphoraLog.w("could not write launch history", e)
        }
    }

    private fun load(): Stored {
        loaded?.let { return it }
        val text = file.readTextOrNull()
        val stored =
            if (text == null) {
                Stored()
            } else {
                try {
                    AmphoraJson.decodeFromString(Stored.serializer(), text)
                } catch (_: SerializationException) {
                    Stored()
                } catch (_: IllegalArgumentException) {
                    Stored()
                }
            }
        loaded = stored
        return stored
    }

    companion object {
        const val MAX_SAMPLES = 5
        const val MAX_GAMES = 64
        const val MAX_SAMPLE_MS = 30 * 60 * 1000L

        fun median(samples: List<Long>): Long? {
            if (samples.isEmpty()) return null
            val sorted = samples.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
        }

        fun phaseOf(step: LaunchStep): Phase? = when (step) {
            LaunchStep.Planning -> Phase.Base
            LaunchStep.Template -> Phase.Template
            LaunchStep.Prefix -> Phase.Prefix
            LaunchStep.Mono -> Phase.Mono
            LaunchStep.Shaders -> Phase.Shaders
            LaunchStep.Starting -> null
        }
    }
}

/**
 * Follows one launch through its [LaunchStep]s: the steps it is expected to go through (those
 * seen so far, the current one, and the ones [predicted] still ahead), how long each one took,
 * and when the game's first frame is expected. The estimate is re-made at every step change and
 * otherwise left alone, so hosts can count it down and say "longer than usual" once it passes.
 */
internal class LaunchTracker(
    private val history: LaunchHistory,
    private val gameId: String?,
    predicted: List<LaunchStep>,
    startedAt: Long,
) {
    var steps: List<LaunchStep> = normalize(predicted + LaunchStep.Planning)
        private set
    private var current = LaunchStep.Planning
    private var currentSince = startedAt
    private val entered = linkedSetOf(LaunchStep.Planning)
    private val durations = mutableMapOf<LaunchStep, Long>()

    /** Moves to [step]; predicted steps it skipped over are dropped, unexpected ones added. */
    fun enter(step: LaunchStep, now: Long) {
        if (step == current) return
        durations[current] = (durations[current] ?: 0L) + (now - currentSince).coerceAtLeast(0L)
        entered += step
        steps = normalize(entered.toList() + steps.filter { it.ordinal > step.ordinal })
        current = step
        currentSince = now
    }

    /** When the game is expected to show its first frame, as of [now] (a step change). */
    fun estimate(now: Long): LaunchEstimate {
        val ahead = steps.filter { it.ordinal >= current.ordinal }.mapNotNull(LaunchHistory::phaseOf)
        val guesses =
            ahead.map { history.guess(it, gameId) } +
                history.guess(LaunchHistory.Phase.Handoff) +
                history.guess(LaunchHistory.Phase.Boot, gameId)
        return LaunchEstimate(
            since = now,
            remainingMs = guesses.sumOf { it.ms },
            measured = guesses.all { it.measured },
            firstLaunch = firstLaunch,
        )
    }

    /** What the session's boot screen continues with once preparation is done. */
    fun bootForecast(): BootForecast {
        val boot = history.guess(LaunchHistory.Phase.Boot, gameId)
        val handoff = history.guess(LaunchHistory.Phase.Handoff)
        return BootForecast(
            prepSteps = steps.filter { it != LaunchStep.Starting }.map { it.name },
            bootMs = boot.ms,
            measured = boot.measured && handoff.measured,
            firstLaunch = firstLaunch,
        )
    }

    /** Records every finished preparation step; called once preparation is done. */
    fun recordPreparation() {
        durations.forEach { (step, ms) ->
            LaunchHistory.phaseOf(step)?.let { history.record(it, ms, gameId) }
        }
    }

    private val firstLaunch: Boolean
        get() = LaunchStep.Template in steps || LaunchStep.Prefix in steps

    private fun normalize(list: List<LaunchStep>): List<LaunchStep> =
        (list + LaunchStep.Starting).distinct().sortedBy { it.ordinal }
}

/**
 * Handed to the session process in its [SessionSpec]: the preparation steps that ran (shown as
 * done on the boot screen, so it continues the host's step list), and how long the boot itself
 * is expected to take.
 */
@Serializable
internal data class BootForecast(
    /** [LaunchStep] names, in order. */
    val prepSteps: List<String> = emptyList(),
    /** Expected time from the session process starting to the game's first frame. */
    val bootMs: Long = 0L,
    /** [bootMs] came from this device's history, not defaults. */
    val measured: Boolean = false,
    /** The launch included one-time setup (Windows environment or the game's prefix). */
    val firstLaunch: Boolean = false,
)
