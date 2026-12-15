package build.amphora.sdk.internal.container

import build.amphora.sdk.internal.AmphoraJson
import build.amphora.sdk.internal.io.readTextOrNull
import build.amphora.sdk.internal.io.writeTextAtomically
import build.amphora.sdk.session.LaunchRegistryEntry
import build.amphora.sdk.session.RegistryHive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.serialization.Serializable

/** Eligible sections of one `.reg` file: normalized key path -> lowercased value name -> value. */
internal typealias RegistryScope = Map<String, Map<String, WineRegistry.RegistryValue>>

/**
 * Wine's `WINE REGISTRY Version 2` text files (`system.reg`, `user.reg`) as
 * `server/registry.c` reads (`load_keys`) and writes (`save_subkeys`) them,
 * plus the diff that carries game-written keys across a prefix rebuild.
 *
 * A rebuild copies the new template's `.reg` files, which would lose what the
 * game wrote (settings, serials, installer state). So the old prefix is diffed
 * against the template it was built from (the baseline recorded in
 * [BASELINE_FILE]) and what the game added or changed is replayed onto the new
 * template. Unchanged keys follow the new template; deletions are never
 * replayed. Without a usable baseline, [diffFallback] keeps only whole
 * sections the new template lacks.
 *
 * Only `Software\<vendor>\...` (and `Software\Wow6432Node\<vendor>\...`) is
 * eligible. Vendors Wine, the OS or the runtime own are excluded wholesale, so
 * their template state always wins: `Wine`, `Classes`, `Policies`, `Clients`,
 * `ODBC`, `Mono`, `Khronos` (winevulkan and wine.inf's OpenXR runtime) and
 * `Microsoft` (Windows version, MSI, .NET/XNA, fonts, shell folders...), except
 * `Microsoft\Microsoft Games\<title>`, where Games for Windows titles keep
 * their settings. Paths and names match case-insensitively; casing is kept.
 */
internal object WineRegistry {
    /** Text that is not a registry file, or a baseline that cannot be read. */
    internal class FormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

    /** A value: [type] is `REG_*`, [data] the raw bytes (UTF-16LE with a NUL for strings). */
    internal class RegistryValue(val type: Int, val data: ByteArray) {
        override fun equals(other: Any?): Boolean =
            other is RegistryValue && type == other.type && data.contentEquals(other.data)

        override fun hashCode(): Int = 31 * type + data.contentHashCode()

        override fun toString(): String = "RegistryValue(${type.toUInt()}, ${data.toHex()})"
    }

    /** A value with its original-case [name]; an empty name is the default value (`@=`). */
    internal data class NamedValue(val name: String, val value: RegistryValue)

    /**
     * One `[Key\\Path] <stamp>` section. [options] are its `#time=`,
     * `#class=` and `#link` lines verbatim; [values] maps lowercased names
     * to values in file order. A section without values is still a key: Wine
     * saves empty leaf keys, and they can matter as presence flags.
     */
    internal class RegistrySection(
        val components: List<String>,
        val stamp: Long? = null,
        val options: MutableList<String> = ArrayList(),
        val values: LinkedHashMap<String, NamedValue> = LinkedHashMap(),
    ) {
        internal val key: String get() = normalize(components)

        /** Adds a `#` line as `load_key_option` applies it: first `#time=` wins, `#class=` replaces, one `#link`. */
        internal fun addOption(line: String) {
            val kind = OPTION_KINDS.firstOrNull { line.startsWith(it) }
            if (kind == CLASS) options.removeAll { it.startsWith(CLASS) }
            if (options.none { if (kind == null) it == line else it.startsWith(kind) }) options += line
        }

        /** Sets a value; like `find_value`, an existing entry keeps its name casing. */
        internal fun put(name: String, value: RegistryValue) {
            val key = name.lowercase()
            values[key] = NamedValue(values[key]?.name ?: name, value)
        }

        internal fun copy(): RegistrySection =
            RegistrySection(components, stamp, ArrayList(options), LinkedHashMap(values))
    }

    /** A parsed file: [preamble] is the header and the `;`/`#` lines before the first section. */
    internal class RegistryFile(val preamble: List<String>, val sections: List<RegistrySection>)

