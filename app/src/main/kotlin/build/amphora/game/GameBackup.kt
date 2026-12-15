package build.amphora.game

import build.amphora.sdk.container.PrefixRegistrySnapshot
import build.amphora.sdk.library.Game
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@Serializable
data class GameBackupManifest(
    val format: Int = 1,
    val gameTitle: String = "",
    val exeName: String = "",
    val prefixId: String = "",
    val exportedAt: Long = 0L,
    val settings: Map<String, String> = emptyMap(),
    val fileCount: Int? = null,
    val totalBytes: Long? = null,
    val filesSha256: String? = null,
    val registrySha256: String? = null,
) {
    companion object {
        const val FORMAT = 2
    }
}

data class BackupExportResult(val files: Int, val bytes: Long, val settingsCount: Int, val hasRegistry: Boolean = false)

data class BackupImportResult(
    val files: Int,
    val bytes: Long,
    val settings: Map<String, String>,
    val registry: PrefixRegistrySnapshot = PrefixRegistrySnapshot(),
)

/**
 * V2 writes the manifest last, committing the count, bytes and ordered file digest.
 *
 * Exports `manifest.json` + regular files under the prefix's `C:\users` (`userdata/`),
 * skipping symlinks. Imports stage into a sibling directory and swap atomically so a
 * corrupt or malicious archive can never destroy existing saves.
 */
