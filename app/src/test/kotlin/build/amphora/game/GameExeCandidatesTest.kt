package build.amphora.game

import build.amphora.sdk.library.PeArch
import build.amphora.sdk.session.EndedSession
import build.amphora.sdk.session.SessionProblem
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GameExeCandidatesTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `scanDirectory ranks current, primary, localized, and utility executables while skipping noise`() = runTest {
        val root = temp.newFolder("MyGal")
        val startup = File(root, "Startup.exe").apply { writeBytes(ByteArray(128)) }
        val mainJp = File(root, "Game.exe").apply { writeBytes(ByteArray(1024)) }
        val mainChs = File(root, "Game_chs.exe").apply { writeBytes(ByteArray(2048)) }
        val config = File(root, "DoConfig.exe").apply { writeBytes(ByteArray(256)) }
        val jpConfig = File(root, "エンジン設定.exe").apply { writeBytes(ByteArray(256)) }
        File(root, "unins000.exe").writeBytes(ByteArray(512))
        File(root, "UnityCrashHandler64.exe").writeBytes(ByteArray(512))
        val redist = File(root, "_CommonRedist").apply { mkdirs() }
        File(redist, "vcredist_x64.exe").writeBytes(ByteArray(512))

        val items = GameExeScanner.scanDirectory(root, startup.canonicalPath) { PeArch.X86 }
        assertEquals(
            listOf("Startup.exe", "Game_chs.exe", "Game.exe", "DoConfig.exe", "エンジン設定.exe"),
            items.map { it.name },
        )
        assertTrue(items[0].isCurrent)
        assertEquals(ExeRole.Primary, items[1].role)
        assertEquals("CHS", items[1].languageTag)
        assertEquals(ExeRole.Primary, items[2].role)
        assertEquals(ExeRole.Utility, items[3].role)
        assertEquals(ExeRole.Utility, items[4].role)
        assertFalse(items.any { it.name == "unins000.exe" })
        assertFalse(items.any { it.name == "UnityCrashHandler64.exe" })
        assertFalse(items.any { it.name == "vcredist_x64.exe" })
    }

    @Test
    fun `classifyRole matches whole words, not substrings`() {
        assertEquals(ExeRole.Primary, GameExeScanner.classifyRole("Observer"))
        assertEquals(ExeRole.Primary, GameExeScanner.classifyRole("Toolbox Hero"))
        assertEquals(ExeRole.Utility, GameExeScanner.classifyRole("OpenRA.Server"))
        assertEquals(ExeRole.Utility, GameExeScanner.classifyRole("OpenRA.Utility"))
        assertEquals(ExeRole.Utility, GameExeScanner.classifyRole("GameConfig"))
        assertEquals(ExeRole.Utility, GameExeScanner.classifyRole("REDlauncher"))
        assertEquals(ExeRole.Utility, GameExeScanner.classifyRole("steamclient_loader_x64"))
        assertEquals(ExeRole.Utility, GameExeScanner.classifyRole("osu!install"))
    }

    @Test
    fun `an auxiliary run never suggests switching executables`() {
        val ended =
            EndedSession(
                id = "s1",
                title = "Game",
                gameId = "g1",
                startedAt = 0L,
                endedAt = 3_000L,
                reachedDesktop = true,
                logFile = File(temp.root, "s1.log"),
                problem = SessionProblem.AppCrash,
                auxiliary = true,
            )
        assertFalse(GameExeScanner.shouldSuggestExeSwitch(ended, otherCandidatesCount = 3))
    }

    @Test
    fun `shouldSuggestExeSwitch fires on quick exit or crash, but defers to MissingDll and MissingMono`() {
        val base =
            EndedSession(
                id = "s1",
                title = "Game",
                gameId = "g1",
                startedAt = 0L,
                endedAt = 3_000L,
                reachedDesktop = false,
                logFile = File(temp.root, "s1.log"),
                problem = null,
            )
        assertTrue(GameExeScanner.shouldSuggestExeSwitch(base, otherCandidatesCount = 2))
        assertFalse(GameExeScanner.shouldSuggestExeSwitch(base, otherCandidatesCount = 0))
        assertTrue(
            GameExeScanner.shouldSuggestExeSwitch(
                base.copy(reachedDesktop = true, endedAt = 4_000L),
                otherCandidatesCount = 1,
            ),
        )
        assertFalse(
            GameExeScanner.shouldSuggestExeSwitch(
                base.copy(reachedDesktop = true, endedAt = 60_000L),
                otherCandidatesCount = 2,
            ),
        )
        assertTrue(
            GameExeScanner.shouldSuggestExeSwitch(
                base.copy(reachedDesktop = true, endedAt = 60_000L, problem = SessionProblem.AppCrash),
                otherCandidatesCount = 1,
            ),
        )
        assertFalse(
            GameExeScanner.shouldSuggestExeSwitch(
                base.copy(problem = SessionProblem.MissingDll),
                otherCandidatesCount = 3,
            ),
        )
        assertFalse(
            GameExeScanner.shouldSuggestExeSwitch(
                base.copy(problem = SessionProblem.MissingMono),
                otherCandidatesCount = 3,
            ),
        )
    }
}