    /** Added and changed sections and values to replay onto a new template. */
    internal class RegistryPatch(val sections: List<RegistrySection>) {
        internal val empty: Boolean get() = sections.isEmpty()
        internal val valueCount: Int get() = sections.sumOf { it.values.size }
    }

    /**
     * `.amphora/reg-baseline.json`: the eligible scope of the template a prefix
     * was built from, as `type:hex` strings. A null scope means that template
     * file could not be read, so the next rebuild must use [diffFallback]
     * rather than take every old key for a game write.
     */
    @Serializable
    internal data class RegistryBaseline(
        val version: Int,
        val user: Map<String, Map<String, String>>? = null,
        val system: Map<String, Map<String, String>>? = null,
    ) {
        /** The recorded scope of [file] ([REG_USER] or [REG_SYSTEM]), or null when there is none. */
        internal fun scope(file: String): RegistryScope? = when (file) {
            REG_USER -> user
            REG_SYSTEM -> system
            else -> null
        }?.mapValues { (_, values) -> values.mapValues { decodeValue(it.value) } }
    }

    internal const val BASELINE_FILE: String = ".amphora/reg-baseline.json"
    internal const val REG_USER: String = "user.reg"
    internal const val REG_SYSTEM: String = "system.reg"

    // ----- reading: load_keys -----

    /** Parses [text] like `load_keys`; throws [FormatException] without the version header. */
    internal fun parse(text: String): RegistryFile {
        val reader = LineReader(text)
        val header = reader.next()
        if (header != MAGIC) throw FormatException("not a WINE REGISTRY Version 2 file")
        val preamble = arrayListOf(header)
        val sections = LinkedHashMap<String, RegistrySection>()
        var section: RegistrySection? = null
        var seenSection = false
        while (true) {
            val raw = reader.next() ?: break
            val line = raw.substring(raw.skipSpace(0))
            when (line.firstOrNull()) {
                '[' -> {
                    seenSection = true
                    section = parseKey(line)?.let { (components, stamp) ->
                        sections.getOrPut(normalize(components)) { RegistrySection(components, stamp) }
                    }
                }
                '@', '"' -> section?.let { parseValue(reader, line, it) }
                '#' -> if (section != null) {
                    section.addOption(line)
                } else if (!seenSection) {
                    preamble += raw
                }
                ';', null -> if (!seenSection) preamble += raw
            }
        }
        while (preamble.size > 1 && preamble.last().isBlank()) preamble.removeAt(preamble.lastIndex)
        return RegistryFile(preamble, sections.values.toList())
    }

    /** `load_key`: the decoded path up to `]` and the optional ` %u` stamp, or null when malformed. */
    private fun parseKey(line: String): Pair<List<String>, Long?>? {
        val (path, end) = parseStrW(line, 1, ']') ?: return null
        val from = line.skipSpace(end)
        val digits = line.substring(from).takeWhile { it in '0'..'9' }
        return path.split('\\') to digits.toLongOrNull()
    }

    /**
     * `parse_value_name` + `load_value`. A bad name drops the line; bad data
     * still leaves the value, as empty `REG_NONE`, exactly as wineserver does.
     */
    private fun parseValue(reader: LineReader, line: String, section: RegistrySection) {
        val (name, afterName) = if (line[0] == '@') "" to 1 else parseStrW(line, 1, '"') ?: return
        var p = line.skipSpace(afterName)
        if (line.getOrNull(p) != '=') return
        p = line.skipSpace(p + 1)
        section.put(name, parseData(reader, line, p) ?: RegistryValue(REG_NONE, ByteArray(0)))
    }

    /** `get_data_type` and the data that follows it. */
    private fun parseData(reader: LineReader, line: String, p: Int): RegistryValue? {
        for ((tag, type) in STRING_TAGS) {
            if (line.startsWith(tag, p)) {
                val text = parseStrW(line, p + tag.length, '"')?.first ?: return null
                return RegistryValue(type, utf16le(text + '\u0000'))
            }
        }
        return when {
            line.startsWith("hex:", p) -> parseHex(reader, line, p + 4)?.let { RegistryValue(REG_BINARY, it) }
            line.startsWith("dword:", p) -> {
                val dword = strtoul(line, p + 6).first.toUInt()
                RegistryValue(REG_DWORD, ByteArray(4) { (dword shr (8 * it)).toByte() })
            }
            line.startsWith("hex(", p) -> {
                val (type, end) = strtoul(line, p + 4)
                if (!line.startsWith("):", end)) return null
                parseHex(reader, line, end + 2)?.let { RegistryValue(type.toUInt().toInt(), it) }
            }
            else -> null
        }
    }

