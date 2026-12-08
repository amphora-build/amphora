package build.amphora.game

import build.amphora.sdk.library.Game
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@Serializable
data class GameBackupManifest(
    val format: Int = FORMAT,
    val gameTitle: String = "",
    val exeName: String = "",
    val prefixId: String = "",
    val exportedAt: Long = 0L,
    val settings: Map<String, String> = emptyMap(),
) {
    companion object {
        const val FORMAT = 1
    }
}

data class BackupExportResult(val files: Int, val bytes: Long, val settingsCount: Int)

data class BackupImportResult(val files: Int, val bytes: Long, val settings: Map<String, String>)

/**
 * Self-contained save and per-game settings archive (`amphora-backup-v1`).
 *
 * Exports `manifest.json` + regular files under the prefix's `C:\users` (`userdata/`),
 * skipping symlinks. Imports stage into a sibling directory and swap atomically so a
 * corrupt or malicious archive can never destroy existing saves.
 */
object GameBackup {
    private const val MANIFEST_ENTRY = "manifest.json"
    private const val USERDATA_PREFIX = "userdata/"
    private const val MAX_MANIFEST_BYTES = 256 * 1024
    private const val MAX_RESTORE_FILES = 50_000
    internal const val MAX_RESTORE_BYTES = 4L * 1024L * 1024L * 1024L
    private const val COPY_BUFFER_BYTES = 16 * 1024

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun suggestArchiveName(title: String): String {
        val slug =
            title
                .trim()
                .lowercase()
                .replace(Regex("[^a-z0-9\\u4e00-\\u9fff_-]+"), "-")
                .trim('-', '_')
                .take(48)
                .ifEmpty { "game" }
        return "$slug-saves.zip"
    }

