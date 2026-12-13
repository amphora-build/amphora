package build.amphora.sdk.internal.settings

import build.amphora.sdk.engine.FixExeRewrite
import build.amphora.sdk.engine.FixIniPatch
import build.amphora.sdk.engine.FixMatch
import build.amphora.sdk.engine.GameFix
import build.amphora.sdk.internal.io.writeTextAtomically
import build.amphora.sdk.library.Game
import build.amphora.sdk.session.LaunchRegistryEntry
import java.io.File
import java.io.IOException

internal object GameFixActions {
    private val ADDON_SLUG = Regex("""^[a-z0-9][a-z0-9_.-]{0,63}$""")
    private val DRIVE_PREFIX = Regex("""^[A-Za-z]:.*""")

    /** Matches a [FixMatch] against [game] and [resolvedAppId], mirroring [SettingsRepository]. */
    fun matches(match: FixMatch, game: Game, resolvedAppId: Long?): Boolean {
        val hasTarget =
            !match.exeSha256.isNullOrBlank() ||
                !match.exeName.isNullOrBlank() ||
                (match.steamAppId != null && match.steamAppId > 0L)
        if (!hasTarget) return false
        return (match.exeSha256 != null && match.exeSha256.equals(game.exeSha256, ignoreCase = true)) ||
            (match.exeName != null && match.exeName.equals(game.exeName, ignoreCase = true)) ||
            (match.steamAppId != null && resolvedAppId != null && match.steamAppId == resolvedAppId)
    }

    /** Validates and sanitizes declarative action fields on [fix]; drops malformed entries. */
    fun sanitizeActions(fix: GameFix): GameFix {
        val cleanRegistry = fix.registry.filter { entry ->
            entry.keyPath.isNotBlank() &&
                !(entry.stringValue != null && entry.dwordValue != null)
        }
        val cleanIni = fix.iniPatches.filter { patch ->
            isValidScopedIniPath(patch.path) &&
                patch.section.isNotBlank() &&
                patch.key.isNotBlank() &&
                '\n' !in patch.section &&
                '\r' !in patch.section &&
                '\n' !in patch.key &&
                '\r' !in patch.key &&
                '\n' !in patch.value &&
                '\r' !in patch.value
        }
        val cleanRewrite = fix.exeRewrite?.takeIf { rw ->
            isSafeRelativePath(rw.from) && isSafeRelativePath(rw.to) && !rw.from.equals(rw.to, ignoreCase = true)
        }
        val cleanAddons = fix.addons.filter { ADDON_SLUG.matches(it) }.distinct()
        return fix.copy(
            registry = cleanRegistry,
            iniPatches = cleanIni,
            exeRewrite = cleanRewrite,
            addons = cleanAddons,
        )
    }

    /**
     * Resolves a [FixExeRewrite] against [gameExe]. Returns the rewritten [File] and matching rule
     * only when the current executable matches [FixExeRewrite.from] and the target file exists inside
     * the game's directory tree.
     */
    fun resolveExeRewrite(
        gameExe: File,
        fixes: List<GameFix>,
        gameRootDir: File? = gameExe.parentFile,
    ): Pair<File, FixExeRewrite>? {
        val canonicalBase = runCatching { gameRootDir?.canonicalFile }.getOrNull() ?: return null
        val source = runCatching { gameExe.canonicalFile }.getOrNull() ?: return null
        if (!isInside(canonicalBase, source)) return null
        for (fix in fixes.asReversed()) {
            val rw = fix.exeRewrite ?: continue
            if (!isSafeRelativePath(rw.from) || !isSafeRelativePath(rw.to)) continue
            val from = rw.from.replace('\\', '/')
            val actual = if ('/' in from) source.relativeTo(canonicalBase).invariantSeparatorsPath else gameExe.name
            if (!actual.equals(from, ignoreCase = true)) continue
            val target = File(canonicalBase, rw.to.replace('\\', '/'))
            val canonicalTarget = runCatching { target.canonicalFile }.getOrNull() ?: continue
            if (!isInside(canonicalBase, canonicalTarget)) continue
            if (canonicalTarget.isFile) return canonicalTarget to rw
        }
        return null
    }

    fun toLaunchRegistryEntries(fixes: List<GameFix>): List<LaunchRegistryEntry> =
        fixes.flatMap { fix -> fix.registry.map { it.toLaunchEntry() } }

