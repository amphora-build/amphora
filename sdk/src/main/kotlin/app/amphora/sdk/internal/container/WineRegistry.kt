package app.amphora.sdk.internal.container

import app.amphora.sdk.internal.AmphoraJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

/**
 * Wine's `WINE REGISTRY Version 2` text files (`system.reg`, `user.reg`), the
 * format `server/registry.c` writes and reads, plus a diff/replay used when a
 * prefix is rebuilt from a new template.
 *
 * The problem: rebuilding a prefix replaces its `.reg` files with the new
 * template's, losing everything a game wrote (settings, serial and activation
 * keys, installer and Steam `installscript` entries). The fix is a 3-way diff:
 * what the game added or changed relative to the template it started from is
 * replayed onto the new template; everything unchanged is left alone, so
 * template updates always win and Wine/OS-owned keys are never clobbered.
 *
 * **Safe overlay scope** — what counts as game-written. Only sections under
 * `Software\` are eligible (in both files, and under `Software\Wow6432Node\`,
 * the 32-bit view). Inside that root, subtrees that Wine or the recipe owns
 * are excluded so their template state is authoritative:
 *
 * - `Software\Wine`, `Software\Classes`: Wine/Amphora-managed.
 * - `Software\Microsoft\Windows NT\CurrentVersion`: Windows version and
 *   profiles, managed by `wine.inf` and `applyWindowsVersion`.
 * - `...\Windows\CurrentVersion\Fonts`, `FontSubstitutes`, `ThemeManager`,
 *   `Explorer\Shell Folders`, `Explorer\User Shell Folders`: wine.inf's.
 * - `...\Windows\CurrentVersion\Installer`, `Uninstall`, `SharedDLLs`: MSI
 *   product state, owned by `msiexec`. `winemono-support.msi` writes it while
 *   installing files into `C:\windows\Microsoft.NET`; a rebuilt prefix resets
 *   that directory and re-runs the package, so replaying the stale product
 *   keys would leave Mono registered but its files gone.
 * - `Software\Microsoft\.NETFramework`, `NET Framework Setup`,
 *   `XNA\Framework`, `Software\Mono`: Wine Mono managed.
 * - `Software\Microsoft\Direct3D`, `DirectX`, `Khronos`, `Policies`,
 *   `RegisteredApplications`, `Clients`, `ODBC`: runtime/recipe state.
 *
 * What remains are `Software\<vendor>\<product>` keys — games and installers.
 *
 * Matching is case-insensitive (Windows registry semantics); original casing
 * is preserved when emitting.
 *
 * Sections and values a game deleted are never replayed as deletions: the new
 * template is only ever added to, never subtracted from.
 */
internal object WineRegistry {
    /** A `.reg` file that cannot be read at all; a rebuild warns about it and goes on with the template. */
    internal class FormatException(message: String) : Exception(message)

    /** A stored registry value: [type] is `REG_*` (`1` SZ, `2` EXPAND_SZ, `3` BINARY, `4` DWORD, `7` MULTI_SZ). */
    internal data class RegistryValue(val type: Int, val data: ByteArray) {
        override fun equals(other: Any?): Boolean =
            other is RegistryValue && type == other.type && data.contentEquals(other.data)

        override fun hashCode(): Int = 31 * type + data.contentHashCode()
    }

    /** A named value; an empty [name] is the key's default value (`@=`). */
    internal data class NamedValue(val name: String, val value: RegistryValue)

    /**
     * One `[Key\\Path] <secs>` section. [options] are its `#`-lines verbatim
     * (`#time=`, `#class=`, `#link`). [values] maps a lowercased name to the
     * value with its original casing, in file order.
     */
    internal class RegistrySection(
        val components: List<String>,
        val stamp: Long?,
        val options: MutableList<String>,
        val values: LinkedHashMap<String, NamedValue>,
    ) {
        internal val path: String get() = components.joinToString("\\")
    }

    /** A parsed file: [preamble] is every line before the first section, verbatim. */
    internal class RegistryFile(val preamble: List<String>, val sections: List<RegistrySection>)

    /** What a diff carries to the new template: added and modified sections/values, in file order. */
    internal class RegistryPatch(val sections: List<RegistrySection>) {
        internal val empty: Boolean get() = sections.isEmpty()
        internal val valueCount: Int get() = sections.sumOf { it.values.size }
    }