object GameBackup {
    private const val MANIFEST_ENTRY = "manifest.json"
    private const val USERDATA_PREFIX = "userdata/"
    private const val REGISTRY_PREFIX = "registry/"
    private const val REGISTRY_USER_ENTRY = "registry/user.reg"
    private const val REGISTRY_SYSTEM_ENTRY = "registry/system.reg"
    private const val MAX_MANIFEST_BYTES = 256 * 1024
    private const val MAX_REGISTRY_BYTES = 4 * 1024 * 1024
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
        registry: PrefixRegistrySnapshot = PrefixRegistrySnapshot(),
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
        var registrySha256: String? = null
        ZipOutputStream(BufferedOutputStream(output)).use { zip ->
            val digest = MessageDigest.getInstance("SHA-256")
            if (userdataDir.isDirectory) {
                val rootPath = userdataDir.toPath()
                val regularFiles = ArrayList<Pair<String, File>>()
                collectRegularFiles(userdataDir, rootPath, regularFiles)
                regularFiles.sortBy { it.first }
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                for ((rel, file) in regularFiles) {
                    if (files >= MAX_RESTORE_FILES || '\\' in rel) throw IOException("Unsupported backup entry: $rel")
                    val hash = MessageDigest.getInstance("SHA-256")
                    val entry = ZipEntry(USERDATA_PREFIX + rel).apply { time = file.lastModified() }
                    zip.putNextEntry(entry)
                    file.inputStream().use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            zip.write(buffer, 0, read)
                            hash.update(buffer, 0, read)
                            bytes += read
                            if (bytes > MAX_RESTORE_BYTES) throw IOException("Backup exceeds restore size limit")
                        }
                    }
                    zip.closeEntry()
                    digest.record(rel, hash)
                    files++
                }
            }
            if (!registry.isEmpty) {
                val regDigest = MessageDigest.getInstance("SHA-256")
                val regEntries =
                    listOfNotNull(
                        registry.systemReg?.takeIf { it.isNotBlank() }?.let { REGISTRY_SYSTEM_ENTRY to it },
                        registry.userReg?.takeIf { it.isNotBlank() }?.let { REGISTRY_USER_ENTRY to it },
                    )
                for ((entryName, content) in regEntries) {
                    val regBytes = content.encodeToByteArray()
                    if (regBytes.size > MAX_REGISTRY_BYTES) throw IOException("Registry backup exceeds size limit")
                    zip.putNextEntry(ZipEntry(entryName).apply { time = nowMs })
                    zip.write(regBytes)
                    zip.closeEntry()
                    val hash = MessageDigest.getInstance("SHA-256").apply { update(regBytes) }
                    regDigest.record(entryName, hash)
                }
                if (regEntries.isNotEmpty()) registrySha256 = regDigest.finish()
            }
            val complete =
                manifest.copy(
                    fileCount = files,
                    totalBytes = bytes,
                    filesSha256 = digest.finish(),
                    registrySha256 = registrySha256,
                )
            val payload = json.encodeToString(GameBackupManifest.serializer(), complete).encodeToByteArray()
            if (payload.size > MAX_MANIFEST_BYTES) throw IOException("Backup manifest exceeds size limit")
            zip.putNextEntry(ZipEntry(MANIFEST_ENTRY).apply { time = nowMs })
            zip.write(payload)
            zip.closeEntry()
        }
        return BackupExportResult(
            files = files,
            bytes = bytes,
            settingsCount = gameSettings.size,
            hasRegistry = registrySha256 != null,
        )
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
        val digest = MessageDigest.getInstance("SHA-256")
        val regEntries = sortedMapOf<String, ByteArray>()
        var files = 0
        var bytes = 0L
        val buffer = ByteArray(COPY_BUFFER_BYTES)

        val archive = File(parent, ".${targetUserdataDir.name}.archive-$stamp.zip")
        try {
            tryEnableCasefold(staging)
            Files.newOutputStream(archive.toPath(), StandardOpenOption.CREATE_NEW).use { out ->
                var copied = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    copied += read
                    if (copied > MAX_RESTORE_BYTES + 128L * 1024 * 1024) throw IOException("Backup too large")
                    out.write(buffer, 0, read)
                }
            }
            // Unlike ZipInputStream, ZipFile requires a readable end record and central directory.
            ZipFile(archive).use { zip ->
                if (zip.size() > MAX_RESTORE_FILES + 3) throw IOException("Too many archive entries")
                for (entry in zip.entries()) {
                    val rawName = entry.name.replace('\\', '/')
                    if (rawName == MANIFEST_ENTRY && !entry.isDirectory) {
                        if (manifest != null) throw IOException("Duplicate backup manifest")
                        val payload = zip.readChecked(entry) { readBounded(it, MAX_MANIFEST_BYTES) }
                        manifest =
                            try {
                                json.decodeFromString(GameBackupManifest.serializer(), payload.toString(Charsets.UTF_8))
                            } catch (e: SerializationException) {
                                throw IOException("Invalid backup manifest", e)
                            }
                    } else if (rawName.startsWith(REGISTRY_PREFIX) && !entry.isDirectory) {
                        if (rawName != REGISTRY_USER_ENTRY && rawName != REGISTRY_SYSTEM_ENTRY) {
                            throw IOException("Unsupported registry backup entry: $rawName")
                        }
                        if (rawName in regEntries) throw IOException("Duplicate registry backup entry: $rawName")
                        val regBytes = zip.readChecked(entry) { readBounded(it, MAX_REGISTRY_BYTES) }
                        if (regBytes.size.toLong() != entry.size) throw IOException("Incorrect ZIP size: $rawName")
                        regEntries[rawName] = regBytes
                    } else if (rawName.startsWith(USERDATA_PREFIX)) {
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
                            val hash = MessageDigest.getInstance("SHA-256")
                            val start = bytes
                            zip.readChecked(entry) { source ->
                                Files.newOutputStream(dst.toPath(), StandardOpenOption.CREATE_NEW).use { out ->
                                    while (true) {
                                        val read = source.read(buffer)
                                        if (read <= 0) break
                                        bytes += read
                                        if (bytes > maxRestoreBytes) {
                                            throw IOException("Backup archive exceeds maximum uncompressed size")
                                        }
                                        out.write(buffer, 0, read)
                                        hash.update(buffer, 0, read)
                                    }
                                }
                            }
                            if (bytes - start != entry.size) throw IOException("Incorrect ZIP size: $rawName")
                            digest.record(relSafe, hash)
                            if (entry.time > 0L) dst.setLastModified(entry.time)
                        }
                    } else if (rawName.startsWith("/") || rawName.contains("..")) {
                        throw IOException("Unsafe archive entry: $rawName")
                    }
                }
            }
            val parsedManifest = manifest ?: throw IOException("Missing backup manifest")
            if (parsedManifest.format !in 1..GameBackupManifest.FORMAT) {
                throw IOException("Unsupported backup format version: ${parsedManifest.format}")
            }
            val actualRegSha256 =
                if (regEntries.isEmpty()) {
                    null
                } else {
                    val regDigest = MessageDigest.getInstance("SHA-256")
                    for ((name, regBytes) in regEntries) {
                        val hash = MessageDigest.getInstance("SHA-256").apply { update(regBytes) }
                        regDigest.record(name, hash)
                    }
                    regDigest.finish()
                }
            val complete = parsedManifest.format >= 2
            if ((complete || parsedManifest.fileCount != null) && parsedManifest.fileCount != files ||
                (complete || parsedManifest.totalBytes != null) && parsedManifest.totalBytes != bytes ||
                (complete || parsedManifest.filesSha256 != null) && parsedManifest.filesSha256 != digest.finish() ||
                parsedManifest.registrySha256 != actualRegSha256
            ) {
                throw IOException("Incomplete or corrupt backup")
            }
            val registrySnapshot =
                PrefixRegistrySnapshot(
                    userReg = regEntries[REGISTRY_USER_ENTRY]?.toString(Charsets.UTF_8),
                    systemReg = regEntries[REGISTRY_SYSTEM_ENTRY]?.toString(Charsets.UTF_8),
                )
            if (files == 0 && registrySnapshot.isEmpty && targetUserdataDir.exists() &&
                targetUserdataDir.list()?.isEmpty() != true
            ) {
                throw IOException("An empty backup cannot replace existing saves")
            }
            beforeSwap()
            if (files > 0 || !targetUserdataDir.exists()) {
                swapDirectory(staging, targetUserdataDir, stamp)
            } else {
                removeTree(staging)
            }
            return BackupImportResult(
                files = files,
                bytes = bytes,
                settings = parsedManifest.settings,
                registry = registrySnapshot,
            )
        } catch (t: Throwable) {
            removeTree(staging)
            throw t
        } finally {
            archive.delete()
        }
    }

    private fun MessageDigest.record(path: String, hash: MessageDigest) {
        update(path.encodeToByteArray())
        update(0.toByte())
        update(hash.digest())
    }

    private fun MessageDigest.finish(): String = digest().joinToString("") { "%02x".format(it) }

    private fun <T> ZipFile.readChecked(entry: ZipEntry, read: (InputStream) -> T): T {
        val crc = CRC32()
        val result = CheckedInputStream(getInputStream(entry), crc).use(read)
        if (crc.value != entry.crc) throw IOException("Corrupt ZIP entry: ${entry.name}")
        return result
    }

    private fun tryEnableCasefold(dir: File) {
        val chattr = File("/system/bin/chattr")
        if (!chattr.canExecute()) return
        try {
            val proc = ProcessBuilder(chattr.path, "+F", dir.path).redirectErrorStream(true).start()
            if (!proc.waitFor(2, TimeUnit.SECONDS)) proc.destroyForcibly()
        } catch (_: IOException) {
            // As with new prefixes, filesystems without casefold support are usable.
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Restore interrupted", e)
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
            if (hadTarget && !previous.renameTo(target)) {
                throw IOException("Could not roll back restore; original saves retained at ${previous.path}")
            }
            throw IOException("Cannot move restored saves into ${target.path}")
        }
        if (hadTarget) removeTree(previous)
    }

    /** Deletes leftover staging/temp directories or archives left behind by interrupted restores. */
    fun sweepStaging(userdataRoot: File) {
        val children = userdataRoot.listFiles() ?: return
        for (child in children) {
            val name = child.name
            if (!name.startsWith(".")) continue
            val isStale =
                name.contains(".restore-") ||
                    name.contains(".prev-") ||
                    (name.contains(".archive-") && name.endsWith(".zip"))
            if (isStale) runCatching { removeTree(child) }
        }
    }

    // Wine user directories may contain links out of the backup scope.
    private fun removeTree(file: File) {
        if (!Files.isSymbolicLink(file.toPath()) && file.isDirectory) {
            file.listFiles()?.forEach(::removeTree)
        }
        file.delete()
    }

    private fun collectRegularFiles(dir: File, rootPath: java.nio.file.Path, out: MutableList<Pair<String, File>>) {
        val children = dir.listFiles() ?: throw IOException("Cannot enumerate saves: $dir")
        for (child in children) {
            val childPath = child.toPath()
            if (Files.isSymbolicLink(childPath)) continue
            if (child.isDirectory) {
                if (child.name == ".amphora-cloud-conflict" || child.name.startsWith(".amphora-")) continue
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
