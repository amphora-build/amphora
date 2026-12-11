package build.amphora.plugins

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginArtworkCacheTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeBitmap : ImageBitmap {
        override val width: Int = 64
        override val height: Int = 48
        override val config: ImageBitmapConfig = ImageBitmapConfig.Argb8888
        override val colorSpace = ColorSpaces.Srgb
        override val hasAlpha: Boolean = false
        override fun readPixels(
            buffer: IntArray,
            startX: Int,
            startY: Int,
            width: Int,
            height: Int,
            bufferOffset: Int,
            stride: Int,
        ) = Unit
        override fun prepareToDraw() = Unit
    }

    @Test
    fun cachesInMemoryAndSurvivesRestartOnDisk() = runBlocking {
        val dir = tmp.newFolder("art")
        val clock = AtomicLong(1_000_000L)
        val fetches = AtomicInteger(0)
        val decoder: (ByteArray) -> ImageBitmap? = { bytes -> if (bytes.isNotEmpty()) FakeBitmap() else null }

        val cache1 = PluginArtworkCache(dir, nowMs = clock::get, decoder = decoder)
        assertNull(cache1.peek("com.steampowered", "620"))

        val first = cache1.getOrLoad("com.steampowered", "620") {
            fetches.incrementAndGet()
            byteArrayOf(1, 2, 3, 4)
        }
        assertNotNull(first)
        assertEquals(1, fetches.get())
        assertNotNull(cache1.peek("com.steampowered", "620"))
        assertTrue(cache1.diskFile("com.steampowered", "620").isFile)

        // Fresh cache instance simulates process restart: serves from disk with 0 fetches.
        val cache2 = PluginArtworkCache(dir, nowMs = clock::get, decoder = decoder)
        assertNull(cache2.peek("com.steampowered", "620"))
        val fromDisk = cache2.getOrLoad("com.steampowered", "620") {
            fetches.incrementAndGet()
            byteArrayOf(9, 9, 9)
        }
        assertNotNull(fromDisk)
        assertEquals(1, fetches.get())
    }

    @Test
    fun missesNeverPoisonDiskAndExpireFromMemory() = runBlocking {
        val dir = tmp.newFolder("art-miss")
        val clock = AtomicLong(10_000L)
        val fetches = AtomicInteger(0)
        val decoder: (ByteArray) -> ImageBitmap? = { bytes -> if (bytes.isNotEmpty()) FakeBitmap() else null }

        val cache = PluginArtworkCache(dir, nowMs = clock::get, decoder = decoder)
        assertNull(
            cache.getOrLoad("com.steampowered", "480") {
                fetches.incrementAndGet()
                null
            },
        )
        assertFalse(cache.diskFile("com.steampowered", "480").exists())
        // Within miss TTL -> no immediate retry
        assertNull(
            cache.getOrLoad("com.steampowered", "480") {
                fetches.incrementAndGet()
                byteArrayOf(1)
            },
        )
        assertEquals(1, fetches.get())

        // After 61s -> retries and succeeds
        clock.addAndGet(61_000L)
        val recovered = cache.getOrLoad("com.steampowered", "480") {
            fetches.incrementAndGet()
            byteArrayOf(7, 8)
        }
        assertNotNull(recovered)
        assertEquals(2, fetches.get())
    }

    @Test
    fun prunesOldestDiskEntriesWhenOverBudget() = runBlocking {
        val dir = tmp.newFolder("art-lru")
        val clock = AtomicLong(100_000L)
        val decoder: (ByteArray) -> ImageBitmap? = { FakeBitmap() }
        val cache = PluginArtworkCache(dir, maxDiskBytes = 100L, nowMs = clock::get, decoder = decoder)

        cache.getOrLoad("p", "old") { ByteArray(40) { 1 } }
        clock.addAndGet(5_000L)
        cache.getOrLoad("p", "mid") { ByteArray(40) { 2 } }
        clock.addAndGet(5_000L)
        cache.getOrLoad("p", "new") { ByteArray(40) { 3 } }
        cache.pruneDiskCache()

        assertFalse(cache.diskFile("p", "old").exists())
        assertTrue(cache.diskFile("p", "new").exists())
    }

    @Test
    fun peekOrDiskReadsDiskWithoutFetchingOrRecordingMisses() = runBlocking {
        val dir = tmp.newFolder("library")
        val fetches = AtomicInteger(0)
        val decoder: (ByteArray) -> ImageBitmap? = { bytes -> if (bytes.isNotEmpty()) FakeBitmap() else null }

        val warm = PluginArtworkCache(dir, decoder = decoder)
        warm.getOrLoad("com.steampowered", "620") { byteArrayOf(1, 2, 3) }

        val cold = PluginArtworkCache(dir, decoder = decoder)
        assertNotNull(cold.peekOrDisk("com.steampowered", "620"))
        assertNotNull(cold.peek("com.steampowered", "620"))

        // A library lookup for art no catalog fetched yet must not block the catalog's own fetch.
        assertNull(cold.peekOrDisk("com.steampowered", "730"))
        val fetched = cold.getOrLoad("com.steampowered", "730") {
            fetches.incrementAndGet()
            byteArrayOf(4)
        }
        assertNotNull(fetched)
        assertEquals(1, fetches.get())
    }
}