    /**
     * Reads a `WINE REGISTRY Version 2` file: `#arch`, `;;` comments, section
     * headers `[Path\\To\\Key] <secs>` with `#time=`/`#class=`/`#link` option
     * lines, `"Name"=...` and `@=...` values, `\` escapes in names, strings and
     * key paths (including `\x` hex and octal), and `\`-continued `hex:` lines.
     *
     * Semantics follow `load_keys`: leading whitespace is insignificant,
     * duplicate sections merge case-insensitively, a repeated value name
     * replaces the earlier data, and unrecognized lines are skipped. Anything
     * without the version header is not a registry file: [FormatException].
     */
    internal fun parse(text: String): RegistryFile {
        val lines = text.split('\n')
        if (lines.firstOrNull()?.trim() != MAGIC) throw FormatException("not a Wine registry file")
        val preamble = arrayListOf(lines[0])
        val sections = LinkedHashMap<String, RegistrySection>()
        val order = ArrayList<RegistrySection>()
        var section: RegistrySection? = null
        // Blank lines before the first section may separate it rather than
        // belong to the preamble; they are kept only when real preamble
        // content follows, so parse → emit → parse is stable.
        var pendingBlanks = 0
        var i = 1
        while (i < lines.size) {
            val raw = lines[i++].removeSuffix("\r")
            val line = raw.trimStart()
            when (line.firstOrNull()) {
                null -> {
                    if (section == null) pendingBlanks++
                }
                ';' -> {
                    if (section == null) {
                        repeat(pendingBlanks) { preamble += "" }
                        pendingBlanks = 0
                        preamble += raw
                    }
                }
                '[' -> {
                    pendingBlanks = 0
                    val parsed = parseSectionHeader(line)
                    if (parsed == null) {
                        section = null
                    } else {
                        val existing = sections[normalize(parsed.first)]
                        if (existing != null) {
                            // A section repeated later merges into the first one.
                            section = existing
                        } else {
                            val created =
                                RegistrySection(parsed.first, parsed.second, ArrayList(), LinkedHashMap())
                            sections[normalize(created.components)] = created
                            order += created
                            section = created
                        }
                    }
                }
                '@', '"' -> {
                    pendingBlanks = 0
                    val current = section
                    if (current != null) i = parseValue(lines, i - 1, line, current)
                }
                '#' -> {
                    if (section != null) {
                        section.options += line.trim()
                    } else {
                        repeat(pendingBlanks) { preamble += "" }
                        pendingBlanks = 0
                        preamble += raw
                    }
                }
                else -> pendingBlanks = 0 // unrecognized input: wineserver logs it and goes on
            }
        }
        return RegistryFile(preamble, order)
    }

    /** Writes [file] back as valid v2 text, the way `save_subkeys` would. */
    internal fun emit(file: RegistryFile): String {
        val out = StringBuilder()
        for (line in file.preamble) out.append(line).append('\n')
        for (section in file.sections) {
            out.append('\n').append('[')
            dumpPath(out, section.components)
            out.append(']')
            section.stamp?.let { out.append(' ').append(it) }
            out.append('\n')
            for (option in section.options) out.append(option).append('\n')
            for (value in section.values.values) dumpValue(out, value)
        }
        return out.toString()
    }

    /** Whether a key path is in the game-written overlay scope (see the class docs). */
    internal fun isEligible(components: List<String>): Boolean {
        if (components.isEmpty() || !components[0].equals(SOFTWARE, ignoreCase = true)) return false
        var rest = components.drop(1)
        if (rest.firstOrNull()?.equals(WOW64, ignoreCase = true) == true) rest = rest.drop(1)
        val path = rest.joinToString("\\") { it.lowercase() }
        return EXCLUDED.none { path == it || path.startsWith("$it\\") }
    }

    /**
     * The eligible scope of [file] as normalized maps (`section path` →
     * `value name` → value), which is what gets stored as the baseline and
     * what [diff] compares against.
     */
    internal fun scopeOf(file: RegistryFile): Map<String, Map<String, RegistryValue>> {
        val scope = LinkedHashMap<String, Map<String, RegistryValue>>()
        for (section in file.sections) {
            if (!isEligible(section.components) || section.values.isEmpty()) continue
            scope[normalize(section.components)] = section.values.mapValues { it.value.value }
        }
        return scope
    }