    /** `parse_hex` over `\`-continued lines; text after a `\` is ignored, as in `load_value`. */
    private fun parseHex(reader: LineReader, first: String, from: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        var line = first
        var p = from
        while (true) {
            while (p < line.length && line[p].isHexDigit()) {
                val (byte, end) = strtoul(line, p)
                if (byte > 0xffu) return null
                out.write(byte.toInt())
                p = line.skipSpace(end)
                if (line.getOrNull(p) == ',') p = line.skipSpace(p + 1)
            }
            p = line.skipSpace(p)
            if (p == line.length) return out.toByteArray()
            if (line[p] != '\\') return null
            line = reader.next() ?: return null
            p = line.skipSpace(0)
        }
    }

    /**
     * `parse_strW`: decodes [s] from [from] up to [end], returning the text
     * and the index after [end], or null when [end] never comes. `\x` takes
     * up to 4 hex digits and `\0`-`\7` up to 3 octal digits, each one UTF-16
     * code unit, so unpaired surrogates survive; any other escaped char
     * stands for itself.
     */
    private fun parseStrW(s: String, from: Int, end: Char): Pair<String, Int>? {
        val out = StringBuilder()
        var p = from
        while (p < s.length && s[p] != end) {
            var c = s[p++]
            if (c == '\\') {
                if (p == s.length) break
                c = s[p++]
                val start = p
                var v = 0
                when {
                    c != '.' && c in C_ESCAPES -> c = C_ESCAPES.indexOf(c).toChar()
                    c == 'x' -> {
                        while (p < s.length && p - start < 4 && s[p].isHexDigit()) v = v * 16 + s[p++].digitToInt(16)
                        if (p > start) c = v.toChar()
                    }
                    c in '0'..'7' -> {
                        v = c - '0'
                        while (p < s.length && p - start < 2 && s[p] in '0'..'7') v = v * 8 + (s[p++] - '0')
                        c = v.toChar()
                    }
                }
            }
            out.append(c)
        }
        return if (p < s.length) out.toString() to p + 1 else null
    }

    // ----- writing: save_subkeys -----

    /** Writes [file] as `save_subkeys` would; a file Wine wrote comes back byte for byte. */
    internal fun emit(file: RegistryFile): String {
        val out = StringBuilder()
        for (line in file.preamble) out.append(line).append('\n')
        for (section in file.sections) {
            out.append("\n[")
            section.components.forEachIndexed { i, component ->
                if (i > 0) out.append("\\\\")
                dumpStrW(out, component, "[]")
            }
            out.append(']')
            section.stamp?.let { out.append(' ').append(it) }
            out.append('\n')
            for (option in section.options) out.append(option).append('\n')
            for (value in section.values.values) dumpValue(out, value)
        }
        return out.toString()
    }

    /** Emits [patch] as a standalone `WINE REGISTRY Version 2` text file. */
    internal fun emitPatch(patch: RegistryPatch): String = emit(RegistryFile(listOf(MAGIC), patch.sections))

    /**
     * Parses `WINE REGISTRY Version 2` [text] and keeps only game-writable ([isEligible])
     * sections so backup restores can never overwrite Wine, OS, or runtime keys.
     */
    internal fun parseEligiblePatch(text: String): RegistryPatch {
        val parsed = parse(text)
        return RegistryPatch(parsed.sections.filter { isEligible(it.components) }.map { it.copy() })
    }

