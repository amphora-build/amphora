package build.amphora.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class LaunchEtaTest {
    @Test
    fun `measured estimates count down and never below zero`() {
        assertEquals(LaunchEtaPhrase.Left(25), launchEtaPhrase(0L, 24_200L, true, false, now = 0L))
        assertEquals(LaunchEtaPhrase.Left(8), launchEtaPhrase(0L, 24_200L, true, false, now = 16_500L))
        assertEquals(LaunchEtaPhrase.Almost, launchEtaPhrase(0L, 24_200L, true, false, now = 20_000L))
        assertEquals(LaunchEtaPhrase.Over(true), launchEtaPhrase(0L, 24_200L, true, false, now = 24_200L))
        assertEquals(LaunchEtaPhrase.Over(true), launchEtaPhrase(0L, 24_200L, true, false, now = 90_000L))
    }

    @Test
    fun `defaults are phrased as usual durations`() {
        assertEquals(LaunchEtaPhrase.Usual(30, true), launchEtaPhrase(0L, 27_000L, false, true, now = 10_000L))
        assertEquals(LaunchEtaPhrase.Usual(15, false), launchEtaPhrase(0L, 15_000L, false, false, now = 0L))
        assertEquals(LaunchEtaPhrase.Over(false), launchEtaPhrase(0L, 15_000L, false, false, now = 15_001L))
    }

    @Test
    fun `rounding is exact up to ten seconds, then in five second steps`() {
        assertEquals(1, roundEtaSeconds(0L))
        assertEquals(7, roundEtaSeconds(6_100L))
        assertEquals(10, roundEtaSeconds(10_000L))
        assertEquals(15, roundEtaSeconds(10_001L))
        assertEquals(60, roundEtaSeconds(57_000L))
    }
}
