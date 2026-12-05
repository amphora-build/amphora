package build.amphora.plugin.host.internal

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Resolves untrusted relative paths below [root] (17 §5.1):
 * - a path is `/`-separated segments; leading `/`, `\`, NUL, empty segments, `.` and `..` are rejected
 *   with [IllegalArgumentException];
 * - every resolved step must stay inside the canonical root, so a symlink pointing out of it fails
 *   with [SecurityException];
 * - matching is case-insensitive and case-preserving: an exact name wins, otherwise an existing
 *   entry that differs only in case is reused, and new entries keep the spelling they were created with.
 */
internal class SandboxPath(root: File) {
    val root: File = root.canonicalFile
    private val rootPath: Path = this.root.toPath()

    /** The segments of [relPath]; the empty path names the root and is accepted only when [allowRoot]. */
    fun parse(relPath: String, allowRoot: Boolean = false): List<String> {
        if (relPath.isEmpty()) {
            require(allowRoot) { "Empty path" }
            return emptyList()
        }
        require('\u0000' !in relPath) { "NUL in path" }
        require('\\' !in relPath) { "Backslash in path: $relPath" }
        require(!relPath.startsWith('/')) { "Absolute path: $relPath" }
        val segments = relPath.split('/')
        for (segment in segments) {
            require(segment.isNotEmpty() && segment != "." && segment != "..") { "Invalid path: $relPath" }
        }
        return segments
    }

    /** The existing entry named by [segments], or null when some segment does not exist. */
    fun resolveExisting(segments: List<String>): File? {
        var current = root
        for (segment in segments) {
            current = match(current, segment) ?: return null
            checkInside(current)
        }
        return current
    }

    /**
     * The entry named by [segments], creating missing parent directories (`mkdir -p`); the last
     * segment is matched like the others but may not exist.
     */
    fun resolveForCreate(segments: List<String>): File {
        require(segments.isNotEmpty()) { "Empty path" }
        var current = root
        for ((index, segment) in segments.withIndex()) {
            val next = match(current, segment) ?: File(current, segment)
            checkInside(next)
            if (index < segments.lastIndex && !next.isDirectory) {
                if (exists(next)) throw IOException("Not a directory: ${relative(next)}")
                if (!next.mkdir() && !next.isDirectory) throw IOException("Cannot create ${relative(next)}")
            }
            current = next
        }
        return current
    }

    /** [file]'s path relative to the root, `/`-separated; empty for the root itself. */
    fun relative(file: File): String = rootPath.relativize(file.toPath()).joinToString("/")

    private fun match(dir: File, segment: String): File? {
        val exact = File(dir, segment)
        if (exists(exact)) return exact
        // Several case variants may predate the broker; pick one deterministically.
        return dir.list()?.filter { it.equals(segment, ignoreCase = true) }?.minOrNull()?.let { File(dir, it) }
    }

    private fun checkInside(file: File) {
        resolveChecked(file.toPath(), depth = 0)
    }

    /**
     * Resolves symlinks step-by-step so dangling, chained, or looping links pointing outside
     * [rootPath] are always caught (unlike [File.getCanonicalFile], which falls back to the
     * lexical path when `realpath` hits ENOENT on a dangling link).
     */
    private fun resolveChecked(path: Path, depth: Int): Path {
        if (depth > MAX_SYMLINK_DEPTH) throw SecurityException("Symlink loop escapes the game root")
        var normalized = path.toAbsolutePath().normalize()
        if (!normalized.startsWith(rootPath)) {
            normalized = canonicalizeExistingPrefix(normalized)
        }
        if (!normalized.startsWith(rootPath)) throw SecurityException("Path escapes the game root")
        if (normalized == rootPath) return rootPath
        val rel = rootPath.relativize(normalized)
        var cur = rootPath
        for (i in 0 until rel.nameCount) {
            cur = cur.resolve(rel.getName(i))
            if (Files.isSymbolicLink(cur)) {
                val target = Files.readSymbolicLink(cur)
                val resolved = cur.parent.resolve(target)
                val next = if (i + 1 < rel.nameCount) {
                    resolved.resolve(rel.subpath(i + 1, rel.nameCount))
                } else {
                    resolved
                }
                return resolveChecked(next, depth + 1)
            }
        }
        if (Files.exists(cur, LinkOption.NOFOLLOW_LINKS) && !cur.toRealPath().startsWith(rootPath)) {
            throw SecurityException("Path escapes the game root")
        }
        return cur
    }

    /**
     * Resolves OS-level ancestor symlinks (e.g. `/var -> /private/var`, `/sdcard -> /storage/emulated/0`)
     * by canonicalizing the deepest existing ancestor while keeping any trailing dangling/new segments.
     */
    private fun canonicalizeExistingPrefix(normalized: Path): Path {
        var existing: Path? = normalized
        val tail = ArrayDeque<Path>()
        while (existing != null && !Files.exists(existing)) {
            existing.fileName?.let { tail.addFirst(it) }
            existing = existing.parent
        }
        var resolved = existing?.toRealPath() ?: return normalized
        for (segment in tail) {
            resolved = resolved.resolve(segment)
        }
        return resolved.normalize()
    }

    private companion object {
        const val MAX_SYMLINK_DEPTH = 40
    }
}

/** Whether [file] exists, without following a final symlink. */
internal fun exists(file: File): Boolean = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

/**
 * Deletes [file] and, for a directory, everything below it. Symlinks are deleted, never followed,
 * so a link inside the tree cannot take files outside it along. Returns false when nothing existed.
 */
internal fun deleteTree(file: File): Boolean {
    if (!exists(file)) return false
    Files.walkFileTree(
        file.toPath(),
        object : SimpleFileVisitor<Path>() {
            override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(path)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        },
    )
    return true
}