    /**
     * 3-way diff: sections and values added or modified in [current] relative
     * to the [baseline] scope of the template it was built from. Anything
     * unchanged is left to the new template; deletions are never carried.
     */
    internal fun diff(baseline: Map<String, Map<String, RegistryValue>>, current: RegistryFile): RegistryPatch {
        val patched = ArrayList<RegistrySection>()
        for (section in current.sections) {
            if (!isEligible(section.components)) continue
            val base = baseline[normalize(section.components)]
            if (base == null) {
                if (section.values.isNotEmpty()) {
                    patched += RegistrySection(
                        section.components,
                        null,
                        ArrayList(),
                        LinkedHashMap(section.values),
                    )
                }
            } else {
                val changed = LinkedHashMap<String, NamedValue>()
                for ((name, value) in section.values) {
                    if (base[name] != value.value) changed[name] = value
                }
                if (changed.isNotEmpty()) {
                    patched += RegistrySection(section.components, null, ArrayList(), changed)
                }
            }
        }
        return RegistryPatch(patched)
    }

    /**
     * 2-way fallback for prefixes built before a baseline existed: whole
     * eligible sections survive only when their vendor (`Software\<vendor>`,
     * `Software\Wow6432Node\<vendor>`) is not `Microsoft` and no section with
     * the same path exists in [newTemplate] — so old Wine/Microsoft template
     * noise is not mistaken for game state.
     */
    internal fun diffFallback(newTemplate: RegistryFile, oldCurrent: RegistryFile): RegistryPatch {
        val templatePaths = newTemplate.sections.mapTo(HashSet()) { normalize(it.components) }
        val patched = ArrayList<RegistrySection>()
        for (section in oldCurrent.sections) {
            if (!isEligible(section.components) || section.values.isEmpty()) continue
            val vendor = vendorOf(section.components) ?: continue
            if (vendor.equals(MICROSOFT, ignoreCase = true)) continue
            if (normalize(section.components) in templatePaths) continue
            patched += RegistrySection(section.components, null, ArrayList(), LinkedHashMap(section.values))
        }
        return RegistryPatch(patched)
    }

    /**
     * Merges [patch] into [template]: patched values update matching existing
     * values in place (keeping the template's name casing, like wineserver's
     * `set_value`) or are appended to the section; unknown sections are
     * appended at the end of the file.
     */
    internal fun applyPatch(template: RegistryFile, patch: RegistryPatch): RegistryFile {
        if (patch.empty) return template
        val patches = patch.sections.associateBy { normalize(it.components) }
        val merged = ArrayList<RegistrySection>(template.sections.size + patch.sections.size)
        val consumed = HashSet<String>()
        for (section in template.sections) {
            val patched = patches[normalize(section.components)]
            if (patched == null) {
                merged += section
                continue
            }
            consumed += normalize(section.components)
            val values = LinkedHashMap(section.values)
            for (value in patched.values.values) {
                val name = value.name.lowercase()
                val existing = values[name]
                values[name] = if (existing == null) value else existing.copy(value = value.value)
            }
            merged += RegistrySection(section.components, section.stamp, section.options, values)
        }
        for (patched in patch.sections) {
            if (!consumed.add(normalize(patched.components))) continue
            val stamp = System.currentTimeMillis() / 1000
            merged += RegistrySection(
                patched.components,
                stamp,
                arrayListOf(timeLine(stamp)),
                LinkedHashMap(patched.values),
            )
        }
        return RegistryFile(template.preamble, merged)
    }

    /** [applyPatch] on text: parses [templateText], merges, and serializes. */
    internal fun applyPatch(templateText: String, patch: RegistryPatch): String {
        if (patch.empty) return templateText
        return emit(applyPatch(parse(templateText), patch))
    }

    /**
     * The baseline a prefix keeps in `.amphora/reg-baseline.json`: the eligible
     * scope of the template's `user.reg` and `system.reg`, so the next rebuild
     * can tell game changes from template state. Compact: only sections with
     * values, normalized paths and names, values as `type:hex`.
     */
    internal fun encodeBaseline(user: RegistryFile?, system: RegistryFile?): String = AmphoraJson.encodeToString(
        RegistryBaseline.serializer(),
        RegistryBaseline(
            format = RegistryBaseline.FORMAT,
            user = encodeScope(user),
            system = encodeScope(system),
        ),
    )