    /** `dump_value`: terminated strings as strings, 4-byte DWORDs as `dword:`, the rest as wrapped hex. */
    private fun dumpValue(out: StringBuilder, named: NamedValue) {
        val lineStart = out.length
        if (named.name.isEmpty()) {
            out.append("@=")
        } else {
            out.append('"')
            dumpStrW(out, named.name, "\"\"")
            out.append("\"=")
        }
        val (type, data) = named.value.type to named.value.data
        val terminated = data.size >= 2 && data.size % 2 == 0 && data[data.size - 1] == 0.toByte() &&
            data[data.size - 2] == 0.toByte()
        if ((type == REG_SZ || type == REG_EXPAND_SZ || type == REG_MULTI_SZ) && terminated) {
            if (type != REG_SZ) out.append("str(").append(type.toString(16)).append("):")
            out.append('"')
            dumpStrW(out, utf16leDecode(data, data.size - 2), "\"\"")
            out.append("\"\n")
            return
        }
        if (type == REG_DWORD && data.size == 4) {
            val dword = data.foldIndexed(0u) { i, acc, b -> acc or (b.toUByte().toUInt() shl (8 * i)) }
            out.append("dword:").append(dword.toString(16).padStart(8, '0')).append('\n')
            return
        }
        out.append(if (type == REG_BINARY) "hex:" else "hex(${type.toUInt().toString(16)}):")
        var count = out.length - lineStart
        data.forEachIndexed { i, b ->
            out.append(b.toUByte().toString(16).padStart(2, '0'))
            count += 2
            if (i < data.lastIndex) {
                out.append(',')
                if (++count > WRAP_COLUMN) {
                    out.append("\\\n  ")
                    count = 2
                }
            }
        }
        out.append('\n')
    }

    /**
     * `dump_strW`: non-ASCII as `\x`, control chars as C or octal escapes,
     * and `\` plus the [escape] pair backslashed. A `\x` or octal escape is
     * zero-padded when the next char would otherwise extend it.
     */
    private fun dumpStrW(out: StringBuilder, s: String, escape: String) {
        for (i in s.indices) {
            val c = s[i]
            val next = s.getOrElse(i + 1) { ' ' }
            val code = c.code
            when {
                code > 127 -> out.append("\\x").append(code.toString(16).padStart(if (next.isHexDigit()) 4 else 1, '0'))
                code < 32 && C_ESCAPES[code] != '.' -> out.append('\\').append(C_ESCAPES[code])
                code < 32 -> out.append('\\').append(code.toString(8).padStart(if (next in '0'..'7') 3 else 1, '0'))
                else -> out.append(if (c == '\\' || c in escape) "\\$c" else "$c")
            }
        }
    }

    // ----- diff and replay -----

    /** Whether a key is game-writable state (see the class docs). */
    internal fun isEligible(components: List<String>): Boolean {
        if (components.firstOrNull()?.equals(SOFTWARE, ignoreCase = true) != true) return false
        val rest = components.drop(if (components.getOrNull(1).equals(WOW64, ignoreCase = true)) 2 else 1)
        val vendor = rest.firstOrNull()?.lowercase() ?: return false
        if (vendor == MICROSOFT) return rest.getOrNull(1).equals(MICROSOFT_GAMES, ignoreCase = true)
        return vendor !in EXCLUDED
    }

    /** The eligible sections of [file], empty leaf keys included. */
    internal fun scopeOf(file: RegistryFile): RegistryScope = file.sections
        .filter { isEligible(it.components) }
        .associate { section -> section.key to section.values.mapValues { it.value.value } }

    /**
     * 3-way diff: eligible sections of [current] absent from [baseline] (whole,
     * with their options) and values that differ from it. Deletions are dropped.
     */
    internal fun diff(baseline: RegistryScope, current: RegistryFile): RegistryPatch = RegistryPatch(
        current.sections.filter { isEligible(it.components) }.mapNotNull { section ->
            val base = baseline[section.key] ?: return@mapNotNull section.copy()
            val changed = section.values.filter { (name, value) -> base[name] != value.value }
            if (changed.isEmpty()) null else section.copy().apply { values.keys.retainAll(changed.keys) }
        },
    )

    /** 2-way fallback: eligible sections of [old] whose key [newTemplate] lacks, carried whole. */
    internal fun diffFallback(newTemplate: RegistryFile, old: RegistryFile): RegistryPatch {
        val known = newTemplate.sections.mapTo(HashSet()) { it.key }
        return RegistryPatch(old.sections.filter { isEligible(it.components) && it.key !in known }.map { it.copy() })
    }

