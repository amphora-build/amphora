package build.amphora.sdk.internal.container

import build.amphora.sdk.session.LaunchRegistryEntry
import build.amphora.sdk.session.RegistryHive
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.util.Locale

/** Parsed outcome from one or more Steam `installscript.vdf` files in a game directory. */
internal data class InstallScriptResult(
    val files: List<File> = emptyList(),
    val registryEntries: List<LaunchRegistryEntry> = emptyList(),
    val redistSlugs: List<String> = emptyList(),
)

/**
 * Pure-Kotlin Valve KeyValues (`installscript.vdf`) parser for Steam first-run scripts.
 *
 * Extracts:
 * - Eligible `Registry` entries (`HKLM` / `HKCU`, `string` / `dword`), expanding `%INSTALLDIR%` to
 *   the game's Wine DOS path while skipping entries containing unresolved `%...%` placeholders
 *   (such as `%CDKEY%`).
 * - Known Windows redistributable hints from `Run Process` blocks (`vcrun2022`, `vcrun2013`,
 *   `vcrun2010`, `directx_jun2010`).
 *
 * All I/O is bounded and non-fatal: malformed or unreadable scripts are skipped without blocking
 * game launch.
 */
internal object InstallScriptParser {
    private const val MAX_SCRIPT_BYTES = 256L * 1024L
    private const val MAX_SCRIPTS_PER_GAME = 8
    private val UNRESOLVED_PLACEHOLDER = Regex("""%[A-Za-z0-9_]+%""")

    private sealed interface VdfNode {
        data class Str(val value: String) : VdfNode

        data class Block(val entries: List<Pair<String, VdfNode>>) : VdfNode {
            fun childrenNamed(name: String): List<VdfNode> =
                entries.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }

