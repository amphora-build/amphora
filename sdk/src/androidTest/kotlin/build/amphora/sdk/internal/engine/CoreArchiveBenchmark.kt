package build.amphora.sdk.internal.engine

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import build.amphora.core.ArchiveDigest
import build.amphora.core.CancelToken
import build.amphora.core.ExtractLimits
import build.amphora.core.ExtractObserver
import build.amphora.core.ExtractPhase
import build.amphora.core.ExtractProgress
import build.amphora.core.extractArchive
import build.amphora.sdk.internal.io.deleteTree
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * A/B of amphora-core's extractor against [TarXz] on a real runtime archive
 * (core S0). Skipped unless the archive is given:
 *
 *   adb shell run-as build.amphora.sdk.test cp /data/local/tmp/runtime.tar.xz files/
 *   adb shell am instrument -w -e sha256 <sha> -e size <bytes> -e files <n> -e bytes <n> \
 *     -e class build.amphora.sdk.internal.engine.CoreArchiveBenchmark \
 *     build.amphora.sdk.test/androidx.test.runner.AndroidJUnitRunner
 */
class CoreArchiveBenchmark {
    private val args = InstrumentationRegistry.getArguments()
    private val files = InstrumentationRegistry.getInstrumentation().targetContext.filesDir

    @Test
    fun rustAndKotlinExtractTheSameTree() {
        val archive = File(files, "runtime.tar.xz")
        val sha256 = args.getString("sha256")
        assumeTrue("no archive given", archive.isFile && sha256 != null)
        val digest = ArchiveDigest(sha256!!, args.getString("size")!!.toULong())
        val limits = ExtractLimits(
            args.getString("files")!!.toULong() + 1u,
            args.getString("bytes")!!.toULong() + (1uL shl 20),
        )

        val loadStart = SystemClock.elapsedRealtimeNanos()
        CancelToken()
        log("cold_load_ms=${ms(loadStart)}")

        val kotlinDir = File(files, "kotlin")
        val rustDir = File(files, "rust")
        // ABBA against thermal drift.
        for (order in listOf("KR", "RK")) {
            for (side in order) {
                if (side == 'K') {
                    deleteTree(kotlinDir)
                    kotlin(archive, kotlinDir, limits)
                } else {
                    deleteTree(rustDir)
                    rust(archive, rustDir, digest, limits)
                }
            }
        }
        assertEquals(tree(kotlinDir), tree(rustDir))
        log("trees_identical files=${tree(rustDir).size}")
        deleteTree(kotlinDir)
        deleteTree(rustDir)
    }

    /** What the app does today: hash while downloading (here: a separate pass), then [TarXz]. */
    private fun kotlin(archive: File, dest: File, limits: ExtractLimits) {
        val start = SystemClock.elapsedRealtimeNanos()
        val sha = MessageDigest.getInstance("SHA-256")
        archive.inputStream().buffered(1 shl 20).use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                sha.update(buffer, 0, n)
            }
        }
        val hashed = SystemClock.elapsedRealtimeNanos()
        dest.mkdirs()
        runBlocking { TarXz.extract(archive, dest, limits.maxFiles.toInt(), limits.maxBytes.toLong()) {} }
        log("kotlin verify_ms=${ms(start, hashed)} extract_ms=${ms(hashed)} total_ms=${ms(start)}")
    }

    private fun rust(archive: File, dest: File, digest: ArchiveDigest, limits: ExtractLimits) {
        val start = SystemClock.elapsedRealtimeNanos()
        var verified = 0L
        val observer =
            object : ExtractObserver {
                override fun onProgress(progress: ExtractProgress) {
                    if (progress.phase == ExtractPhase.EXTRACT &&
                        verified == 0L
                    ) {
                        verified = SystemClock.elapsedRealtimeNanos()
                    }
                }
            }
        extractArchive(archive.path, dest.path, digest, limits, observer, CancelToken())
        log("rust verify_ms=${ms(start, verified)} extract_ms=${ms(verified)} total_ms=${ms(start)}")
    }

    /** Relative path to size, content digest and owner execute bit. */
    private fun tree(root: File): Map<String, String> = root.walkTopDown().filter { it.isFile }.associate { f ->
        val sha = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        f.relativeTo(root).path to "${f.length()} $sha ${f.canExecute()}"
    }

    private fun ms(from: Long, to: Long = SystemClock.elapsedRealtimeNanos()) = (to - from) / 1_000_000

    private fun log(message: String) {
        Log.i("AmphoraCoreBench", message)
    }
}