    /**
     * [template] with [patch] merged in: values overwrite the template's
     * (keeping its name casing), `#class=`/`#link` merge like a repeated key,
     * and sections it lacks are appended. [template] itself is not modified.
     */
    internal fun applyPatch(template: RegistryFile, patch: RegistryPatch): RegistryFile {
        if (patch.empty) return template
        val merged = LinkedHashMap<String, RegistrySection>()
        for (section in template.sections) merged[section.key] = section
        for (patched in patch.sections) {
            val base = merged[patched.key]?.copy()
            merged[patched.key] = base?.apply {
                patched.options.filterNot { it.startsWith(TIME) }.forEach(::addOption)
                for ((name, value) in patched.values) {
                    values.merge(name, value) { old, new -> old.copy(value = new.value) }
                }
            } ?: patched.copy()
        }
        return RegistryFile(template.preamble, merged.values.toList())
    }

    /** Creates a `REG_SZ` registry value (NUL-terminated UTF-16LE). */
    internal fun stringValue(text: String): RegistryValue = RegistryValue(REG_SZ, utf16le(text + '\u0000'))

    /** Reads a `REG_SZ` string value at [keyPath]\\[valueName] (case-insensitive), or null if absent. */
    internal fun readStringValue(file: RegistryFile, keyPath: String, valueName: String): String? {
        val normKey = normalize(keyPath.trim('\\').split('\\').filter { it.isNotEmpty() })
        val section = file.sections.firstOrNull { it.key == normKey } ?: return null
        val regVal = section.values[valueName.lowercase()]?.value ?: return null
        if (regVal.type != REG_SZ) return null
        val data = regVal.data
        if (data.size < 2 || data.size % 2 != 0) return null
        val len = if (data[data.size - 1] == 0.toByte() &&
            data[data.size - 2] == 0.toByte()
        ) {
            data.size - 2
        } else {
            data.size
        }
        return utf16leDecode(data, len)
    }

    /** Creates a 4-byte little-endian `REG_DWORD` registry value. */
    internal fun dwordValue(value: Int): RegistryValue {
        val u = value.toUInt()
        return RegistryValue(REG_DWORD, ByteArray(4) { (u shr (8 * it)).toByte() })
    }

    /**
     * Applies [entries] to `<prefixDir>/user.reg` (`HKCU`) and `<prefixDir>/system.reg` (`HKLM`).
     * Keys outside [isEligible] or malformed entries are skipped and reported as warnings.
     */
    internal fun applyLaunchEntries(prefixDir: File, entries: List<LaunchRegistryEntry>): List<String> {
        if (entries.isEmpty()) return emptyList()
        val warnings = ArrayList<String>()
        val byHive = LinkedHashMap<RegistryHive, LinkedHashMap<String, RegistrySection>>()
        for (entry in entries) {
            val components =
                entry.keyPath.trim('\\').split('\\').filter { it.isNotEmpty() }
            if (components.isEmpty() || !isEligible(components)) {
                warnings += "Skipped ineligible registry key: ${entry.hive}\\${entry.keyPath}"
                continue
            }
            if (entry.stringValue != null && entry.dwordValue != null) {
                warnings += "Skipped ambiguous registry value: ${entry.hive}\\${entry.keyPath}\\${entry.valueName}"
                continue
            }
            val valueName = entry.valueName
            val regVal =
                if (valueName != null) {
                    when {
                        entry.stringValue != null -> stringValue(entry.stringValue)
                        entry.dwordValue != null -> dwordValue(entry.dwordValue)
                        else -> {
                            warnings += "Skipped empty registry value: ${entry.hive}\\${entry.keyPath}\\$valueName"
                            continue
                        }
                    }
                } else {
                    null
                }
            val sections = byHive.getOrPut(entry.hive) { LinkedHashMap() }
            val section = sections.getOrPut(normalize(components)) { RegistrySection(components) }
            if (valueName != null && regVal != null) {
                section.put(valueName, regVal)
            }
        }
        for ((hive, sections) in byHive) {
            if (sections.isEmpty()) continue
            val fileName = if (hive == RegistryHive.HKCU) REG_USER else REG_SYSTEM
            val regFile = File(prefixDir, fileName)
            val text = regFile.readTextOrNull()
            if (text == null) {
                warnings += "Registry file missing: $fileName"
                continue
            }
            try {
                val parsed = parse(text)
                val updated = applyPatch(parsed, RegistryPatch(sections.values.toList()))
                writeTextAtomically(regFile, emit(updated))
            } catch (e: FormatException) {
                warnings += "Cannot patch $fileName: ${e.message}"
            } catch (e: IOException) {
                warnings += "Cannot write $fileName: ${e.message}"
            }
        }
        return warnings
    }