    /**
     * Applies [patches] idempotently under their sandboxed roots (`game:`, `prefix:`, `users:`).
     * Returns `(appliedCount, warnings)` and never throws on I/O failures.
     */
    fun applyIniPatches(gameDir: File, prefixDir: File, patches: List<FixIniPatch>): Pair<Int, List<String>> {
        if (patches.isEmpty()) return 0 to emptyList()
        val warnings = ArrayList<String>()
        var applied = 0
        val byFile = LinkedHashMap<File, MutableList<FixIniPatch>>()

        for (patch in patches) {
            val target = resolveScopedIniFile(gameDir, prefixDir, patch.path)
            if (target == null) {
                warnings += "Skipped unsafe INI patch path: ${patch.path}"
                continue
            }
            byFile.getOrPut(target) { ArrayList() } += patch
        }

        for ((file, filePatches) in byFile) {
            try {
                val original = if (file.isFile) file.readText(Charsets.UTF_8) else ""
                val (updated, changes) = mergeIni(original, filePatches)
                if (changes > 0) {
                    file.parentFile?.mkdirs()
                    writeTextAtomically(file, updated)
                    applied += changes
                }
            } catch (e: IOException) {
                warnings += "Failed to apply INI patch to ${file.name}: ${e.message}"
            }
        }
        return applied to warnings
    }

    /** Pure section-aware INI merger; preserves unrelated lines, comments, and line endings. */
    internal fun mergeIni(original: String, patches: List<FixIniPatch>): Pair<String, Int> {
        val eol = if ("\r\n" in original) "\r\n" else "\n"
        val lines =
            if (original.isEmpty()) {
                ArrayList()
            } else {
                original.replace("\r\n", "\n").removeSuffix("\n").split("\n").toMutableList()
            }
        var changes = 0

        for (patch in patches) {
            val targetSection = patch.section.trim()
            val targetKey = patch.key.trim()
            var sectionStart = -1
            var sectionEnd = lines.size
            for (i in lines.indices) {
                val trimmed = lines[i].trim()
                if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length > 2) {
                    val name = trimmed.substring(1, trimmed.length - 1).trim()
                    if (sectionStart < 0) {
                        if (name.equals(targetSection, ignoreCase = true)) {
                            sectionStart = i
                        }
                    } else {
                        sectionEnd = i
                        break
                    }
                }
            }

            if (sectionStart < 0) {
                if (lines.isNotEmpty() && lines.last().isNotBlank()) lines += ""
                lines += "[$targetSection]"
                lines += "$targetKey=${patch.value}"
                changes++
                continue
            }

            var existingIndex = -1
            for (i in (sectionStart + 1) until sectionEnd) {
                val trimmed = lines[i].trim()
                if (trimmed.isEmpty() || trimmed.startsWith(";") || trimmed.startsWith("#")) continue
                val eq = trimmed.indexOf('=')
                if (eq > 0 && trimmed.substring(0, eq).trim().equals(targetKey, ignoreCase = true)) {
                    existingIndex = i
                    break
                }
            }

            if (existingIndex >= 0) {
                if (!patch.onlyIfMissing) {
                    val updatedLine = "$targetKey=${patch.value}"
                    if (lines[existingIndex] != updatedLine) {
                        lines[existingIndex] = updatedLine
                        changes++
                    }
                }
            } else {
                var insertAt = sectionEnd
                while (insertAt > sectionStart + 1 && lines[insertAt - 1].isBlank()) {
                    insertAt--
                }
                lines.add(insertAt, "$targetKey=${patch.value}")
                changes++
            }
        }

        val out = if (lines.isEmpty()) "" else lines.joinToString(eol) + eol
        return out to changes
    }

    internal fun isValidScopedIniPath(scopedPath: String): Boolean {
        val colon = scopedPath.indexOf(':')
        if (colon <= 0) return false
        val scope = scopedPath.substring(0, colon)
        if (scope != "game" && scope != "prefix" && scope != "users") return false
        val rel = scopedPath.substring(colon + 1)
        return isSafeRelativePath(rel)
    }

    internal fun isSafeRelativePath(raw: String): Boolean {
        val norm = raw.trim().replace('\\', '/')
        if (norm.isEmpty() || norm.startsWith("/") || DRIVE_PREFIX.matches(norm) || '\u0000' in norm) return false
        val segments = norm.split('/')
        return segments.none { it.isEmpty() || it == "." || it == ".." }
    }

    private fun resolveScopedIniFile(gameDir: File, prefixDir: File, scopedPath: String): File? {
        if (!isValidScopedIniPath(scopedPath)) return null
        val colon = scopedPath.indexOf(':')
        val scope = scopedPath.substring(0, colon)
        val rel = scopedPath.substring(colon + 1).replace('\\', '/')
        val root =
            when (scope) {
                "game" -> gameDir
                "prefix" -> File(prefixDir, "drive_c")
                "users" -> File(prefixDir, "drive_c/users/steamuser")
                else -> return null
            }
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: root.absoluteFile
        val target = File(canonicalRoot, rel)
        val canonicalTarget = runCatching { target.canonicalFile }.getOrNull() ?: target.absoluteFile
        return canonicalTarget.takeIf { isInside(canonicalRoot, it) }
    }

    private fun isInside(root: File, candidate: File): Boolean =
        candidate.toPath().normalize().startsWith(root.toPath().normalize())
}