    /** Reads a baseline back; a corrupt one throws [FormatException]. */
    internal fun decodeBaseline(text: String): Baseline {
        val stored =
            try {
                AmphoraJson.decodeFromString(RegistryBaseline.serializer(), text)
            } catch (e: SerializationException) {
                throw FormatException("unreadable registry baseline: ${e.message}")
            } catch (e: IllegalArgumentException) {
                throw FormatException("unreadable registry baseline: ${e.message}")
            }
        if (stored.format != RegistryBaseline.FORMAT) throw FormatException("unknown baseline format")
        return Baseline(user = decodeScope(stored.user), system = decodeScope(stored.system))
    }

    /** The eligible scope a baseline recorded for one `.reg` file ([scope] keys it by name). */
    internal class Baseline(
        val user: Map<String, Map<String, RegistryValue>>,
        val system: Map<String, Map<String, RegistryValue>>,
    ) {
        internal fun scope(file: String): Map<String, Map<String, RegistryValue>>? = when (file) {
            REG_USER -> user
            REG_SYSTEM -> system
            else -> null
        }
    }

    /** `<prefix>/.amphora/reg-baseline.json`. */
    internal const val BASELINE_FILE: String = ".amphora/reg-baseline.json"
    internal const val REG_USER: String = "user.reg"
    internal const val REG_SYSTEM: String = "system.reg"

    @Serializable
    private data class RegistryBaseline(
        val format: Int = FORMAT,
        val user: Map<String, Map<String, String>> = emptyMap(),
        val system: Map<String, Map<String, String>> = emptyMap(),
    ) {
        companion object {
            const val FORMAT = 1
        }
    }

    private fun encodeScope(file: RegistryFile?): Map<String, Map<String, String>> {
        if (file == null) return emptyMap()
        return scopeOf(file).mapValues { (_, values) ->
            values.mapValues { (_, value) -> "${value.type}:${value.data.toHex()}" }
        }
    }

    private fun decodeScope(scope: Map<String, Map<String, String>>): Map<String, Map<String, RegistryValue>> =
        scope.mapValues { (_, values) ->
            values.mapValues { (_, encoded) -> decodeValue(encoded) }
        }

    private fun decodeValue(encoded: String): RegistryValue {
        val split = encoded.indexOf(':')
        if (split < 0) throw FormatException("bad baseline value: $encoded")
        val type = encoded.take(split).toIntOrNull()
        val data = encoded.drop(split + 1).hexToBytes()
        if (type == null || data == null) throw FormatException("bad baseline value: $encoded")
        return RegistryValue(type, data)
    }

    // ----- parsing -----

    /** `[Path\\To\\Key] <secs>` → decoded components and the optional stamp, or null when malformed. */
    private fun parseSectionHeader(line: String): Pair<List<String>, Long?>? {
        val parsed = unescape(line, 1, ']') ?: return null
        val stamp = line.substring(parsed.second).trim().toLongOrNull()
        return parsed.first.split('\\') to stamp
    }

