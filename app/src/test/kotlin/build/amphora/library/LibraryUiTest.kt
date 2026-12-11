package build.amphora.library

import build.amphora.sdk.engine.RuntimeState
import build.amphora.sdk.library.Game
import build.amphora.sdk.library.PeArch
import build.amphora.sdk.session.SessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryUiTest {
    private fun game(id: String, title: String, played: Long? = null, seconds: Long = 0) = Game(
        id = id,
        title = title,
        exePath = "/sdcard/Games/$id/game.exe",
        exeSha256 = id,
        exeSize = 1L,
        arch = PeArch.X64,
        addedAt = 1L,
        lastPlayedAt = played,
        playSeconds = seconds,
    )

    private val games = listOf(
        game("a", "Hollow Knight", played = 300, seconds = 60),
        game("b", "Heaven Benchmark", played = 200, seconds = 600),
        game("c", "Celeste", played = 100, seconds = 6_000),
    )

    private fun ui(query: String = "", sort: LibrarySort = LibrarySort.Recent) =
        LibraryUi(games, sort, RuntimeState.Checking, SessionState.Idle(null), null, query = query)

    @Test
    fun `search matches titles case-insensitively across the whole library, hero included`() {
        val ui = ui(query = "  h ")
        assertTrue(ui.searching)
        assertEquals(listOf("a", "b"), ui.matches.map { it.id })
    }

    @Test
    fun `search results follow the chosen sort`() {
        assertEquals(listOf("b", "a"), ui(query = "h", sort = LibrarySort.Playtime).matches.map { it.id })
        assertEquals(listOf("b", "a"), ui(query = "h", sort = LibrarySort.Name).matches.map { it.id })
    }

    @Test
    fun `without a query the hero is spotlighted and the rest is sorted`() {
        val ui = ui(sort = LibrarySort.Name)
        assertFalse(ui.searching)
        assertEquals("a", ui.hero?.id)
        assertEquals(listOf("c", "b"), ui.rest.map { it.id })
    }
}