            fun firstString(name: String): String? =
                entries.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second?.let { it as? Str }?.value
        }
    }

    /** Discovers candidate `installscript*.vdf` / `*_install.vdf` files in [gameDir] and [exeDir]. */
    fun findScripts(gameDir: File, exeDir: File): List<File> {
        val dirs = LinkedHashSet<File>()
        if (gameDir.isDirectory) dirs += runCatching { gameDir.canonicalFile }.getOrDefault(gameDir)
        if (exeDir.isDirectory) dirs += runCatching { exeDir.canonicalFile }.getOrDefault(exeDir)
        val found = ArrayList<File>()
        val seen = HashSet<String>()
        for (dir in dirs) {
            val children = dir.listFiles() ?: continue
            for (child in children.sortedBy { it.name.lowercase(Locale.ROOT) }) {
                if (!child.isFile) continue
                if (!isInstallScriptFileName(child.name)) continue
                val len = child.length()
                if (len <= 0L || len > MAX_SCRIPT_BYTES) continue
                val key = runCatching { child.canonicalPath }.getOrDefault(child.absolutePath)
                if (seen.add(key)) {
                    found += child
                    if (found.size >= MAX_SCRIPTS_PER_GAME) return found
                }
            }
        }
        return found
    }

    internal fun isInstallScriptFileName(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        if (!lower.endsWith(".vdf")) return false
        return lower == "installscript.vdf" ||
            lower == "install.vdf" ||
            lower.startsWith("installscript") ||
            lower.endsWith("_install.vdf") ||
            lower.endsWith("installscript.vdf") ||
            lower.contains("installscript")
    }

    /** Discovers and parses all `installscript.vdf` files for a game. */
    fun parseGameDir(gameDir: File, exeDir: File, installDosDir: String): InstallScriptResult {
        val scripts = findScripts(gameDir, exeDir)
        if (scripts.isEmpty()) return InstallScriptResult()
        val regEntries = ArrayList<LaunchRegistryEntry>()
        val redistSlugs = LinkedHashSet<String>()
        val parsedFiles = ArrayList<File>()
        for (file in scripts) {
            val text = readScriptText(file) ?: continue
            val parsed = parseText(text, installDosDir)
            parsedFiles += file
            regEntries += parsed.registryEntries
            redistSlugs += parsed.redistSlugs
        }
        return InstallScriptResult(
            files = parsedFiles,
            registryEntries = regEntries,
            redistSlugs = redistSlugs.toList(),
        )
    }

    /** Parses a single KeyValues text document with [installDosDir] used for `%INSTALLDIR%`. */
    fun parseText(text: String, installDosDir: String): InstallScriptResult {
        val root = parseVdf(text)
        val scriptBlocks = ArrayList<VdfNode.Block>()
        for ((key, value) in root.entries) {
            if (value is VdfNode.Block &&
                (key.equals("InstallScript", ignoreCase = true) || key.equals("Registry", ignoreCase = true))
            ) {
                if (key.equals("InstallScript", ignoreCase = true)) {
                    scriptBlocks += value
                } else {
                    scriptBlocks += VdfNode.Block(listOf(key to value))
                }
            }
        }
        if (scriptBlocks.isEmpty()) {
            // Some titles wrap under a custom root block (e.g. "GameInstall" { "Registry" { ... } }).
            for ((_, value) in root.entries) {
                if (value is VdfNode.Block) scriptBlocks += value
            }
        }

        val regEntries = ArrayList<LaunchRegistryEntry>()
        val redistSlugs = LinkedHashSet<String>()
        val cleanInstallDir = installDosDir.trimEnd('\\')

        for (block in scriptBlocks) {
            for (regNode in block.childrenNamed("Registry")) {
                if (regNode is VdfNode.Block) {
                    extractRegistry(regNode, cleanInstallDir, regEntries)
                }
            }
            for (runNode in block.childrenNamed("Run Process")) {
                if (runNode is VdfNode.Block) {
                    extractRunProcessRedists(runNode, redistSlugs)
                }
            }
        }
        return InstallScriptResult(
            registryEntries = regEntries,
            redistSlugs = redistSlugs.toList(),
        )
    }

    private fun extractRegistry(
        registryBlock: VdfNode.Block,
        installDosDir: String,
        out: MutableList<LaunchRegistryEntry>,
    ) {
        for ((rawPath, node) in registryBlock.entries) {
            val keyBlock = node as? VdfNode.Block ?: continue
            val (hive, keyPath) = parseRegistryPath(rawPath) ?: continue
            val components = keyPath.split('\\').filter { it.isNotEmpty() }
            if (components.isEmpty() || !WineRegistry.isEligible(components)) continue

            var emittedValue = false
            for ((sectionName, sectionVal) in keyBlock.entries) {
                val sub = sectionVal as? VdfNode.Block ?: continue
                when (sectionName.lowercase(Locale.ROOT)) {
                    "string", "expandstring" -> {
                        for ((valName, valNode) in sub.entries) {
                            val rawValue = (valNode as? VdfNode.Str)?.value ?: continue
                            val expanded = expandPlaceholders(rawValue, installDosDir) ?: continue
                            val normalizedName = if (valName == "(Default)" || valName == "@") "" else valName
                            out += LaunchRegistryEntry(
                                hive = hive,
                                keyPath = components.joinToString("\\"),
                                valueName = normalizedName,
                                stringValue = expanded,
                            )
                            emittedValue = true
                        }
                    }
                    "dword" -> {
                        for ((valName, valNode) in sub.entries) {
                            val rawValue = (valNode as? VdfNode.Str)?.value?.trim() ?: continue
                            val parsed = parseDword(rawValue) ?: continue
                            val normalizedName = if (valName == "(Default)" || valName == "@") "" else valName
                            out += LaunchRegistryEntry(
                                hive = hive,
                                keyPath = components.joinToString("\\"),
                                valueName = normalizedName,
                                dwordValue = parsed,
                            )
                            emittedValue = true
                        }
                    }
                }
            }
            if (!emittedValue) {
                out += LaunchRegistryEntry(hive = hive, keyPath = components.joinToString("\\"))
            }
        }
    }

    private fun extractRunProcessRedists(runBlock: VdfNode.Block, out: MutableSet<String>) {
        for ((procName, procNode) in runBlock.entries) {
            val block = procNode as? VdfNode.Block ?: continue
            val combined =
                buildString {
                    append(procName).append(' ')
                    for ((k, v) in block.entries) {
                        if (v is VdfNode.Str) {
                            val kl = k.lowercase(Locale.ROOT)
                            if (kl.startsWith("process") || kl.startsWith("command") || kl == "hasrunkey") {
                                append(v.value).append(' ')
                            }
                        }
                    }
                }.lowercase(Locale.ROOT)
            classifyRedistSlug(combined)?.let { out += it }
        }
    }

    internal fun classifyRedistSlug(text: String): String? {
        val lower = text.lowercase(Locale.ROOT)
        if ("dxsetup" in lower || "directx" in lower || "d3dx9" in lower) {
            return "directx_jun2010"
        }
        val isVc = "vcredist" in lower || "vc_redist" in lower || "vcrun" in lower || "visual c++" in lower
        if (!isVc) return null
        return when {
            "2022" in lower || "2019" in lower || "2017" in lower || "2015" in lower || "vc14" in lower ||
                "140" in lower ->
                "vcrun2022"
            "2013" in lower || "vc12" in lower || "120" in lower -> "vcrun2013"
            "2010" in lower || "vc10" in lower || "100" in lower -> "vcrun2010"
            else -> "vcrun2022"
        }
    }

    private fun parseRegistryPath(raw: String): Pair<RegistryHive, String>? {
        val normalized = raw.trim().replace('/', '\\').trimStart('\\')
        val slash = normalized.indexOf('\\')
        if (slash <= 0 || slash + 1 >= normalized.length) return null
        val root = normalized.substring(0, slash).uppercase(Locale.ROOT)
        val rest = normalized.substring(slash + 1).trim('\\')
        if (rest.isEmpty()) return null
        val hive =
            when (root) {
                "HKEY_LOCAL_MACHINE", "HKLM" -> RegistryHive.HKLM
                "HKEY_CURRENT_USER", "HKCU" -> RegistryHive.HKCU
                else -> return null
            }
        return hive to rest
    }

    private fun expandPlaceholders(raw: String, installDosDir: String): String? {
        var expanded = raw
        if ('%' in expanded) {
            expanded =
                expanded.replace(
                    Regex("""%INSTALLDIR%""", RegexOption.IGNORE_CASE),
                    Regex.escapeReplacement(installDosDir),
                )
            expanded =
                expanded.replace(
                    Regex("""%COMMONPROGRAMFILES%""", RegexOption.IGNORE_CASE),
                    Regex.escapeReplacement("""C:\Program Files\Common Files"""),
                )
            expanded =
                expanded.replace(
                    Regex("""%PROGRAMFILES%""", RegexOption.IGNORE_CASE),
                    Regex.escapeReplacement("""C:\Program Files"""),
                )
            if (UNRESOLVED_PLACEHOLDER.containsMatchIn(expanded)) {
                return null
            }
        }
        return expanded
    }

    private fun parseDword(raw: String): Int? = when {
        raw.startsWith("0x", ignoreCase = true) -> raw.substring(2).toLongOrNull(16)?.toInt()
        else -> raw.toLongOrNull()?.toInt()
    }

    /** Reads UTF-8, UTF-16LE, or UTF-16BE VDF text safely (bounded by [MAX_SCRIPT_BYTES]). */
    internal fun readScriptText(file: File): String? = try {
        val bytes = file.readBytes()
        if (bytes.isEmpty() || bytes.size > MAX_SCRIPT_BYTES) return null
        decodeText(bytes)
    } catch (_: IOException) {
        null
    }

    internal fun decodeText(bytes: ByteArray): String {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) {
                return String(bytes, 2, bytes.size - 2, Charset.forName("UTF-16LE"))
            }
            if (b0 == 0xFE && b1 == 0xFF) {
                return String(bytes, 2, bytes.size - 2, Charset.forName("UTF-16BE"))
            }
        }
        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        return String(bytes, Charsets.UTF_8)
    }

    // ---- Valve KeyValues text tokenizer & recursive-descent parser ----

    private sealed interface Token {
        data class Text(val value: String) : Token

        data object OpenBrace : Token

        data object CloseBrace : Token
    }

    private fun parseVdf(text: String): VdfNode.Block {
        val tokens = tokenize(text)
        var pos = 0

        fun parseBlock(depth: Int): VdfNode.Block {
            if (depth > 32) return VdfNode.Block(emptyList())
            val entries = ArrayList<Pair<String, VdfNode>>()
            while (pos < tokens.size) {
                when (val tok = tokens[pos]) {
                    Token.CloseBrace -> {
                        pos++
                        return VdfNode.Block(entries)
                    }
                    Token.OpenBrace -> {
                        pos++
                        parseBlock(depth + 1)
                    }
                    is Token.Text -> {
                        pos++
                        if (pos >= tokens.size) break
                        when (val next = tokens[pos]) {
                            Token.OpenBrace -> {
                                pos++
                                entries += tok.value to parseBlock(depth + 1)
                            }
                            is Token.Text -> {
                                pos++
                                entries += tok.value to VdfNode.Str(next.value)
                            }
                            Token.CloseBrace -> {
                                // Trailing key without value before '}' — ignore safely.
                            }
                        }
                    }
                }
            }
            return VdfNode.Block(entries)
        }

        return parseBlock(0)
    }

    private fun tokenize(text: String): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        val n = text.length
        while (i < n) {
            val ch = text[i]
            when {
                ch.isWhitespace() -> i++
                ch == '/' && i + 1 < n && text[i + 1] == '/' -> {
                    i += 2
                    while (i < n && text[i] != '\n') i++
                }
                ch == '{' -> {
                    out += Token.OpenBrace
                    i++
                }
                ch == '}' -> {
                    out += Token.CloseBrace
                    i++
                }
                ch == '"' -> {
                    i++
                    val sb = StringBuilder()
                    while (i < n) {
                        val c = text[i]
                        if (c == '"') {
                            i++
                            break
                        }
                        if (c == '\\' && i + 1 < n) {
                            val next = text[i + 1]
                            when (next) {
                                '"', '\\' -> {
                                    sb.append(next)
                                    i += 2
                                }
                                else -> {
                                    // Steam installscript.vdf often uses unescaped single backslashes
                                    // in Windows paths (e.g. "HKEY_LOCAL_MACHINE\SOFTWARE\Test").
                                    sb.append(c)
                                    i++
                                }
                            }
                        } else {
                            sb.append(c)
                            i++
                        }
                    }
                    out += Token.Text(sb.toString())
                }
                else -> {
                    val start = i
                    while (i < n && !text[i].isWhitespace() && text[i] != '{' && text[i] != '}' && text[i] != '"') {
                        if (text[i] == '/' && i + 1 < n && text[i + 1] == '/') break
                        i++
                    }
                    out += Token.Text(text.substring(start, i))
                }
            }
        }
        return out
    }
}
