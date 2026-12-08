package build.amphora

import java.io.File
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
}
