package build.amphora

import android.content.Intent
import build.amphora.sdk.library.Game
import build.amphora.sdk.library.PeArch
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExternalLaunchTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun parseRawPrefersActionGameIdOverExePath() {
        val req =
            ExternalLaunch.parseRaw(
                action = ExternalLaunch.ACTION_LAUNCH_GAME,
                gameId = "abc123",
                exePath = "/sdcard/Game/game.exe",
                uriQueryId = null,
                uriQueryExe = null,
            )
        assertEquals(ExternalLaunchRequest.ByGameId("abc123"), req)
    }

    @Test
    fun parseRawFallsBackToExePathAndUriQueryIdOnly() {
        assertEquals(
            ExternalLaunchRequest.ByExePath("/sdcard/Games/demo.exe"),
            ExternalLaunch.parseRaw(
                action = ExternalLaunch.ACTION_LAUNCH_GAME,
                gameId = "  ",
                exePath = "/sdcard/Games/demo.exe",
                uriQueryId = null,
                uriQueryExe = null,
            ),
        )
        assertEquals(
            ExternalLaunchRequest.ByGameId("g42"),
            ExternalLaunch.parseRaw(
                action = "android.intent.action.VIEW",
                gameId = null,
                exePath = null,
                uriQueryId = "g42",
                uriQueryExe = null,
            ),
        )
        // URI exe= queries are rejected to prevent drive-by execution of arbitrary executables.
        assertNull(
            ExternalLaunch.parseRaw(
                action = "android.intent.action.VIEW",
                gameId = null,
                exePath = null,
                uriQueryId = null,
                uriQueryExe = "/sdcard/Download/evil.exe",
            ),
        )
        assertNull(ExternalLaunch.parseRaw("android.intent.action.MAIN", null, null, null, null))
    }

    @Test
    fun isInsidePrivateAppDirDetectsInternalPathsAndAllowsExternalStorage() {
        val privateRoot = tmp.newFolder("app-data")
        val externalRoot = tmp.newFolder("sdcard-games")
        val internalExe = File(privateRoot, "files/staging/payload.exe").apply {
            parentFile!!.mkdirs()
            writeText("x")
        }
        val externalExe = File(externalRoot, "Game/game.exe").apply {
            parentFile!!.mkdirs()
            writeText("x")
        }
        assertTrue(ExternalLaunch.isInsidePrivateAppDir(internalExe, listOf(privateRoot)))
        assertFalse(ExternalLaunch.isInsidePrivateAppDir(externalExe, listOf(privateRoot)))
    }

    @Test
    fun shouldIgnoreIntentBlocksHistoryAndRestoredState() {
        assertTrue(ExternalLaunch.shouldIgnoreIntent(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY, hasSavedState = false))
        assertTrue(ExternalLaunch.shouldIgnoreIntent(0, hasSavedState = true))
        assertFalse(ExternalLaunch.shouldIgnoreIntent(Intent.FLAG_ACTIVITY_NEW_TASK, hasSavedState = false))
    }

    @Test
    fun findGameByCanonicalExePathMatchesAcrossSymlinkedPaths() {
        val realDir = tmp.newFolder("real-games")
        val exe = File(realDir, "demo.exe").apply { writeText("mz") }
        val alias = File(tmp.root, "alias-games")
        Files.createSymbolicLink(alias.toPath(), realDir.toPath())

        val game =
            Game(
                id = "g1",
                title = "Demo",
                exePath = File(alias, "demo.exe").path,
                exeSha256 = "0".repeat(64),
                exeSize = 2L,
                prefixId = "g1",
                arch = PeArch.X64,
                addedAt = 1L,
            )
        assertEquals(game, ExternalLaunch.findGameByCanonicalExePath(listOf(game), exe))
        assertEquals(game, ExternalLaunch.findGameByCanonicalExePath(listOf(game), File(alias, "./demo.exe")))
    }
}
