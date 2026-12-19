package build.amphora.sdk.internal.session

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FramePacingTrackerTest {
    private fun FramePacingTracker.presents(startNs: Long, count: Int, intervalNs: Long): Long {
        var ts = startNs
        repeat(count) {
            recordPresent(ts)
            ts += intervalNs
        }
        return ts - intervalNs
    }

    @Test
    fun `steady 60 fps yields 16_67 ms percentiles, zero jitter and skips warmup`() {
        val tracker = FramePacingTracker(warmupFrames = 30)
        tracker.presents(1_000_000_000L, 601, 16_666_667L)
        val s = tracker.summary()!!
        assertEquals(570, s.frames)
        assertEquals(60f, s.avgFps, 0.01f)
        assertEquals(60f, s.onePercentLowFps, 0.01f)
        assertEquals(16.667f, s.p50Ms, 0.001f)
        assertEquals(16.667f, s.p95Ms, 0.001f)
        assertEquals(16.667f, s.p99Ms, 0.001f)
        assertEquals(0f, s.jitterP95Ms!!, 0.001f)
        assertEquals(9.5f, s.windowS, 0.01f)
        assertNull(s.avgWatts)
        assertEquals(0, s.powerSamples)
    }

    @Test
    fun `nearest-rank percentiles and 1 percent low over a known distribution`() {
        val tracker = FramePacingTracker(warmupFrames = 0)
        var ts = 0L
        tracker.recordPresent(ts)
        for (ms in 1..100) {
            ts += ms * 1_000_000L
            tracker.recordPresent(ts)
        }
        val s = tracker.summary()!!
        assertEquals(100, s.frames)
        assertEquals(50f, s.p50Ms, 0.0001f)
        assertEquals(95f, s.p95Ms, 0.0001f)
        assertEquals(99f, s.p99Ms, 0.0001f)
        assertEquals(10f, s.onePercentLowFps, 0.0001f)
        assertEquals(100 * 1000f / 5050f, s.avgFps, 0.001f)
        assertEquals(1f, s.jitterP95Ms!!, 0.0001f)
    }

    @Test
    fun `alternating intervals report their difference as jitter`() {
        val tracker = FramePacingTracker(warmupFrames = 0)
        var ts = 0L
        tracker.recordPresent(ts)
        repeat(200) { i ->
            ts += if (i % 2 == 0) 10_000_000L else 20_000_000L
            tracker.recordPresent(ts)
        }
        val s = tracker.summary()!!
        assertEquals(200, s.frames)
        assertEquals(10f, s.jitterP95Ms!!, 0.0001f)
        assertEquals(20f, s.p95Ms, 0.0001f)
        assertEquals(15f, 1000f / s.avgFps, 0.001f)
    }

    @Test
    fun `pauses over 500 ms are dropped and break the jitter chain`() {
        val tracker = FramePacingTracker(warmupFrames = 0)
        val end = tracker.presents(0L, 50, 10_000_000L)
        tracker.presents(end + 2_000_000_000L, 50, 30_000_000L)
        val s = tracker.summary()!!
        assertEquals(98, s.frames)
        assertTrue("no 2 s interval", s.p99Ms < 31f)
        // No jitter value spans the pause: 10 -> 30 ms would be 20.
        assertEquals(0f, s.jitterP95Ms!!, 0.0001f)
    }

    @Test
    fun `900 ms gap is visible without distorting steady frame statistics`() {
        val tracker = FramePacingTracker(warmupFrames = 0)
        val end = tracker.presents(0L, 61, 16_000_000L)
        tracker.recordPresent(end + 900_000_000L)
        val summary = tracker.summary()!!
        assertEquals(60, summary.frames)
        assertEquals(16f, summary.p99Ms, 0f)
        assertEquals(62.5f, summary.onePercentLowFps, 0f)
        assertEquals(900f, summary.maxStallMs, 0f)
        assertEquals(1, summary.stalls500ms)
        tracker.recordPresent(end + 950_000_000L)
        tracker.recordPresent(end + 1_050_000_000L)
        assertEquals(3, tracker.summary()!!.stutters50ms)
        assertEquals(2, tracker.summary()!!.stutters100ms)
        tracker.breakContinuity()
        tracker.presents(end + 30_000_000_000L, 61, 16_000_000L)
        assertEquals(0, tracker.summary()!!.stalls500ms)
    }

    @Test
    fun `non-increasing timestamps are ignored`() {
        val tracker = FramePacingTracker(warmupFrames = 0)
        val end = tracker.presents(0L, 40, 10_000_000L)
        tracker.recordPresent(end)
        tracker.recordPresent(end - 5_000_000L)
        tracker.recordPresent(end + 10_000_000L)
        val s = tracker.summary()!!
        assertEquals(40, s.frames)
        assertEquals(10f, s.p99Ms, 0.0001f)
    }

    @Test
    fun `fewer than the minimum frames yields no summary`() {
        val tracker = FramePacingTracker(warmupFrames = 0)
        assertNull(tracker.summary())
        tracker.presents(0L, 30, 16_000_000L)
        assertNull(tracker.summary(minFrames = 30))
        tracker.recordPresent(30 * 16_000_000L)
        assertEquals(30, tracker.summary(minFrames = 30)!!.frames)
    }

    @Test
    fun `only the most recent window is summarized`() {
        val tracker = FramePacingTracker(windowNs = 1_000_000_000L, warmupFrames = 0)
        // 5 s of slow loading-screen frames, then 2 s of steady 100 fps.
        val end = tracker.presents(0L, 51, 100_000_000L)
        tracker.presents(end + 10_000_000L, 200, 10_000_000L)
        val s = tracker.summary()!!
        assertEquals(101, s.frames)
        assertEquals(10f, s.p99Ms, 0.0001f)
        assertEquals(100f, s.avgFps, 0.01f)
    }

    @Test
    fun `ring capacity bounds the summarized intervals`() {
        val tracker = FramePacingTracker(capacity = 64, warmupFrames = 0)
        tracker.presents(0L, 1_000, 10_000_000L)
        assertEquals(64, tracker.summary()!!.frames)
    }

    @Test
    fun `a full drain batch does not measure an interval across lost presents`() {
        val tracker = FramePacingTracker(warmupFrames = 0)
        val buf = LongArray(4)
        tracker.presents(0L, 40, 10_000_000L)
        // The upstream ring overflowed: the next batch fills the buffer, starting 1 s later.
        for (i in buf.indices) buf[i] = 1_390_000_000L + i * 10_000_000L
        tracker.recordPresents(buf, buf.size)
        val s = tracker.summary()!!
        assertEquals(42, s.frames)
        assertEquals(10f, s.p99Ms, 0.0001f)
        // A partial batch is contiguous with the previous one.
        tracker.recordPresents(longArrayOf(1_440_000_000L, 1_450_000_000L, 0L, 0L), 2)
        val after = tracker.summary()!!
        assertEquals(44, after.frames)
        assertEquals(20f, after.p99Ms, 0.0001f)
    }

    @Test
    fun `breakContinuity starts a new run`() {
        val tracker = FramePacingTracker(warmupFrames = 0)
        val end = tracker.presents(0L, 40, 10_000_000L)
        tracker.breakContinuity()
        tracker.presents(end + 300_000_000L, 10, 10_000_000L)
        val s = tracker.summary()!!
        assertEquals(48, s.frames)
        assertEquals(10f, s.p99Ms, 0.0001f)
    }

    @Test
    fun `battery samples in the window give average watts and start and end temperatures`() {
        val tracker = FramePacingTracker(windowNs = 2_000_000_000L, warmupFrames = 0)
        tracker.recordBattery(0L, 9.0f, 30.0f, onAc = false)
        tracker.presents(0L, 301, 10_000_000L)
        tracker.recordBattery(1_500_000_000L, 4.0f, 35.5f, onAc = false)
        tracker.recordBattery(2_000_000_000L, null, null, onAc = false)
        tracker.recordBattery(2_500_000_000L, 6.0f, 37.0f, onAc = false)
        val s = tracker.summary()!!
        assertEquals(201, s.frames)
        assertEquals(5.0f, s.avgWatts!!, 0.0001f)
        assertEquals(2, s.powerSamples)
        assertEquals(35.5f, s.tempStartC!!, 0.0001f)
        assertEquals(37.0f, s.tempEndC!!, 0.0001f)
        assertFalse(s.onAc)
    }

    @Test
    fun `log line is structured and marks missing telemetry as na`() {
        val tracker = FramePacingTracker(warmupFrames = 0)
        tracker.presents(0L, 61, 16_666_667L)
        tracker.recordBattery(500_000_000L, null, 41.2f, onAc = true)
        val line = tracker.summary()!!.toLogLine()
        assertEquals(
            "pacing frames=60 windowS=1.0 avgFps=60.0 low1Fps=60.0 p50Ms=16.67 p95Ms=16.67 p99Ms=16.67 " +
                "jitterP95Ms=0.00 avgWatts=na powerSamples=0 onAc=true tempStartC=41.2 tempEndC=41.2 " +
                "stutters50ms=0 stutters100ms=0 stalls500ms=0 maxStallMs=0.00",
            line,
        )
    }

    @Test
    fun `version changes only when something is recorded`() {
        val tracker = FramePacingTracker(warmupFrames = 0)
        val v0 = tracker.version
        tracker.recordPresent(0L)
        assertEquals(v0, tracker.version)
        tracker.recordPresent(10_000_000L)
        assertTrue(tracker.version > v0)
        val v1 = tracker.version
        tracker.recordBattery(0L, null, null, onAc = false)
        assertTrue(tracker.version > v1)
        assertEquals(10_000_000L, tracker.lastPresentNs)
        assertEquals(2L, tracker.totalPresents)
    }

    @Test
    fun `totalPresents counts warmup and post-gap frames even when summary is null`() {
        val tracker = FramePacingTracker(warmupFrames = 30, maxGapNs = 500_000_000L)
        tracker.recordPresent(100_000_000L)
        tracker.recordPresent(116_000_000L)
        // Non-monotonic timestamp is ignored.
        tracker.recordPresent(116_000_000L)
        tracker.recordPresent(110_000_000L)
        // Post-gap frame (>500ms) still counts as a present.
        tracker.recordPresent(900_000_000L)
        assertNull(tracker.summary())
        assertEquals(3L, tracker.totalPresents)
    }

    @Test
    fun `matches shared python golden pacing vectors`() {
        val candidates =
            listOf(
                File("tools/device/frame_pacing_golden.json"),
                File("../tools/device/frame_pacing_golden.json"),
            )
        val goldenFile = candidates.firstOrNull { it.isFile }
            ?: error("Missing shared fixture tools/device/frame_pacing_golden.json (cwd=${File(".").absolutePath})")
        val root = Json.parseToJsonElement(goldenFile.readText()).jsonObject
        val maxGapNs = root["maxGapNs"]!!.jsonPrimitive.long
        for (caseEl in root["cases"]!!.jsonArray) {
            val c = caseEl.jsonObject
            val name = c["name"]!!.jsonPrimitive.content
            val tracker = FramePacingTracker(warmupFrames = 0, maxGapNs = maxGapNs)
            val runs = c["runs"]!!.jsonArray
            for ((idx, runEl) in runs.withIndex()) {
                if (idx > 0) tracker.breakContinuity()
                for (tsEl in runEl.jsonArray) {
                    tracker.recordPresent(tsEl.jsonPrimitive.long)
                }
            }
            val s = tracker.summary(minFrames = 1) ?: error("No summary for golden case $name")
            val exp = c["expected"]!!.jsonObject
            assertEquals("$name frames", exp["frames"]!!.jsonPrimitive.int, s.frames)
            assertEquals("$name avgFps", exp["avgFps"]!!.jsonPrimitive.double.toFloat(), s.avgFps, 0.02f)
            assertEquals("$name low1Fps", exp["low1Fps"]!!.jsonPrimitive.double.toFloat(), s.onePercentLowFps, 0.02f)
            assertEquals("$name p50Ms", exp["p50Ms"]!!.jsonPrimitive.double.toFloat(), s.p50Ms, 0.01f)
            assertEquals("$name p95Ms", exp["p95Ms"]!!.jsonPrimitive.double.toFloat(), s.p95Ms, 0.01f)
            assertEquals("$name p99Ms", exp["p99Ms"]!!.jsonPrimitive.double.toFloat(), s.p99Ms, 0.01f)
            assertEquals(
                "$name jitterP95Ms",
                exp["jitterP95Ms"]!!.jsonPrimitive.double.toFloat(),
                s.jitterP95Ms!!,
                0.01f,
            )
            assertEquals("$name stutters50ms", exp["stutters50ms"]!!.jsonPrimitive.int, s.stutters50ms)
            assertEquals("$name stutters100ms", exp["stutters100ms"]!!.jsonPrimitive.int, s.stutters100ms)
            assertEquals("$name stalls500ms", exp["stalls500ms"]!!.jsonPrimitive.int, s.stalls500ms)
            assertEquals("$name maxStallMs", exp["maxStallMs"]!!.jsonPrimitive.double.toFloat(), s.maxStallMs, 0.01f)
        }
    }
}