    // ----- baseline -----

    /** The baseline JSON for the template's parsed files; null (unreadable) files record no scope. */
    internal fun encodeBaseline(user: RegistryFile?, system: RegistryFile?): String = AmphoraJson.encodeToString(
        RegistryBaseline.serializer(),
        RegistryBaseline(BASELINE_VERSION, user?.let(::encodeScope), system?.let(::encodeScope)),
    )

    /** Reads a baseline back, validating every value; throws [FormatException] when it is unusable. */
    internal fun decodeBaseline(text: String): RegistryBaseline {
        val baseline =
            try {
                AmphoraJson.decodeFromString(RegistryBaseline.serializer(), text)
            } catch (e: IllegalArgumentException) { // SerializationException included
                throw FormatException("unreadable registry baseline", e)
            }
        if (baseline.version != BASELINE_VERSION) throw FormatException("baseline version ${baseline.version}")
        baseline.scope(REG_USER)
        baseline.scope(REG_SYSTEM)
        return baseline
    }

    private fun encodeScope(file: RegistryFile): Map<String, Map<String, String>> =
        scopeOf(file).mapValues { (_, values) ->
            values.mapValues { "${it.value.type.toUInt()}:${it.value.data.toHex()}" }
        }

    private fun decodeValue(encoded: String): RegistryValue {
        val type = encoded.substringBefore(':', "").toUIntOrNull()
        val hex = encoded.substringAfter(':')
        if (type == null || hex.length % 2 != 0 || !hex.all { it.isHexDigit() }) {
            throw FormatException("bad baseline value: $encoded")
        }
        return RegistryValue(
            type.toInt(),
            ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() },
        )
    }

    // ----- helpers -----

    /** `read_next_line`: lines without their `\n` or `\r\n`; a final `\n` ends the last line, not a new one. */
    private class LineReader(text: String) {
        private val lines = text.removeSuffix("\n").split('\n')
        private var index = 0

        fun next(): String? = lines.getOrNull(index++)?.removeSuffix("\r")
    }

    /** `strtoul(s, &end, 16)` from [from]: leading spaces skipped, saturating; end is [from] when no digits. */
    private fun strtoul(s: String, from: Int): Pair<ULong, Int> {
        var p = s.skipSpace(from)
        if (p >= s.length || !s[p].isHexDigit()) return 0uL to from
        var v = 0uL
        while (p < s.length && s[p].isHexDigit()) {
            v = if (v > ULong.MAX_VALUE shr 4) ULong.MAX_VALUE else (v shl 4) or s[p].digitToInt(16).toULong()
            p++
        }
        return v to p
    }

    private fun utf16le(text: String): ByteArray =
        ByteArray(text.length * 2) { (text[it / 2].code shr (8 * (it % 2))).toByte() }

    private fun utf16leDecode(data: ByteArray, length: Int): String =
        String(CharArray(length / 2) { ((data[2 * it + 1].toInt() shl 8) or (data[2 * it].toInt() and 0xff)).toChar() })

    private fun ByteArray.toHex(): String = joinToString("") { it.toUByte().toString(16).padStart(2, '0') }

    private fun normalize(components: List<String>): String = components.joinToString("\\") { it.lowercase() }

    /** C `isspace`: space, `\t`, `\n`, `\v`, `\f`, `\r`. */
    private fun String.skipSpace(from: Int): Int {
        var i = from
        while (i < length && (this[i] == ' ' || this[i] in '\t'..'\r')) i++
        return i
    }

    private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private const val MAGIC = "WINE REGISTRY Version 2"
    private const val BASELINE_VERSION = 2
    private const val WRAP_COLUMN = 76
    private const val SOFTWARE = "Software"
    private const val WOW64 = "Wow6432Node"
    private const val MICROSOFT = "microsoft"
    private const val MICROSOFT_GAMES = "Microsoft Games"
    private const val TIME = "#time="
    private const val CLASS = "#class="
    private const val LINK = "#link"

    private const val REG_NONE = 0
    private const val REG_SZ = 1
    private const val REG_EXPAND_SZ = 2
    private const val REG_BINARY = 3
    private const val REG_DWORD = 4
    private const val REG_MULTI_SZ = 7

    /** `dump_strW`'s table: index = control char, `.` = no C escape (octal instead). */
    private const val C_ESCAPES = ".......abtnvfr.............e...."

    private val OPTION_KINDS = listOf(TIME, CLASS, LINK)

    /** `get_data_type`'s string tags, in its table order. */
    private val STRING_TAGS =
        listOf("\"" to REG_SZ, "str:\"" to REG_SZ, "str(2):\"" to REG_EXPAND_SZ, "str(7):\"" to REG_MULTI_SZ)

    /**
     * Returns VC++ runtime registry sections (`Software\[Wow6432Node\]Microsoft\VisualStudio\{10.0,12.0,14.0}\VC\Runtimes\*`)
     * from [oldSystem] that have `Installed == 1` and are strictly newer than (or absent from) [newSystem],
     * so thin-prefix rebuilds never downgrade a user-installed VC++ redist back to Wine's builtin version.
     */
    internal fun preservedVcRuntimeSections(oldSystem: RegistryFile, newSystem: RegistryFile): List<RegistrySection> {
        val newByKey = newSystem.sections.associateBy { it.key }
        val result = ArrayList<RegistrySection>()
        for (oldSec in oldSystem.sections) {
            if (!isVcRuntimeSectionKey(oldSec.key)) continue
            if (readDwordValue(oldSec, "installed") != 1u) continue
            val oldVer = vcRuntimeVersion(oldSec)
            val newSec = newByKey[oldSec.key]
            val keep =
                if (newSec == null || readDwordValue(newSec, "installed") != 1u) {
                    true
                } else {
                    compareVersionTuple(oldVer, vcRuntimeVersion(newSec)) > 0
                }
            if (keep) result += oldSec.copy()
        }
        return result
    }

    private fun isVcRuntimeSectionKey(normalizedKey: String): Boolean {
        val rest =
            when {
                normalizedKey.startsWith("software\\microsoft\\visualstudio\\") ->
                    normalizedKey.removePrefix("software\\microsoft\\visualstudio\\")
                normalizedKey.startsWith("software\\wow6432node\\microsoft\\visualstudio\\") ->
                    normalizedKey.removePrefix("software\\wow6432node\\microsoft\\visualstudio\\")
                else -> return false
            }
        val parts = rest.split('\\')
        return parts.size == 4 &&
            parts[0] in VC_RUNTIME_SERIES &&
            parts[1] == "vc" &&
            parts[2] == "runtimes" &&
            parts[3].isNotEmpty()
    }

    private fun readDwordValue(section: RegistrySection, lowerName: String): UInt? {
        val value = section.values[lowerName]?.value ?: return null
        if (value.type != REG_DWORD || value.data.size != 4) return null
        return value.data.foldIndexed(0u) { i, acc, b -> acc or (b.toUByte().toUInt() shl (8 * i)) }
    }

    private fun vcRuntimeVersion(section: RegistrySection): LongArray = longArrayOf(
        readDwordValue(section, "major")?.toLong() ?: 0L,
        readDwordValue(section, "minor")?.toLong() ?: 0L,
        readDwordValue(section, "bld")?.toLong() ?: 0L,
        readDwordValue(section, "rbld")?.toLong() ?: 0L,
    )

    private fun compareVersionTuple(a: LongArray, b: LongArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            if (a[i] != b[i]) return a[i].compareTo(b[i])
        }
        return 0
    }

    private val VC_RUNTIME_SERIES = setOf("10.0", "12.0", "14.0")

    /** `Software\<vendor>` subtrees Wine, the OS or the runtime own. */
    private val EXCLUDED = setOf("wine", "classes", "policies", "clients", "odbc", "mono", "khronos")
}