    /**
     * Parses a `"name"=data` or `@=data` value line of [section], following
     * `\` continuations of `hex:` data into the next lines. Returns the index
     * of the next line to read.
     */
    private fun parseValue(lines: List<String>, at: Int, line: String, section: RegistrySection): Int {
        var index = at
        val name: String
        var pos: Int
        if (line[0] == '@') {
            name = ""
            pos = 1
        } else {
            val parsed = unescape(line, 1, '"') ?: return index + 1
            name = parsed.first
            pos = parsed.second
        }
        pos = line.skipSpace(pos)
        if (pos >= line.length || line[pos] != '=') return index + 1
        pos = line.skipSpace(pos + 1)
        if (pos >= line.length) return index + 1

        val type: Int
        val data: ByteArray?
        when {
            line.startsWith("str(2):\"", pos) -> {
                type = REG_EXPAND_SZ
                data = parseStringData(line, pos + 7)?.let { utf16le(it + ' ') }
            }
            line.startsWith("str(7):\"", pos) -> {
                type = REG_MULTI_SZ
                data = parseStringData(line, pos + 7)?.let { utf16le(it + ' ') }
            }
            line.startsWith("str:\"", pos) -> {
                type = REG_SZ
                data = parseStringData(line, pos + 4)?.let { utf16le(it + ' ') }
            }
            line[pos] == '"' -> {
                type = REG_SZ
                data = parseStringData(line, pos)?.let { utf16le(it + ' ') }
            }
            line.startsWith("dword:", pos) -> {
                type = REG_DWORD
                data = line.substring(pos + 6).trimStart().takeWhile { it.isAsciiHexDigit() }
                    .toLongOrNull(16)?.let { dword(it) }
            }
            line.startsWith("hex:", pos) -> {
                type = REG_BINARY
                val parsed = parseHex(lines, index, line, pos + 4)
                index = parsed.first
                data = parsed.second
            }
            line.startsWith("hex(", pos) -> {
                val close = line.indexOf(')', pos + 4)
                if (close < 0 || line.getOrNull(close + 1) != ':') return index + 1
                type = line.substring(pos + 4, close).toIntOrNull(16) ?: return index + 1
                val parsed = parseHex(lines, index, line, close + 2)
                index = parsed.first
                data = parsed.second
            }
            else -> return index + 1
        }
        if (data == null) return index + 1
        section.values[name.lowercase()] = NamedValue(name, RegistryValue(type, data))
        return index + 1
    }

    /** A `"..."` string body: the decoded text, or null when the closing quote is missing. */
    private fun parseStringData(line: String, quote: Int): String? = unescape(line, quote + 1, '"')?.first

    /**
     * `hex:` data from [line] starting at [pos], continuing while a `\` ends
     * the line. Returns the last line index used and the bytes, or null on
     * malformed data — matching `parse_hex`/`load_value`: bytes may be
     * space-separated, and a continuation line's leading whitespace is skipped.
     */
    private fun parseHex(lines: List<String>, at: Int, first: String, pos: Int): Pair<Int, ByteArray?> {
        var line = first
        var p = pos
        var index = at
        val out = ArrayList<Byte>()
        while (true) {
            while (p < line.length && line[p].isAsciiHexDigit()) {
                var end = p
                while (end < line.length && line[end].isAsciiHexDigit()) end++
                val byte = line.substring(p, end).toIntOrNull(16)
                if (byte == null || byte > 0xff) return index to null
                out += byte.toByte()
                p = line.skipSpace(end)
                if (p < line.length && line[p] == ',') p = line.skipSpace(p + 1)
            }
            p = line.skipSpace(p)
            if (p >= line.length) return index to out.toByteArray()
            if (line[p] != '\\') return index to null
            // Continuation: the next line's leading whitespace is skipped.
            index++
            if (index >= lines.size) return index to null
            line = lines[index].removeSuffix("\r").trimStart()
            p = 0
        }
    }

    /**
     * `parse_strW`: reads [line] from [start] to [endChar] resolving escapes
     * (`\a\b\e\f\n\r\t\v`, `\x` up to 4 hex digits, `\0`–`\7` up to 3 octal
     * digits, `\\`, and an escaped [endChar]); an unknown escape yields the
     * char after the backslash. Returns the decoded text and the index after
     * [endChar], or null when it is never found.
     */
    private fun unescape(line: String, start: Int, endChar: Char): Pair<String, Int>? {
        val out = StringBuilder()
        var i = start
        while (i < line.length && line[i] != endChar) {
            var c = line[i]
            if (c == '\\') {
                i++
                if (i >= line.length) break
                c = line[i]
                when (c) {
                    'a' -> out.append('')
                    'b' -> out.append('')
                    'e' -> out.append('')
                    'f' -> out.append('')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    'v' -> out.append('')
                    'x' -> {
                        i++
                        if (i < line.length && line[i].isAsciiHexDigit()) {
                            var v = 0
                            var digits = 0
                            while (digits < 4 && i < line.length && line[i].isAsciiHexDigit()) {
                                v = v * 16 + line[i].hexDigit()
                                i++
                                digits++
                            }
                            out.append(v.toChar())
                        } else {
                            out.append('x')
                        }
                        continue
                    }
                    in '0'..'7' -> {
                        var v = c - '0'
                        i++
                        var digits = 1
                        while (digits < 3 && i < line.length && line[i] in '0'..'7') {
                            v = v * 8 + (line[i] - '0')
                            i++
                            digits++
                        }
                        out.append(v.toChar())
                        continue
                    }
                    else -> {
                        out.append(c)
                        i++
                        continue
                    }
                }
                i++
                continue
            }
            out.append(c)
            i++
        }
        if (i >= line.length) return null
        return out.toString() to i + 1
    }

