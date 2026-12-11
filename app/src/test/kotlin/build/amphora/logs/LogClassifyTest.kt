package build.amphora.logs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class LogClassifyTest {
    private val first = listOf("amphora: boot", "0024:err:module:load failed", "plain")

    @Test
    fun `classifies every line with its index`() {
        val entries = classify(first, null)
        assertEquals(listOf(0, 1, 2), entries.map { it.index })
        assertEquals(listOf(LineKind.Amphora, LineKind.Error, LineKind.Other), entries.map { it.kind })
    }

    @Test
    fun `an appended re-read keeps the classified prefix`() {
        val previous = LogText(first, truncated = false, bytes = 10)
        val grown = first + "0024:warn:d3d:slow"
        val entries = classify(grown, previous)
        assertEquals(4, entries.size)
        assertSame(previous.entries[1], entries[1])
        assertEquals(LogLine(3, "0024:warn:d3d:slow", LineKind.Warning), entries[3])
    }

    @Test
    fun `a shifted tail window is classified afresh`() {
        val previous = LogText(first, truncated = true, bytes = 10)
        val shifted = first.drop(1) + "fixme: 0024:fixme:x"
        val entries = classify(shifted, previous)
        assertEquals(shifted, entries.map { it.text })
        assertEquals(listOf(0, 1, 2), entries.map { it.index })
    }
}
