package build.amphora.sdk.internal.logs

import build.amphora.sdk.internal.AmphoraPaths
import build.amphora.sdk.logs.DiagnosticReport
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Packages a self-contained, privacy-safe diagnostic zip for a single session:
 * - `report.md`: Markdown summary from [DiagnosticReport.format].
 * - `session.log`: the session log (head + tail capped at [MAX_SESSION_LOG_BYTES]).
 * - `engine-logs/<name>`: up to [MAX_ENGINE_LOGS] recently-modified game engine logs
 *   (Unity `Player.log` / `output_log.txt`, Unreal `Saved/Logs/<name>.log`, Godot `logs/<name>.log`,
 *   and allowlisted crash/translator logs), each capped at [MAX_ENGINE_LOG_BYTES] and
 *   redacted for auth/token patterns. Never includes save files or arbitrary configs.
 * - `manifest.txt`: inventory of archived entries and truncation info.
 */
internal object DiagnosticBundleBuilder {
    const val MAX_ENGINE_LOG_BYTES: Int = 256 * 1024
    const val MAX_LOGCAT_BYTES: Int = 1024 * 1024
    private const val ENGINE_HEAD_BYTES: Int = 32 * 1024
    private const val MAX_ENGINE_LOGS: Int = 4
    private const val MAX_SESSION_LOG_BYTES: Int = 8 * 1024 * 1024
    private const val SESSION_HEAD_BYTES: Int = 64 * 1024
    private const val LOGCAT_TIMEOUT_MS: Long = 3_000L
    private const val REPORT_HEAD_BYTES: Int = 32 * 1024
    private const val REPORT_TAIL_BYTES: Int = 1 shl 20
    private const val KEEP_EXPORTS: Int = 5
    private const val WINDOW_BEFORE_MS: Long = 5 * 60_000L
    private const val WINDOW_AFTER_MS: Long = 10 * 60_000L
    private const val ISOLATED_FALLBACK_MS: Long = 24 * 60 * 60_000L

    private val prefixLineRegex = Regex("""^amphora:\s+prefix\s+(.+)$""")
    private val cwdLineRegex = Regex("""^amphora:\s+cwd\s+(.+)$""")
    private val sessionStampRegex = Regex("""^(\d{8}-\d{6})\b""")
    private val sensitiveValueRegex =
        Regex(
            """(?i)\b(authorization\s*[:=]\s*(?:bearer\s+)?|bearer\s+|""" +
                """(?:access|refresh|session|steam|auth)[_-]?token\s*[:=]\s*|""" +
                """(?:steam_?)?ticket\s*[:=]\s*|password\s*[:=]\s*|api[_-]?key\s*[:=]\s*)([^\s"',;&]+)""",
        )

    private val safeCwdLogNames = setOf(
        "output_log.txt",
        "crash.log",
        "error.log",
        "dxvk.log",
        "vkd3d-proton.log",
    )

    internal data class BuiltBundle(val zipFile: File, val attachedEngineLogs: List<String>)

    internal data class EngineLogCandidate(val file: File, val archiveName: String)

    internal data class SessionHeaderHints(val prefixId: String?, val cwd: File?)

