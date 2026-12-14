package build.amphora.sdk.internal.session

import build.amphora.sdk.session.LaunchStep
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchHistoryTest {
    private fun tempFile(): File = File(Files.createTempDirectory("launch-history").toFile(), "launch-history.json")

    @Test
    fun `defaults until measured, then the median of the last samples`() {
        val history = LaunchHistory(tempFile())
        assertEquals(
            LaunchHistory.Guess(LaunchHistory.Phase.Template.defaultMs, false),
            history.guess(LaunchHistory.Phase.Template),
        )
        listOf(9_000L, 30_000L, 10_000L).forEach { history.record(LaunchHistory.Phase.Template, it) }
        assertEquals(LaunchHistory.Guess(10_000L, true), history.guess(LaunchHistory.Phase.Template))
        // Only the last MAX_SAMPLES count.
        repeat(LaunchHistory.MAX_SAMPLES) { history.record(LaunchHistory.Phase.Template, 4_000L) }
        assertEquals(4_000L, history.guess(LaunchHistory.Phase.Template).ms)
    }

    @Test
    fun `per-game phases prefer the game's own samples and fall back to the device's`() {
        val history = LaunchHistory(tempFile())
        history.record(LaunchHistory.Phase.Boot, 20_000L, "a")
        history.record(LaunchHistory.Phase.Boot, 6_000L, "b")
        assertEquals(20_000L, history.guess(LaunchHistory.Phase.Boot, "a").ms)
        assertEquals(6_000L, history.guess(LaunchHistory.Phase.Boot, "b").ms)
        // A game never launched gets the device-wide median, still measured on this device.
        assertEquals(LaunchHistory.Guess(13_000L, true), history.guess(LaunchHistory.Phase.Boot, "c"))
    }

    @Test
    fun `history survives a new instance and drops implausible samples`() {
        val file = tempFile()
        LaunchHistory(file).apply {
            record(LaunchHistory.Phase.Prefix, 2_500L)
            record(LaunchHistory.Phase.Prefix, 0L)
            record(LaunchHistory.Phase.Prefix, LaunchHistory.MAX_SAMPLE_MS + 1)
        }
        assertEquals(LaunchHistory.Guess(2_500L, true), LaunchHistory(file).guess(LaunchHistory.Phase.Prefix))
        file.writeText("not json")
        assertFalse(LaunchHistory(file).guess(LaunchHistory.Phase.Prefix).measured)
    }

    @Test
    fun `tracker adds unexpected steps, drops skipped ones, and re-estimates at each step`() {
        val history = LaunchHistory(tempFile())
        val tracker = LaunchTracker(history, "g", listOf(LaunchStep.Template, LaunchStep.Prefix), startedAt = 0L)
        assertEquals(
            listOf(LaunchStep.Planning, LaunchStep.Template, LaunchStep.Prefix, LaunchStep.Starting),
            tracker.steps,
        )
        val first = tracker.estimate(0L)
        assertTrue(first.firstLaunch)
        assertFalse(first.measured)
        val p = LaunchHistory.Phase.entries.associateWith { it.defaultMs }
        assertEquals(
            p.getValue(LaunchHistory.Phase.Base) + p.getValue(LaunchHistory.Phase.Template) +
                p.getValue(LaunchHistory.Phase.Prefix) + p.getValue(LaunchHistory.Phase.Handoff) +
                p.getValue(LaunchHistory.Phase.Boot),
            first.remainingMs,
        )

        // The template turned out to exist; shaders were not predicted.
        tracker.enter(LaunchStep.Prefix, 1_000L)
        tracker.enter(LaunchStep.Shaders, 3_000L)
        tracker.enter(LaunchStep.Shaders, 3_500L)
        assertEquals(
            listOf(LaunchStep.Planning, LaunchStep.Prefix, LaunchStep.Shaders, LaunchStep.Starting),
            tracker.steps,
        )
        val later = tracker.estimate(3_000L)
        assertEquals(3_000L, later.since)
        assertEquals(
            p.getValue(LaunchHistory.Phase.Shaders) + p.getValue(LaunchHistory.Phase.Handoff) +
                p.getValue(LaunchHistory.Phase.Boot),
            later.remainingMs,
        )

        tracker.enter(LaunchStep.Starting, 7_000L)
        tracker.recordPreparation()
        assertEquals(LaunchHistory.Guess(1_000L, true), history.guess(LaunchHistory.Phase.Base))
        assertEquals(LaunchHistory.Guess(2_000L, true), history.guess(LaunchHistory.Phase.Prefix))
        assertEquals(LaunchHistory.Guess(4_000L, true), history.guess(LaunchHistory.Phase.Shaders, "g"))
        assertFalse(history.guess(LaunchHistory.Phase.Template).measured)

        val boot = tracker.bootForecast()
        assertEquals(listOf("Planning", "Prefix", "Shaders"), boot.prepSteps)
        assertEquals(LaunchHistory.Phase.Boot.defaultMs, boot.bootMs)
        assertTrue(boot.firstLaunch)
        assertFalse(boot.measured)
    }
}