    fun exportToZip(
        game: Game,
        userdataDir: File,
        gameSettings: Map<String, String>,
        output: OutputStream,
        nowMs: Long = System.currentTimeMillis(),
    ): BackupExportResult {
        val manifest =
            GameBackupManifest(
                format = GameBackupManifest.FORMAT,
                gameTitle = game.title,
                exeName = game.exeName,
                prefixId = game.prefixId,
                exportedAt = nowMs,
                settings = gameSettings.toSortedMap(),
            )
        var files = 0
        var bytes = 0L
        ZipOutputStream(BufferedOutputStream(output)).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST_ENTRY).apply { time = nowMs })
            zip.write(json.encodeToString(GameBackupManifest.serializer(), manifest).toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            if (userdataDir.isDirectory) {
                val rootPath = userdataDir.toPath()
                val regularFiles = ArrayList<Pair<String, File>>()
                collectRegularFiles(userdataDir, rootPath, regularFiles)
                regularFiles.sortBy { it.first }
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                for ((rel, file) in regularFiles) {
                    val entry = ZipEntry(USERDATA_PREFIX + rel).apply { time = file.lastModified() }
                    zip.putNextEntry(entry)
                    file.inputStream().use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            zip.write(buffer, 0, read)
                            bytes += read
                        }
                    }
                    zip.closeEntry()
                    files++
                }
            }
        }
        return BackupExportResult(files = files, bytes = bytes, settingsCount = gameSettings.size)
    }

    fun importFromZip(
        input: InputStream,
        targetUserdataDir: File,
        maxRestoreBytes: Long = MAX_RESTORE_BYTES,
        beforeSwap: () -> Unit = {},
    ): BackupImportResult {
        val parent =
            targetUserdataDir.parentFile ?: throw IOException("Invalid userdata path: ${targetUserdataDir.path}")
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw IOException("Cannot create parent directory: ${parent.path}")
        }
        val stamp = System.nanoTime()
        val staging = File(parent, ".${targetUserdataDir.name}.restore-$stamp")
        if (!staging.mkdirs()) throw IOException("Cannot create staging directory: ${staging.path}")
        val stagingRoot = staging.canonicalFile.toPath()

        var manifest: GameBackupManifest? = null
        var sawUserdata = false
        var files = 0
        var bytes = 0L
        val buffer = ByteArray(COPY_BUFFER_BYTES)

        try {
            ZipInputStream(BufferedInputStream(input)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val rawName = entry.name.replace('\\', '/')
                    if (rawName == MANIFEST_ENTRY && !entry.isDirectory) {
                        val payload = readBounded(zip, MAX_MANIFEST_BYTES)
                        manifest =
                            try {
                                json.decodeFromString(GameBackupManifest.serializer(), payload.toString(Charsets.UTF_8))
                            } catch (e: SerializationException) {
                                throw IOException("Invalid backup manifest", e)
                            }
                    } else if (rawName.startsWith(USERDATA_PREFIX)) {
                        sawUserdata = true
                        val rel = rawName.removePrefix(USERDATA_PREFIX)
                        if (rel.isNotEmpty() && !entry.isDirectory) {
                            val relSafe = validateRelativePath(rel)
                            files++
                            if (files > MAX_RESTORE_FILES) {
                                throw IOException("Backup archive contains too many files")
                            }
                            val dst = File(staging, relSafe).canonicalFile
                            if (!dst.toPath().startsWith(stagingRoot)) {
                                throw IOException("Unsafe archive entry: $rawName")
                            }
                            dst.parentFile?.let { dir ->
                                if (!dir.isDirectory && !dir.mkdirs()) {
                                    throw IOException("Cannot create directory: ${dir.path}")
                                }
                            }
                            dst.outputStream().use { out ->
                                while (true) {
                                    val read = zip.read(buffer)
                                    if (read <= 0) break
                                    bytes += read
                                    if (bytes > maxRestoreBytes) {
                                        throw IOException("Backup archive exceeds maximum uncompressed size")
                                    }
                                    out.write(buffer, 0, read)
                                }
                            }
                            if (entry.time > 0L) dst.setLastModified(entry.time)
                        }
                    } else if (rawName.startsWith("/") || rawName.contains("..")) {
                        throw IOException("Unsafe archive entry: $rawName")
                    }
                    zip.closeEntry()
                }
            }
            val parsedManifest = manifest
            if (parsedManifest == null && !sawUserdata) {
                throw IOException("Not an Amphora save backup archive")
            }
            if (parsedManifest != null && parsedManifest.format !in 1..GameBackupManifest.FORMAT) {
                throw IOException("Unsupported backup format version: ${parsedManifest.format}")
            }
            beforeSwap()
            swapDirectory(staging, targetUserdataDir, stamp)
            return BackupImportResult(
                files = files,
                bytes = bytes,
                settings = parsedManifest?.settings.orEmpty(),
            )
        } catch (t: Throwable) {
            staging.deleteRecursively()
            throw t
        }
    }

    private fun swapDirectory(staging: File, target: File, stamp: Long) {
        val parent = target.parentFile ?: throw IOException("Invalid target path")
        val previous = File(parent, ".${target.name}.prev-$stamp")
        val hadTarget = target.exists()
        if (hadTarget && !target.renameTo(previous)) {
            throw IOException("Cannot replace existing saves at ${target.path}")
        }
        if (!staging.renameTo(target)) {
            if (hadTarget) previous.renameTo(target)
            throw IOException("Cannot move restored saves into ${target.path}")
        }
        if (hadTarget) previous.deleteRecursively()
    }

    private fun collectRegularFiles(dir: File, rootPath: java.nio.file.Path, out: MutableList<Pair<String, File>>) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            val childPath = child.toPath()
            if (Files.isSymbolicLink(childPath)) continue
            if (child.isDirectory) {
                collectRegularFiles(child, rootPath, out)
            } else if (child.isFile) {
                val rel = rootPath.relativize(childPath).toString().replace(File.separatorChar, '/')
                out += rel to child
            }
        }
    }

    private fun validateRelativePath(rel: String): String {
        if (rel.startsWith("/") || rel.contains('\u0000')) {
            throw IOException("Unsafe archive path: $rel")
        }
        val segments = rel.split('/')
        for (seg in segments) {
            if (seg.isEmpty() || seg == "." || seg == "..") {
                throw IOException("Unsafe archive path: $rel")
            }
        }
        return segments.joinToString("/")
    }

    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > limit) throw IOException("Backup manifest exceeds size limit")
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }
}