    @Throws(IOException::class)
    fun build(
        sessionId: String,
        logFile: File,
        paths: AmphoraPaths,
        recipeId: String? = null,
        deviceSummary: String? = null,
        logcatProvider: () -> ByteArray? = ::captureLogcat,
    ): BuiltBundle {
        if (!logFile.isFile) throw IOException("Session log not found: ${logFile.name}")
        paths.exports.mkdirs()

        val headText = readHeadText(logFile, REPORT_HEAD_BYTES)
        val reportInput =
            if (logFile.length() > REPORT_TAIL_BYTES) {
                val tailText = readTailText(logFile, REPORT_TAIL_BYTES)
                if (headText.isEmpty()) tailText else "$headText\n$tailText"
            } else {
                logFile.readText(Charsets.UTF_8)
            }
        val reportMd = DiagnosticReport.format(reportInput, recipeId = recipeId, deviceSummary = deviceSummary)
        val headerHints = parseHeaderHints(headText)
        val engineLogs = discoverEngineLogs(sessionId, logFile, paths, headerHints)

        val safeId = sessionId.replace(Regex("""[^A-Za-z0-9._-]+"""), "_").take(64).ifEmpty { "session" }
        val exportStamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(Date())
        val target = File(paths.exports, "$safeId-$exportStamp-diagnostics.zip")
        val tmp = File(paths.exports, "$safeId-$exportStamp-diagnostics.zip.tmp")

        val manifest = ArrayList<String>()
        val attachedNames = ArrayList<String>(engineLogs.size)
        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tmp))).use { zip ->
                val reportBytes = reportMd.encodeToByteArray()
                writeZipEntry(zip, "report.md", reportBytes)
                manifest += "report.md  (${reportBytes.size} B)"

                val (sessionBytes, sessionTruncated) =
                    readCappedBytes(logFile, MAX_SESSION_LOG_BYTES, SESSION_HEAD_BYTES)
                writeZipEntry(zip, "session.log", sessionBytes)
                manifest += formatManifestLine("session.log", logFile.length(), sessionBytes.size, sessionTruncated)

                val rawLogcat = runCatching { logcatProvider() }.getOrNull()
                if (rawLogcat != null && rawLogcat.isNotEmpty()) {
                    val (cappedLogcat, logcatTruncated) = capTailBytes(rawLogcat, MAX_LOGCAT_BYTES)
                    val redactedLogcat = redactSensitive(cappedLogcat.decodeToString()).encodeToByteArray()
                    writeZipEntry(zip, "logcat.txt", redactedLogcat)
                    manifest +=
                        formatManifestLine("logcat.txt", rawLogcat.size.toLong(), redactedLogcat.size, logcatTruncated)
                }

                val usedNames = HashSet<String>()
                for (candidate in engineLogs) {
                    val (rawBytes, truncated) =
                        readCappedBytes(candidate.file, MAX_ENGINE_LOG_BYTES, ENGINE_HEAD_BYTES)
                    val redacted = redactSensitive(rawBytes.decodeToString()).encodeToByteArray()
                    val entryName = uniqueEntryName(candidate.archiveName, usedNames)
                    writeZipEntry(zip, "engine-logs/$entryName", redacted)
                    attachedNames += entryName
                    manifest += formatManifestLine(
                        "engine-logs/$entryName",
                        candidate.file.length(),
                        redacted.size,
                        truncated,
                    )
                }

                val manifestText =
                    buildString {
                        appendLine("Amphora Diagnostic Bundle")
                        appendLine("session: $sessionId")
                        appendLine("entries: ${manifest.size}")
                        manifest.forEach { appendLine("  - $it") }
                    }
                writeZipEntry(zip, "manifest.txt", manifestText.encodeToByteArray())
            }
            if (target.exists() && !target.delete()) {
                throw IOException("Could not replace existing diagnostic bundle: $target")
            }
            if (!tmp.renameTo(target)) {
                throw IOException("Could not finalize diagnostic bundle: $target")
            }
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
        pruneOldExports(paths.exports, keep = KEEP_EXPORTS, preserve = target)
        return BuiltBundle(zipFile = target, attachedEngineLogs = attachedNames)
    }

    internal fun parseHeaderHints(headText: String): SessionHeaderHints {
        var prefixId: String? = null
        var cwd: File? = null
        for (raw in headText.lineSequence()) {
            val line = raw.trimEnd('\r').trim()
            if (prefixId == null) {
                prefixLineRegex.matchEntire(line)?.let { m ->
                    val path = m.groupValues[1].trim()
                    if (path.isNotEmpty()) prefixId = File(path).name.takeIf { it.isNotEmpty() }
                }
            }
            if (cwd == null) {
                cwdLineRegex.matchEntire(line)?.let { m ->
                    val path = m.groupValues[1].trim()
                    if (path.isNotEmpty()) cwd = File(path)
                }
            }
            if (prefixId != null && cwd != null) break
        }
        return SessionHeaderHints(prefixId = prefixId, cwd = cwd)
    }

    internal fun discoverEngineLogs(
        sessionId: String,
        logFile: File,
        paths: AmphoraPaths,
        hints: SessionHeaderHints,
    ): List<EngineLogCandidate> {
        val all = ArrayList<EngineLogCandidate>()
        val prefixId = hints.prefixId
        if (prefixId != null) {
            val userdata = paths.userdata(prefixId)
            val steamuser = File(userdata, "steamuser")
            collectUnityUserdataLogs(steamuser, all)
            collectUnrealUserdataLogs(steamuser, all)
            collectGodotUserdataLogs(steamuser, all)
        }
        val cwd = hints.cwd
        if (cwd != null && cwd.isDirectory && cwd.absolutePath != paths.home.absolutePath) {
            collectGameDirLogs(cwd, all)
        }
        if (all.isEmpty()) return emptyList()

        val logEndMs = logFile.lastModified()
        val sessionStartMs = parseSessionStartMs(sessionId)?.coerceAtMost(logEndMs) ?: logEndMs
        val windowStart = sessionStartMs - WINDOW_BEFORE_MS
        val windowEnd = logEndMs + WINDOW_AFTER_MS

        val inWindow =
            all.filter { it.file.isFile && it.file.length() > 0L && it.file.lastModified() in windowStart..windowEnd }
                .sortedByDescending { it.file.lastModified() }
        val chosen =
            if (inWindow.isNotEmpty()) {
                inWindow
            } else if (prefixId != null && prefixId != "default") {
                val fallbackStart = logEndMs - ISOLATED_FALLBACK_MS
                all.filter {
                    it.file.isFile && it.file.length() > 0L && it.file.lastModified() in fallbackStart..windowEnd
                }.sortedByDescending { it.file.lastModified() }
            } else {
                emptyList()
            }
        return chosen.distinctBy { it.file.canonicalPath }.take(MAX_ENGINE_LOGS)
    }

    internal fun redactSensitive(text: String): String =
        sensitiveValueRegex.replace(text) { m -> "${m.groupValues[1]}<redacted>" }

    internal fun capTailBytes(bytes: ByteArray, maxBytes: Int): Pair<ByteArray, Boolean> {
        if (bytes.size <= maxBytes) return bytes to false
        val marker =
            "--- [amphora: truncated ${bytes.size - maxBytes} leading bytes of ${bytes.size} B] ---\n"
                .encodeToByteArray()
        val tailBudget = (maxBytes - marker.size).coerceAtLeast(0)
        var start = (bytes.size - tailBudget).coerceAtLeast(0)
        while (start < bytes.size && bytes[start] != '\n'.code.toByte()) start++
        if (start < bytes.size) start++
        val tailLen = bytes.size - start
        val out = ByteArray(marker.size + tailLen)
        System.arraycopy(marker, 0, out, 0, marker.size)
        System.arraycopy(bytes, start, out, marker.size, tailLen)
        return out to true
    }

    /**
     * Captures the current app UID's recent Android logcat (`wineandroid.drv`, Vulkan HAL, and
     * crash backtraces) without root, streaming into a bounded circular tail buffer.
     */
    private fun captureLogcat(): ByteArray? = captureProcessTail(
        command = listOf("logcat", "-d", "-v", "threadtime", "-b", "main,system,crash"),
        maxBytes = MAX_LOGCAT_BYTES,
        timeoutMs = LOGCAT_TIMEOUT_MS,
    )

    internal fun captureProcessTail(
        command: List<String>,
        maxBytes: Int = MAX_LOGCAT_BYTES,
        timeoutMs: Long = LOGCAT_TIMEOUT_MS,
    ): ByteArray? = try {
        val proc =
            ProcessBuilder(command)
                .redirectErrorStream(true)
                .start()
        val out = AtomicReference<ByteArray?>(null)
        val reader =
            Thread(
                {
                    val ring = ByteArray(maxBytes)
                    var written = 0
                    var total = 0L
                    val chunk = ByteArray(16 * 1024)
                    try {
                        proc.inputStream.use { input ->
                            while (!Thread.currentThread().isInterrupted) {
                                val n = input.read(chunk)
                                if (n <= 0) break
                                total += n
                                if (n >= ring.size) {
                                    System.arraycopy(chunk, n - ring.size, ring, 0, ring.size)
                                    written = ring.size
                                } else {
                                    val pos = ((total - n) % ring.size).toInt()
                                    val first = (ring.size - pos).coerceAtMost(n)
                                    System.arraycopy(chunk, 0, ring, pos, first)
                                    if (first < n) {
                                        System.arraycopy(chunk, first, ring, 0, n - first)
                                    }
                                    written = (written + n).coerceAtMost(ring.size)
                                }
                            }
                        }
                    } catch (_: IOException) {
                        // Stream closed after timeout or process destruction.
                    } finally {
                        out.set(
                            when {
                                written == 0 -> null
                                total <= ring.size -> ring.copyOf(written)
                                else -> {
                                    val head = (total % ring.size).toInt()
                                    val ordered = ByteArray(ring.size)
                                    val tailLen = ring.size - head
                                    System.arraycopy(ring, head, ordered, 0, tailLen)
                                    System.arraycopy(ring, 0, ordered, tailLen, head)
                                    ordered
                                }
                            },
                        )
                    }
                },
                "amphora-logcat-reader",
            ).apply {
                isDaemon = true
                start()
            }
        val exited = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!exited) {
            proc.destroyForcibly()
            runCatching { proc.inputStream.close() }
            reader.interrupt()
            proc.waitFor(500L, TimeUnit.MILLISECONDS)
        }
        reader.join(if (exited) timeoutMs else 500L)
        out.get()
    } catch (_: Throwable) {
        null
    }

    private fun collectUnityUserdataLogs(steamuser: File, out: MutableList<EngineLogCandidate>) {
        val localLow = File(steamuser, "AppData/LocalLow")
        if (!localLow.isDirectory) return
        val vendors = localLow.listFiles { f -> f.isDirectory }?.take(64) ?: return
        for (vendor in vendors) {
            val products = vendor.listFiles { f -> f.isDirectory }?.take(64) ?: continue
            for (product in products) {
                val player = File(product, "Player.log")
                val slug = sanitizeSlug("${vendor.name}-${product.name}")
                if (player.isFile) {
                    out += EngineLogCandidate(player, "unity-$slug-Player.log")
                } else {
                    val prev = File(product, "Player-prev.log")
                    if (prev.isFile) out += EngineLogCandidate(prev, "unity-$slug-Player-prev.log")
                }
            }
        }
    }

    private fun collectUnrealUserdataLogs(steamuser: File, out: MutableList<EngineLogCandidate>) {
        val local = File(steamuser, "AppData/Local")
        if (!local.isDirectory) return
        val projects = local.listFiles { f -> f.isDirectory }?.take(64) ?: return
        for (project in projects) {
            val logsDir = File(project, "Saved/Logs")
            if (!logsDir.isDirectory) continue
            val logFiles =
                logsDir.listFiles { f -> f.isFile && f.name.endsWith(".log", ignoreCase = true) }
                    ?.sortedByDescending { it.lastModified() }
                    ?.take(2)
                    ?: continue
            for (f in logFiles) {
                out += EngineLogCandidate(f, "ue-${sanitizeSlug(project.name)}-${sanitizeSlug(f.name)}")
            }
        }
    }

    private fun collectGodotUserdataLogs(steamuser: File, out: MutableList<EngineLogCandidate>) {
        val godot = File(steamuser, "AppData/Roaming/Godot/app_userdata")
        if (!godot.isDirectory) return
        val projects = godot.listFiles { f -> f.isDirectory }?.take(64) ?: return
        for (project in projects) {
            val logsDir = File(project, "logs")
            if (!logsDir.isDirectory) continue
            val newest =
                logsDir.listFiles { f -> f.isFile && f.name.endsWith(".log", ignoreCase = true) }
                    ?.maxByOrNull { it.lastModified() }
                    ?: continue
            out += EngineLogCandidate(newest, "godot-${sanitizeSlug(project.name)}-${sanitizeSlug(newest.name)}")
        }
    }

    private fun collectGameDirLogs(cwd: File, out: MutableList<EngineLogCandidate>) {
        val entries = cwd.listFiles()?.take(128) ?: return
        for (entry in entries) {
            if (entry.isFile && entry.name.lowercase(Locale.ROOT) in safeCwdLogNames) {
                out += EngineLogCandidate(entry, "game-${sanitizeSlug(entry.name)}")
            } else if (entry.isDirectory) {
                if (entry.name.endsWith("_Data", ignoreCase = true)) {
                    val outputLog = File(entry, "output_log.txt")
                    if (outputLog.isFile) {
                        out += EngineLogCandidate(outputLog, "unity-${sanitizeSlug(entry.name)}-output_log.txt")
                    }
                }
                val ueLogs = File(entry, "Saved/Logs")
                if (ueLogs.isDirectory) {
                    val newest =
                        ueLogs.listFiles { f -> f.isFile && f.name.endsWith(".log", ignoreCase = true) }
                            ?.maxByOrNull { it.lastModified() }
                    if (newest != null) {
                        out += EngineLogCandidate(newest, "ue-${sanitizeSlug(entry.name)}-${sanitizeSlug(newest.name)}")
                    }
                }
            }
        }
    }

    private fun readCappedBytes(file: File, maxBytes: Int, headBytes: Int): Pair<ByteArray, Boolean> {
        val total = file.length()
        if (total <= maxBytes) return file.readBytes() to false
        val safeHead = headBytes.coerceAtMost(maxBytes / 2)
        val marker =
            "\n\n--- [amphora: truncated ${total - maxBytes} bytes of $total B] ---\n\n".encodeToByteArray()
        val tailBudget = (maxBytes - safeHead - marker.size).coerceAtLeast(0)
        RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(safeHead)
            raf.readFully(head)
            val tail = ByteArray(tailBudget)
            if (tailBudget > 0) {
                raf.seek((total - tailBudget).coerceAtLeast(0L))
                raf.readFully(tail)
            }
            val combined = ByteArray(head.size + marker.size + tail.size)
            System.arraycopy(head, 0, combined, 0, head.size)
            System.arraycopy(marker, 0, combined, head.size, marker.size)
            System.arraycopy(tail, 0, combined, head.size + marker.size, tail.size)
            return combined to true
        }
    }

    private fun readHeadText(file: File, maxBytes: Int): String = try {
        RandomAccessFile(file, "r").use { raf ->
            val len = raf.length().coerceAtMost(maxBytes.toLong()).toInt()
            if (len <= 0) return ""
            val buf = ByteArray(len)
            raf.readFully(buf)
            val text = buf.decodeToString()
            val nl = text.lastIndexOf('\n')
            if (nl > 0 && raf.length() > len) text.substring(0, nl) else text
        }
    } catch (_: IOException) {
        ""
    }

    private fun readTailText(file: File, maxBytes: Int): String = try {
        RandomAccessFile(file, "r").use { raf ->
            val len = raf.length()
            val start = (len - maxBytes).coerceAtLeast(0L)
            val buf = ByteArray((len - start).toInt())
            raf.seek(start)
            raf.readFully(buf)
            val text = buf.decodeToString()
            if (start > 0L) text.substringAfter('\n', text) else text
        }
    } catch (_: IOException) {
        ""
    }

    private fun writeZipEntry(zip: ZipOutputStream, name: String, data: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(data)
        zip.closeEntry()
    }

    private fun parseSessionStartMs(sessionId: String): Long? {
        val stamp = sessionStampRegex.find(sessionId)?.groupValues?.getOrNull(1) ?: return null
        return runCatching {
            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).parse(stamp)?.time
        }.getOrNull()
    }

    private fun sanitizeSlug(raw: String): String =
        raw.replace(Regex("""[^A-Za-z0-9._-]+"""), "_").trim('_').take(64).ifEmpty { "log" }

    private fun uniqueEntryName(base: String, used: MutableSet<String>): String {
        if (used.add(base)) return base
        var idx = 2
        while (true) {
            val dot = base.lastIndexOf('.')
            val candidate =
                if (dot > 0) "${base.substring(0, dot)}-$idx${base.substring(dot)}" else "$base-$idx"
            if (used.add(candidate)) return candidate
            idx++
        }
    }

    private fun formatManifestLine(name: String, originalBytes: Long, archivedBytes: Int, truncated: Boolean): String =
        if (truncated) {
            "$name  ($archivedBytes B archived, truncated from $originalBytes B)"
        } else {
            "$name  ($archivedBytes B)"
        }

    private fun pruneOldExports(exportsDir: File, keep: Int, preserve: File) {
        val zips =
            exportsDir.listFiles { f -> f.isFile && f.name.endsWith(".zip") }
                ?.sortedByDescending { it.lastModified() }
                ?: return
        zips.drop(keep).forEach { file ->
            if (file.absolutePath != preserve.absolutePath) {
                file.delete()
            }
        }
    }
}
