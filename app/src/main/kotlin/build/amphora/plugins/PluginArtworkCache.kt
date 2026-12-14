package build.amphora.plugins

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Two-tier artwork cache shared across the app process (memory LRU + bounded disk cache under
 * `cacheDir/plugin-artwork`).
 *
 * - Memory hits are synchronous ([peek]) so scrolling or returning to a catalog screen has zero
 *   placeholder flicker.
 * - Disk hits survive screen destruction and process restarts with zero plugin IPC or network traffic.
 * - Only valid decoded images are written to disk; transient network misses expire from memory after
 *   [MISS_TTL_MS] so they self-heal on retry.
 */
class PluginArtworkCache(
    private val diskRoot: File,
    private val maxMemoryEntries: Int = DEFAULT_MEMORY_ENTRIES,
    private val maxDiskBytes: Long = DEFAULT_DISK_BYTES,
    private val diskTtlMs: Long = DEFAULT_DISK_TTL_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val decoder: (ByteArray) -> ImageBitmap? = ::decodeThumbnail,
) {
    private data class MemoryEntry(val bitmap: ImageBitmap?, val storedAtMs: Long)

    private val memoryLock = Any()
    private val diskLock = Any()
    private val memory = object : LinkedHashMap<String, MemoryEntry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MemoryEntry>?): Boolean =
            size > maxMemoryEntries
    }
    private val writesSincePrune = AtomicInteger(0)

    /** Synchronous memory lookup; returns null on miss or expired negative entry. */
    fun peek(pluginId: String, sourceGameId: String): ImageBitmap? {
        val key = cacheKey(pluginId, sourceGameId)
        val entry = synchronized(memoryLock) { memory.get(key) } ?: return null
        if (entry.bitmap == null && nowMs() - entry.storedAtMs > MISS_TTL_MS) {
            synchronized(memoryLock) { memory.remove(key) }
            return null
        }
        return entry.bitmap
    }

    /**
     * Memory then disk only, never plugin IPC and never recording a miss: for surfaces outside a
     * catalog (the game library) that show a store cover only when one was already fetched, without
     * suppressing the catalog's own fetch afterwards.
     */
    suspend fun peekOrDisk(pluginId: String, sourceGameId: String): ImageBitmap? {
        peek(pluginId, sourceGameId)?.let { return it }
        val now = nowMs()
        val bytes = withContext(Dispatchers.IO) { readFromDisk(pluginId, sourceGameId, now) } ?: return null
        val decoded = withContext(Dispatchers.IO) { decoder(bytes) } ?: return null
        synchronized(memoryLock) { memory.put(cacheKey(pluginId, sourceGameId), MemoryEntry(decoded, now)) }
        return decoded
    }

    /** The disk tier's raw bytes, never plugin IPC: lets the library keep its own copy of a cover. */
    suspend fun peekOrDiskBytes(pluginId: String, sourceGameId: String): ByteArray? =
        withContext(Dispatchers.IO) { readFromDisk(pluginId, sourceGameId, nowMs()) }

    /**
     * Resolves artwork for ([pluginId], [sourceGameId]): memory -> disk -> [fetchBytes].
     */
    suspend fun getOrLoad(pluginId: String, sourceGameId: String, fetchBytes: suspend () -> ByteArray?): ImageBitmap? {
        val key = cacheKey(pluginId, sourceGameId)
        val now = nowMs()
        synchronized(memoryLock) { memory.get(key) }?.let { entry ->
            if (entry.bitmap != null || now - entry.storedAtMs <= MISS_TTL_MS) {
                return entry.bitmap
            }
            synchronized(memoryLock) { memory.remove(key) }
        }

        // Tier 2: Disk cache
        val fromDisk = withContext(Dispatchers.IO) { readFromDisk(pluginId, sourceGameId, now) }
        if (fromDisk != null) {
            val decoded = withContext(Dispatchers.IO) { decoder(fromDisk) }
            if (decoded != null) {
                synchronized(memoryLock) { memory.put(key, MemoryEntry(decoded, now)) }
                return decoded
            }
            // Corrupt or undecodable file on disk -> drop it and refetch.
            runCatching { diskFile(pluginId, sourceGameId).delete() }
        }

        // Tier 3: Plugin IPC / network fetch
        val fetched = fetchBytes()
        val decoded = if (fetched != null && fetched.isNotEmpty() && fetched.size <= MAX_ARTWORK_BYTES) {
            withContext(Dispatchers.IO) { decoder(fetched) }
        } else {
            null
        }
        if (decoded != null && fetched != null) {
            withContext(Dispatchers.IO) { writeToDisk(pluginId, sourceGameId, fetched) }
            synchronized(memoryLock) { memory.put(key, MemoryEntry(decoded, nowMs())) }
        } else {
            // Remember misses briefly in memory only; never poison disk cache.
            synchronized(memoryLock) { memory.put(key, MemoryEntry(null, nowMs())) }
        }
        return decoded
    }

    internal fun diskFile(pluginId: String, sourceGameId: String): File {
        val safePlugin = pluginId.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "plugin" }
        val hash = sha256Hex(sourceGameId)
        return File(File(diskRoot, safePlugin), "$hash.img")
    }

    private fun readFromDisk(pluginId: String, sourceGameId: String, now: Long): ByteArray? {
        val file = diskFile(pluginId, sourceGameId)
        if (!file.isFile) return null
        val age = now - file.lastModified()
        if (age > diskTtlMs) {
            runCatching { file.delete() }
            return null
        }
        if (file.length() <= 0L || file.length() > MAX_ARTWORK_BYTES) {
            runCatching { file.delete() }
            return null
        }
        return try {
            val bytes = file.readBytes()
            file.setLastModified(now)
            bytes
        } catch (_: IOException) {
            null
        }
    }

    private fun writeToDisk(pluginId: String, sourceGameId: String, bytes: ByteArray) {
        val target = diskFile(pluginId, sourceGameId)
        try {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
            target.setLastModified(nowMs())
        } catch (_: IOException) {
            return
        }
        if (writesSincePrune.incrementAndGet() >= PRUNE_EVERY_WRITES || bytes.size > maxDiskBytes / 4) {
            writesSincePrune.set(0)
            pruneDiskCache()
        }
    }

    internal fun pruneDiskCache() = synchronized(diskLock) {
        if (!diskRoot.isDirectory) return
        val files = diskRoot.walkTopDown()
            .filter { it.isFile && !it.name.endsWith(".tmp") }
            .toMutableList()
        var total = files.sumOf { it.length() }
        if (total <= maxDiskBytes) return
        // Evict least-recently-used files first down to 80% of budget.
        val targetBytes = (maxDiskBytes * 4) / 5
        files.sortBy { it.lastModified() }
        for (f in files) {
            if (total <= targetBytes) break
            val len = f.length()
            if (f.delete()) total -= len
        }
    }

    companion object {
        const val MAX_ARTWORK_BYTES: Int = 8 * 1024 * 1024
        private const val THUMB_PX: Int = 512
        private const val DEFAULT_MEMORY_ENTRIES: Int = 192
        private const val DEFAULT_DISK_BYTES: Long = 64L * 1024 * 1024
        private const val DEFAULT_DISK_TTL_MS: Long = 7L * 24 * 60 * 60 * 1000
        private const val MISS_TTL_MS: Long = 60_000L
        private const val PRUNE_EVERY_WRITES: Int = 16

        private fun cacheKey(pluginId: String, sourceGameId: String): String = "$pluginId\u0000$sourceGameId"

        fun readBounded(input: InputStream): ByteArray? {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_ARTWORK_BYTES) return null
            }
            val bytes = out.toByteArray()
            return bytes.takeIf { it.isNotEmpty() }
        }

        fun decodeThumbnail(bytes: ByteArray): ImageBitmap? {
            if (bytes.isEmpty()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= THUMB_PX) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
        }

        private fun sha256Hex(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            val alphabet = "0123456789abcdef"
            val chars = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                chars[i * 2] = alphabet[v ushr 4]
                chars[i * 2 + 1] = alphabet[v and 0x0F]
            }
            return String(chars)
        }
    }
}