    // ----- emitting -----

    /** `dump_path`: components joined by `\\`, each escaped for `[]`. */
    private fun dumpPath(out: StringBuilder, components: List<String>) {
        components.forEachIndexed { index, component ->
            if (index > 0) out.append("\\\\")
            dumpStrW(out, component, '[', ']')
        }
    }

    /**
     * `dump_strW`: control chars as C/octal escapes, non-ASCII as `\x` hex
     * (padded to 4 digits when the next char would read as more hex), and `\`
     * plus [escape0]/[escape1] backslash-escaped. Returns chars written.
     */
    private fun dumpStrW(out: StringBuilder, str: String, escape0: Char, escape1: Char): Int {
        var count = 0
        for (i in str.indices) {
            val c = str[i]
            val next = str.getOrNull(i + 1)
            val piece =
                when {
                    c.code > 127 -> {
                        if (next != null && next.code < 128 && next.isAsciiHexDigit()) {
                            "\\x" + c.code.toString(16).padStart(4, '0')
                        } else {
                            "\\x" + c.code.toString(16)
                        }
                    }
                    c.code < 32 -> {
                        val escape = C_ESCAPES[c.code]
                        when {
                            escape != null -> "\\$escape"
                            next != null && next in '0'..'7' -> "\\" + c.code.toString(8).padStart(3, '0')
                            else -> "\\" + c.code.toString(8)
                        }
                    }
                    else -> if (c == '\\' || c == escape0 || c == escape1) "\\$c" else "$c"
                }
            out.append(piece)
            count += piece.length
        }
        return count
    }

    /** `dump_value`: `"name"=…` or `@=…`, string types as strings, the rest as wrapped hex. */
    private fun dumpValue(out: StringBuilder, named: NamedValue) {
        var count: Int
        if (named.name.isEmpty()) {
            out.append("@=")
            count = 2
        } else {
            out.append('"')
            count = 1 + dumpStrW(out, named.name, '"', '"')
            out.append("\"=")
            count += 2
        }
        val value = named.value
        val data = value.data
        // Only properly NUL-terminated UTF-16 data is written as a string, like dump_value.
        if (value.type == REG_SZ || value.type == REG_EXPAND_SZ || value.type == REG_MULTI_SZ) {
            if (data.size >= 2 && data.size % 2 == 0 && data[data.size - 2] == 0.toByte() &&
                data[data.size - 1] == 0.toByte()
            ) {
                if (value.type != REG_SZ) {
                    out.append("str(${value.type.toString(16)}):")
                }
                out.append('"')
                dumpStrW(out, utf16leDecode(data, data.size - 2), '"', '"')
                out.append("\"\n")
                return
            }
        }
        if (value.type == REG_DWORD && data.size == 4) {
            val dword =
                (data[0].toLong() and 0xff) or
                    ((data[1].toLong() and 0xff) shl 8) or
                    ((data[2].toLong() and 0xff) shl 16) or
                    ((data[3].toLong() and 0xff) shl 24)
            out.append("dword:").append(dword.toString(16).padStart(8, '0')).append('\n')
            return
        }
        val tag = if (value.type == REG_BINARY) "hex:" else "hex(${value.type.toString(16)}):"
        out.append(tag)
        count += tag.length
        for (i in data.indices) {
            val byte = (data[i].toInt() and 0xff).toString(16).padStart(2, '0')
            out.append(byte)
            count += 2
            if (i < data.size - 1) {
                out.append(',')
                count++
                if (count > WRAP_COLUMN) {
                    out.append("\\\n  ")
                    count = 2
                }
            }
        }
        out.append('\n')
    }

    private fun utf16le(text: String): ByteArray {
        val out = ByteArray(text.length * 2)
        for (i in text.indices) {
            out[i * 2] = (text[i].code and 0xff).toByte()
            out[i * 2 + 1] = (text[i].code ushr 8).toByte()
        }
        return out
    }

