package build.amphora.sdk.internal.window

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RefreshRateVoteTest {
    private val galaxy120Hz = floatArrayOf(10f, 24f, 30f, 48f, 60f, 80f, 120f)
    private val phone90Hz = floatArrayOf(60f, 90f)
    private val ntsc120Hz = floatArrayOf(59.94f, 119.88f)

    @Test
    fun `integer divisors of 120 Hz vote for the cap`() {
        assertEquals(60f, layerFrameRateForCap(60, galaxy120Hz))
        assertEquals(40f, layerFrameRateForCap(40, galaxy120Hz))
        assertEquals(30f, layerFrameRateForCap(30, galaxy120Hz))
    }

    @Test
    fun `45 FPS on 120 Hz panel falls back to 120 Hz to avoid Android 15+ 40 Hz quantization`() {
        assertEquals(120f, layerFrameRateForCap(45, galaxy120Hz))
    }

    @Test
    fun `45 FPS on 90 Hz panel votes for 45 Hz`() {
        assertEquals(45f, layerFrameRateForCap(45, phone90Hz))
    }

    @Test
    fun `NTSC refresh rates snap 30 and 60 caps to the exact divisors`() {
        assertEquals(59.94f, layerFrameRateForCap(60, ntsc120Hz))
        assertEquals(29.97f, layerFrameRateForCap(30, ntsc120Hz))
    }

    @Test
    fun `a cap near a supported rate votes that rate, never a rate the panel lacks`() {
        assertEquals(60f, layerFrameRateForCap(61, galaxy120Hz))
        assertEquals(59.94f, layerFrameRateForCap(61, ntsc120Hz))
        assertEquals(59.94f, layerFrameRateForCap(59, ntsc120Hz))
    }

    @Test
    fun `uncapped votes for fastest mode and empty modes falls back safely`() {
        assertEquals(120f, layerFrameRateForCap(null, galaxy120Hz))
        assertEquals(45f, layerFrameRateForCap(45, FloatArray(0)))
        assertNull(layerFrameRateForCap(null, FloatArray(0)))
    }

    @Test
    fun `non-finite and non-positive modes are ignored`() {
        assertEquals(60f, layerFrameRateForCap(60, floatArrayOf(Float.NaN, 60f, 120f)))
        assertEquals(120f, layerFrameRateForCap(null, floatArrayOf(Float.NaN, 120f, Float.POSITIVE_INFINITY)))
        assertEquals(120f, layerFrameRateForCap(45, floatArrayOf(-120f, 0f, 120f)))
        assertEquals(60f, layerFrameRateForCap(60, floatArrayOf(0f)))
        assertEquals(30f, layerFrameRateForCap(30, floatArrayOf(Float.NaN)))
        assertNull(layerFrameRateForCap(null, floatArrayOf(0f, -60f, Float.NaN)))
    }

    @Test
    fun `the 2 percent tolerance is relative to the cap`() {
        // 30 on 61 Hz: the divisor 30.5 is 1.7% off the cap, though the ratio 2.033 is 0.033 from 2.
        assertEquals(30.5f, layerFrameRateForCap(30, floatArrayOf(61f)))
        // 30 on 62 Hz: the divisor 31 is 3.3% off the cap.
        assertEquals(62f, layerFrameRateForCap(30, floatArrayOf(62f)))
        // 30 on 89 Hz: the divisor 29.67 is 1.1% off the cap, though the ratio 2.967 is 0.033 from 3.
        assertEquals(89f / 3, layerFrameRateForCap(30, floatArrayOf(89f)))
    }
}
