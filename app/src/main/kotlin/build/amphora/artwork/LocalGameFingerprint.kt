package build.amphora.artwork

import build.amphora.sdk.library.Game
import java.io.File
import java.io.RandomAccessFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Local zero-network identity clues extracted from a Windows game's directory and executable
 * before calling the artwork lookup service.
 */
internal data class LocalGameFingerprint(
    val steamAppId: Long?,
    val titleCandidates: List<String>,
    val exeName: String,
) {
    val primaryQuery: String? get() = titleCandidates.firstOrNull()

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        private val APP_ID_INI_FILES = listOf(
            "steam_emu.ini",
            "tenoke.ini",
            "flt.ini",
            "codex.ini",
            "ali213.ini",
            "smartsteamemu.ini",
            "cream_api.ini",
            "valve.ini",
        )

        private val APP_ID_LINE_RE = Regex("""(?i)^\s*app\s*id\s*=\s*([1-9][0-9]{1,8})\b""")
        private val BARE_APP_ID_RE = Regex("""^\s*([1-9][0-9]{1,8})\s*$""")
        private val GAME_INI_TITLE_RE = Regex("""(?i)^\s*title\s*=\s*(.+?)\s*$""")
        private val RENPY_NAME_RE = Regex("""config\.name\s*=\s*(?:_\()?\s*["']([^"']{2,120})["']""")

        /** Generic executable stems / engine shell names that must never be queried as game titles. */
        private val GENERIC_SHELL_NAMES = setOf(
            "game",
            "start",
            "play",
            "launch",
            "launcher",
            "bootstrap",
            "application",
            "app",
            "main",
            "client",
            "runner",
            "nw",
            "nwjs",
            "nw.js",
            "electron",
            "siglusengine",
            "siglus",
            "kirikiri",
            "krkr",
            "bgi",
            "ethornell",
            "cmvs",
            "cmvs32",
            "cmvs64",
            "reallive",
            "catsystem2",
            "cs2",
            "artemis",
            "unity",
            "unityplayer",
            "unreal",
            "unrealengine",
            "ue4game",
            "ue5game",
            "godot",
            "rpg maker",
            "rpg_rt",
            "wine",
            "microsoft",
            "windows",
            "win32",
        )

        private val GENERIC_STORAGE_DIRS = setOf(
            "0",
            "sdcard",
            "emulated",
            "storage",
            "download",
            "downloads",
            "games",
            "game",
            "documents",
            "amphora-test",
            "bin",
            "bin32",
            "bin64",
            "binaries",
            "win32",
            "win64",
            "x64",
            "x86",
            "shipping",
            "release",
            "retail",
            "pc",
        )

        private const val PE_SCAN_TAIL_BYTES = 768 * 1024L

        fun inspect(game: Game): LocalGameFingerprint = inspect(
            exeFile = File(game.exePath),
            gameRoot = game.directory,
            displayTitle = game.title,
            knownAppId = game.detectedAppId,
        )

        internal fun inspect(
            exeFile: File,
            gameRoot: File,
            displayTitle: String,
            knownAppId: Long? = null,
        ): LocalGameFingerprint {
            val dirs = linkedSetOf<File>().apply {
                exeFile.parentFile?.takeIf { it.isDirectory }?.let(::add)
                if (gameRoot.isDirectory) add(gameRoot)
            }

            val steamAppId = knownAppId?.takeIf { it > 0L } ?: findSteamAppId(dirs)
            val candidates = LinkedHashSet<String>()
            fun offer(raw: String?) {
                val cleaned = raw?.trim()?.takeIf { it.length in 2..140 } ?: return
                if (isGenericShellName(cleaned)) return
                candidates.add(cleaned)
            }

            // 1. Engine / store metadata files inside the game directory (highest precision for Game.exe / Galgames).
            for (dir in dirs) {
                offer(readGogInfoName(dir))
                offer(readRpgMakerTitle(dir))
                offer(readGameIniTitle(dir))
                offer(readRenpyTitle(dir))
            }

            // 2. PE VS_VERSION_INFO ProductName / FileDescription inside the .exe.
            if (exeFile.isFile && exeFile.canRead()) {
                val (product, description) = readPeVersionTitles(exeFile)
                offer(product)
                offer(description)
            }

            // 3. User-visible title (if not a generic shell like "Game" or "SiglusEngine").
            offer(displayTitle)

            // 4. Effective game root directory name (e.g. "[240726][Yuzusoft] Tenshi Souzou [CHS]").
            val rootName = gameRoot.name.trim()
            if (rootName.isNotEmpty() && rootName.lowercase() !in GENERIC_STORAGE_DIRS) {
                offer(rootName)
            }

            // 5. Fallback so we always have at least displayTitle if nothing else matched.
            if (candidates.isEmpty() && displayTitle.isNotBlank()) {
                candidates.add(displayTitle.trim())
            }

            return LocalGameFingerprint(
                steamAppId = steamAppId,
                titleCandidates = candidates.toList(),
                exeName = exeFile.name,
            )
        }

        private fun isGenericShellName(value: String): Boolean {
            val lower = value.lowercase()
                .removeSuffix(".exe")
                .replace(Regex("""[-_\s]+(win)?(64|32)(-?bit)?$"""), "")
                .replace(Regex("""[-_\s]+shipping$"""), "")
                .trim()
            if (lower in GENERIC_SHELL_NAMES) return true
            if (lower.startsWith("siglusengine") || lower.startsWith("kirikiri") || lower.startsWith("unreal engine")) {
                return true
            }
            if (lower.startsWith("nw.js") || lower.startsWith("rpg maker") || lower.startsWith("unityplayer")) {
                return true
            }
            return false
        }

        private fun findSteamAppId(dirs: Collection<File>): Long? {
            for (dir in dirs) {
                val direct = listOf(
                    File(dir, "steam_appid.txt"),
                    File(dir, "steam_settings/steam_appid.txt"),
                )
                for (f in direct) {
                    parseBareAppId(f)?.let { return it }
                }
                for (name in APP_ID_INI_FILES) {
                    parseIniAppId(File(dir, name))?.let { return it }
                }
            }
            return null
        }

        private fun parseBareAppId(file: File): Long? {
            if (!file.isFile || !file.canRead() || file.length() !in 1L..64L) return null
            val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
            return BARE_APP_ID_RE.matchEntire(text)?.groupValues?.get(1)?.toLongOrNull()
        }

        private fun parseIniAppId(file: File): Long? {
            if (!file.isFile || !file.canRead() || file.length() !in 1L..65_536L) return null
            val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
            for (line in text.lineSequence()) {
                val m = APP_ID_LINE_RE.find(line)
                if (m != null) return m.groupValues[1].toLongOrNull()
            }
            return null
        }

        private fun readGogInfoName(dir: File): String? {
            val info = dir.listFiles { f ->
                f.isFile && f.name.startsWith("goggame-", ignoreCase = true) &&
                    f.name.endsWith(".info", ignoreCase = true) && f.length() in 2L..262_144L
            }?.firstOrNull() ?: return null
            val raw = runCatching { info.readText(Charsets.UTF_8) }.getOrNull() ?: return null
            return runCatching {
                val obj = json.parseToJsonElement(raw) as? JsonObject ?: return null
                obj["name"]?.jsonPrimitive?.contentOrNull?.trim()
            }.getOrNull()
        }

        private fun readRpgMakerTitle(dir: File): String? {
            val candidates = listOf(
                File(dir, "www/data/System.json"),
                File(dir, "data/System.json"),
            )
            for (file in candidates) {
                if (!file.isFile || !file.canRead() || file.length() !in 2L..2_097_152L) continue
                val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: continue
                val title = runCatching {
                    val obj = json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching null
                    obj["gameTitle"]?.jsonPrimitive?.contentOrNull?.trim()
                }.getOrNull()
                if (!title.isNullOrBlank()) return title
            }
            return null
        }

        private fun readGameIniTitle(dir: File): String? {
            val file = listOf(File(dir, "Game.ini"), File(dir, "game.ini"))
                .firstOrNull { it.isFile && it.canRead() && it.length() in 2L..32_768L } ?: return null
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
            val text = decodeIniText(bytes)
            for (line in text.lineSequence()) {
                val m = GAME_INI_TITLE_RE.find(line)
                if (m != null) return m.groupValues[1].trim()
            }
            return null
        }

        private fun readRenpyTitle(dir: File): String? {
            val file = File(dir, "game/options.rpy")
            if (!file.isFile || !file.canRead() || file.length() !in 2L..131_072L) return null
            val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
            return RENPY_NAME_RE.find(text)?.groupValues?.get(1)?.trim()
        }

        private fun decodeIniText(bytes: ByteArray): String {
            if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            }
            val utf8 = String(bytes, Charsets.UTF_8)
            return if ('\uFFFD' in utf8) {
                runCatching { String(bytes, java.nio.charset.Charset.forName("Shift_JIS")) }.getOrDefault(utf8)
            } else {
                utf8
            }
        }

        /**
         * Lightweight scan of UTF-16LE `ProductName` and `FileDescription` inside a PE executable's
         * version resource block (typically near the tail of the binary, zero external libraries).
         */
        internal fun readPeVersionTitles(exeFile: File): Pair<String?, String?> {
            val len = exeFile.length()
            if (len < 256L) return null to null
            val buf = runCatching {
                RandomAccessFile(exeFile, "r").use { raf ->
                    val start = (len - PE_SCAN_TAIL_BYTES).coerceAtLeast(0L)
                    val size = (len - start).toInt()
                    val data = ByteArray(size)
                    raf.seek(start)
                    raf.readFully(data)
                    data
                }
            }.getOrNull() ?: return null to null
            val product = extractUtf16VersionValue(buf, "ProductName")
            val desc = extractUtf16VersionValue(buf, "FileDescription")
            return product to desc
        }

        private fun extractUtf16VersionValue(data: ByteArray, key: String): String? {
            val needle = ByteArray((key.length + 1) * 2)
            for (i in key.indices) {
                needle[i * 2] = key[i].code.toByte()
                needle[i * 2 + 1] = 0
            }
            val pos = indexOfBytes(data, needle)
            if (pos < 0) return null
            var cur = pos + needle.size
            // Version resource String entries align the value to a 4-byte boundary (0..2 extra zero bytes).
            while (cur + 1 < data.size && data[cur] == 0.toByte() && data[cur + 1] == 0.toByte() &&
                cur - (pos + needle.size) < 6
            ) {
                cur += 2
            }
            val sb = StringBuilder()
            while (cur + 1 < data.size && sb.length < 120) {
                val lo = data[cur].toInt() and 0xFF
                val hi = data[cur + 1].toInt() and 0xFF
                val ch = (hi shl 8) or lo
                if (ch == 0) break
                if (ch < 0x20 || ch == 0xFFFD) return null
                sb.append(ch.toChar())
                cur += 2
            }
            return sb.toString().trim().takeIf { it.length >= 2 }
        }

        private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
            val limit = haystack.size - needle.size
            if (limit < 0) return -1
            outer@ for (i in 0..limit) {
                for (j in needle.indices) {
                    if (haystack[i + j] != needle[j]) continue@outer
                }
                return i
            }
            return -1
        }
    }
}