    private fun utf16leDecode(data: ByteArray, len: Int): String {
        val out = StringBuilder(len / 2)
        for (i in 0 until len step 2) {
            out.append(((data[i].toInt() and 0xff) or ((data[i + 1].toInt() and 0xff) shl 8)).toChar())
        }
        return out.toString()
    }

    private fun dword(value: Long): ByteArray = byteArrayOf(
        (value and 0xff).toByte(),
        ((value shr 8) and 0xff).toByte(),
        ((value shr 16) and 0xff).toByte(),
        ((value shr 24) and 0xff).toByte(),
    )

    private fun ByteArray.toHex(): String {
        val out = StringBuilder(size * 2)
        for (byte in this) out.append((byte.toInt() and 0xff).toString(16).padStart(2, '0'))
        return out.toString()
    }

    private fun String.hexToBytes(): ByteArray? {
        if (length % 2 != 0) return null
        val out = ByteArray(length / 2)
        for (i in out.indices) {
            out[i] = substring(i * 2, i * 2 + 2).toIntOrNull(16)?.toByte() ?: return null
        }
        return out
    }

    /** `Software\<vendor>` (or `Software\Wow6432Node\<vendor>`), if the section has one. */
    private fun vendorOf(components: List<String>): String? {
        if (components.size < 2 || !components[0].equals(SOFTWARE, ignoreCase = true)) return null
        if (components[1].equals(WOW64, ignoreCase = true)) return components.getOrNull(2)
        return components[1]
    }

    private fun normalize(components: List<String>): String = components.joinToString("\\") { it.lowercase() }

    private fun String.skipSpace(from: Int): Int {
        var i = from
        while (i < length && this[i].isWhitespace()) i++
        return i
    }

    private fun Char.isAsciiHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private fun Char.hexDigit(): Int = when (this) {
        in '0'..'9' -> this - '0'
        in 'a'..'f' -> this - 'a' + 10
        else -> this - 'A' + 10
    }

    /** `#time=` for [secs]: a FILETIME as `%x%08x` (high then zero-padded low), as `save_subkeys` writes it. */
    private fun timeLine(secs: Long): String {
        val filetime = secs * TICKS_PER_SEC + TICKS_1601_TO_1970
        val low = (filetime and 0xffffffffL).toString(16).padStart(8, '0')
        return "#time=${(filetime ushr 32).toString(16)}$low"
    }

    private const val MAGIC = "WINE REGISTRY Version 2"
    private const val SOFTWARE = "Software"
    private const val WOW64 = "Wow6432Node"
    private const val MICROSOFT = "Microsoft"
    private const val WRAP_COLUMN = 76
    private const val TICKS_PER_SEC = 10_000_000L
    private const val TICKS_1601_TO_1970 = 116_444_736_000_000_000L

    private const val REG_SZ = 1
    private const val REG_EXPAND_SZ = 2
    private const val REG_BINARY = 3
    private const val REG_DWORD = 4
    private const val REG_MULTI_SZ = 7

    /** `dump_strW`'s escape table: C escapes for control chars (`\a\b\t\n\v\f\r` and `\e` for ESC). */
    private val C_ESCAPES = arrayOfNulls<Char>(32).apply {
        this[7] = 'a'
        this[8] = 'b'
        this[9] = 't'
        this[10] = 'n'
        this[11] = 'v'
        this[12] = 'f'
        this[13] = 'r'
        this[27] = 'e'
    }

    /** Wine/recipe-owned `Software` subtrees that the overlay must never clobber. */
    private val EXCLUDED =
        listOf(
            "wine",
            "classes",
            "microsoft\\windows nt\\currentversion",
            "microsoft\\windows\\currentversion\\fonts",
            "microsoft\\windows\\currentversion\\fontsubstitutes",
            "microsoft\\windows\\currentversion\\thememanager",
            "microsoft\\windows\\currentversion\\explorer\\shell folders",
            "microsoft\\windows\\currentversion\\explorer\\user shell folders",
            "microsoft\\windows\\currentversion\\installer",
            "microsoft\\windows\\currentversion\\uninstall",
            "microsoft\\windows\\currentversion\\shareddlls",
            "microsoft\\.netframework",
            "microsoft\\net framework setup",
            "microsoft\\xna\\framework",
            "mono",
            "microsoft\\direct3d",
            "microsoft\\directx",
            "khronos",
            "policies",
            "registeredapplications",
            "clients",
            "odbc",
        )
}
