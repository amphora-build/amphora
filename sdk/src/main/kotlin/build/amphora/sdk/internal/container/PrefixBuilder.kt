package build.amphora.sdk.internal.container

import build.amphora.sdk.container.PrefixRecord
import build.amphora.sdk.container.PrefixRegistrySnapshot
import build.amphora.sdk.engine.RedistManager
import build.amphora.sdk.internal.AmphoraJson
import build.amphora.sdk.internal.AmphoraLog
import build.amphora.sdk.internal.AmphoraPaths
import build.amphora.sdk.internal.io.deleteTree
import build.amphora.sdk.internal.io.linkTarget
import build.amphora.sdk.internal.io.readTextOrNull
import build.amphora.sdk.internal.io.renameIntoTrash
import build.amphora.sdk.internal.io.sameContent
import build.amphora.sdk.internal.io.tryEnableCasefold
import build.amphora.sdk.internal.io.writeTextAtomically
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.UUID

/** The slow parts of getting a prefix ready, for whoever shows progress. */
internal enum class PrepareStep { Template, Prefix, Mono }

/**
 * Makes a prefix from the template: directories, links and the few real files
 * are copied, nothing is run. `C:\users` is not part of the prefix: it lives
 * in `userdata/<id>` and is linked in, so rebuilding a prefix keeps saves.
 * Game-written registry keys survive too: their diff to the template they
 * came from (recorded in `.amphora/reg-baseline.json`) is replayed onto the
 * new template's `.reg` files ([WineRegistry]). User- and installer-placed
 * real files under `drive_c/` are carried over by content ownership (Wine
 * builtin/placeholder PE signatures and runtime graphics bundles always follow
 * the new template).
 *
 * ```
 * prefixes/<id>/
 * ├── .amphora/prefix.json                    [PrefixRecord]
 * ├── system.reg user.reg userdef.reg         real: the wineserver rewrites them whole
 * ├── dosdevices/{c:, z:, d:}
 * └── drive_c/
 *     ├── windows/system32/<dll>  →  runtimes/<name>/lib/wine/aarch64-windows/<dll>
 *     └── users  →  userdata/<id>
 * ```
 */
internal class PrefixBuilder(
    private val paths: AmphoraPaths,
    private val beforeCommit: (File) -> Unit = {},
    private val moveIntoPlace: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
) {
    /**
     * Replaces prefix [record].id by a fresh copy of [template]. The new
     * prefix is assembled next to the old one and renamed into place, so a
     * prefix directory is always complete. When [old] is a thin prefix, real
     * user/installer files under `drive_c/` are moved into staging with
     * rollback on failure.
     */
    fun rebuild(template: File, record: PrefixRecord, old: PrefixRecord? = null) {
        val id = record.id
        val dir = paths.prefix(id)
        val userdata = paths.userdata(id)
        keepUsers(dir, userdata)

        val staging = File(paths.prefixes, "$STAGING$id")
        if (Files.exists(staging.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Prefix $id still has unrecovered staging files")
        }
        if (!staging.mkdirs()) throw IOException("cannot create $staging")
        val moved = ArrayList<Pair<Path, Path>>()
        try {
            copyTemplate(template.toPath(), staging.toPath(), dir.toPath())
            if (old?.thin == true) {
                carryFiles(dir, staging, template, id, moved)
            }
            replayRegistry(dir, staging, id)
            if (!userdata.exists() && userdata.mkdirs()) {
                tryEnableCasefold(userdata)
            }
            mergeTree(File(template, USERS).toPath(), userdata.toPath())
            Files.createSymbolicLink(
                File(staging, USERS).toPath(),
                File(dir, USERS).toPath().parent.relativize(userdata.toPath()),
            )
            writeTextAtomically(
                File(staging, PrefixRecord.FILE),
                AmphoraJson.encodeToString(PrefixRecord.serializer(), record),
            )
            if (old?.thin == true) {
                File(dir, RedistManager.MARKER_FILE).readTextOrNull()?.let { redistsJson ->
                    writeTextAtomically(File(staging, RedistManager.MARKER_FILE), redistsJson)
                }
            }
            beforeCommit(staging)
            val trashed = renameIntoTrash(dir, paths.trash)
            if (trashed == null && (dir.exists() || Files.isSymbolicLink(dir.toPath()))) {
                throw IOException("cannot move old prefix $id into trash")
            }
            if (!moveIntoPlace(staging, dir)) {
                if (trashed != null) moveIntoPlace(trashed, dir)
                throw IOException("cannot move prefix $id into place")
            }
            moved.clear()
            trashed?.let { runCatching { deleteTree(it) } }
            val pendingReg = File(userdata, PENDING_REG_DIR)
            if (pendingReg.exists()) runCatching { deleteTree(pendingReg) }
        } catch (e: Throwable) {
            if (Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                if (rollback(moved)) runCatching { deleteTree(staging) }
            } else {
                AmphoraLog.w("prefix $id: keeping staging for roll-forward after commit failure", e)
            }
            throw e
        }
    }

    /**
     * Reconciles what interrupted rebuilds left behind:
     * - If the live prefix still exists, user files already moved into staging
     *   are restored back into the prefix before staging is deleted.
     * - If the live prefix is gone (crash or double-rename failure right after
     *   moving the old prefix to trash) and staging has a complete, matching
     *   `prefix.json`, staging is rolled forward into place so carried files are
     *   never lost.
     * - Otherwise (incomplete staging or mismatched record), staging is deleted
     *   outright so carried files never resurrect.
     */
    fun cleanUp() {
        paths.prefixes.listFiles { file -> file.name.startsWith(STAGING) }?.forEach { staging ->
            val id = staging.name.removePrefix(STAGING)
            val prefix = File(paths.prefixes, id)
            when {
                id.isNotEmpty() && Files.isDirectory(prefix.toPath(), LinkOption.NOFOLLOW_LINKS) -> {
                    runCatching {
                        recoverStagingFiles(staging, prefix, id)
                        deleteTree(staging)
                    }
                        .onFailure { AmphoraLog.w("prefix $id: failed to recover leftover staging", it) }
                }
                id.isNotEmpty() &&
                    !Files.exists(prefix.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    isCompleteStaging(staging, id) -> {
                    if (staging.renameTo(prefix)) {
                        AmphoraLog.w("prefix $id: rolled forward complete staging after interrupted commit")
                    } else {
                        AmphoraLog.w("prefix $id: failed to roll forward complete staging; keeping for retry")
                    }
                }
                else -> runCatching { deleteTree(staging) }
            }
        }
    }

    private fun isCompleteStaging(staging: File, id: String): Boolean {
        val raw = File(staging, PrefixRecord.FILE).readTextOrNull() ?: return false
        val record =
            runCatching { AmphoraJson.decodeFromString(PrefixRecord.serializer(), raw) }.getOrNull() ?: return false
        return record.id == id
    }

    /**
     * Moves non-Wine user/installer real files from [oldDir]/drive_c into
     * [staging]/drive_c following rules R1–R6:
     * - R1: excluded subtrees are skipped wholesale.
     * - R2: any PE carrying Wine's builtin/placeholder signature is dropped.
     * - R3: paths absent from the new template (case-insensitively) are moved.
     * - R4: existing real files/directories in the new template win.
     * - R5: symlinks in the new template are replaced only when the old file is
     *       a non-Wine PE, the template link points to a Wine-marked file, and
     *       the filename is not a runtime-managed graphics DLL.
     * - R6: any other file colliding with a template symlink yields to template.
     */
    private fun carryFiles(
        oldDir: File,
        staging: File,
        template: File,
        id: String,
        moved: MutableList<Pair<Path, Path>>,
    ) {
        val fromRoot = File(oldDir, DRIVE_C).toPath()
        val intoRoot = File(staging, DRIVE_C).toPath()
        val templateRoot = File(template, DRIVE_C).toPath()
        if (!Files.isDirectory(fromRoot, LinkOption.NOFOLLOW_LINKS)) return
        if (!Files.isDirectory(intoRoot, LinkOption.NOFOLLOW_LINKS)) return

        val dirIndex = HashMap<Path, MutableMap<String, String>>()
        val resolvedDirs = HashMap<Path, Path>()
        resolvedDirs[fromRoot] = intoRoot

        var carried = 0
        var carriedBytes = 0L
        var droppedBuiltins = 0
        var keptTemplate = 0

        Files.walkFileTree(
            fromRoot,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir == fromRoot) return FileVisitResult.CONTINUE
                    val rel = fromRoot.relativize(dir)
                    if (isExcluded(rel)) return FileVisitResult.SKIP_SUBTREE
                    val parentInto = resolvedDirs[dir.parent] ?: return FileVisitResult.SKIP_SUBTREE
                    val target = resolveChild(parentInto, dir.fileName.toString(), dirIndex)
                    if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                        if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                            keptTemplate++
                            return FileVisitResult.SKIP_SUBTREE
                        }
                    } else {
                        Files.createDirectory(target)
                        indexDir(parentInto, dirIndex)[target.fileName.toString().lowercase(Locale.ROOT)] =
                            target.fileName.toString()
                    }
                    resolvedDirs[dir] = target
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
                    val parentInto = resolvedDirs[file.parent] ?: return FileVisitResult.CONTINUE
                    if (isWineMarked(file)) {
                        droppedBuiltins++
                        return FileVisitResult.CONTINUE
                    }
                    val srcName = file.fileName.toString()
                    val dest = resolveChild(parentInto, srcName, dirIndex)
                    val destExists = Files.exists(dest, LinkOption.NOFOLLOW_LINKS)
                    if (!destExists) {
                        moveWithRecord(file, dest, moved)
                        indexDir(parentInto, dirIndex)[dest.fileName.toString().lowercase(Locale.ROOT)] =
                            dest.fileName.toString()
                        carried++
                        carriedBytes += attrs.size()
                        return FileVisitResult.CONTINUE
                    }
                    if (!Files.isSymbolicLink(dest)) {
                        // R4: template real file/dir (or an earlier case-duplicate already moved in) wins.
                        if (!dest.fileName.toString().equals(srcName, ignoreCase = false)) {
                            AmphoraLog.w("prefix $id: skipping case-colliding file ${fromRoot.relativize(file)}")
                        }
                        keptTemplate++
                        return FileVisitResult.CONTINUE
                    }
                    // R5 / R6: collision against a template symlink.
                    val lowerName = dest.fileName.toString().lowercase(Locale.ROOT)
                    val templateEntry = templateRoot.resolve(intoRoot.relativize(dest))
                    val canOverride =
                        isPe(file) &&
                            lowerName !in GRAPHICS_DLLS &&
                            isWineMarked(templateEntry)
                    if (!canOverride) {
                        keptTemplate++
                        return FileVisitResult.CONTINUE
                    }
                    moveWithRecord(file, dest, moved)
                    carried++
                    carriedBytes += attrs.size()
                    return FileVisitResult.CONTINUE
                }
            },
        )

        if (carried > 0 || droppedBuiltins > 0) {
            AmphoraLog.i(
                "prefix $id: carried $carried files ($carriedBytes bytes), " +
                    "dropped $droppedBuiltins wine builtins, $keptTemplate kept template",
            )
        }
    }

    private fun moveWithRecord(src: Path, dest: Path, moved: MutableList<Pair<Path, Path>>) {
        src.parent?.toFile()?.setWritable(true, true)
        dest.parent?.toFile()?.setWritable(true, true)
        Files.move(src, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        moved += src to dest
    }

    private fun rollback(moved: List<Pair<Path, Path>>): Boolean {
        var complete = true
        for (i in moved.indices.reversed()) {
            val (from, to) = moved[i]
            runCatching {
                if (Files.exists(to, LinkOption.NOFOLLOW_LINKS)) {
                    from.parent?.toFile()?.setWritable(true, true)
                    Files.move(to, from, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                }
            }.onFailure {
                complete = false
                AmphoraLog.w("Keeping staging: failed to restore $from", it)
            }
        }
        return complete
    }

    private fun recoverStagingFiles(staging: File, prefix: File, id: String) {
        val stagingDrive = File(staging, DRIVE_C).toPath()
        val prefixDrive = File(prefix, DRIVE_C).toPath()
        if (Files.notExists(stagingDrive, LinkOption.NOFOLLOW_LINKS)) return
        if (!Files.isDirectory(stagingDrive, LinkOption.NOFOLLOW_LINKS) ||
            !Files.isDirectory(prefixDrive, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw IOException("Cannot recover prefix $id: invalid drive_c")
        }

        var recovered = 0
        Files.walkFileTree(
            stagingDrive,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir == stagingDrive) return FileVisitResult.CONTINUE
                    val rel = stagingDrive.relativize(dir)
                    if (isExcluded(rel)) return FileVisitResult.SKIP_SUBTREE
                    val destDir = prefixDrive.resolve(rel)
                    if (Files.exists(destDir, LinkOption.NOFOLLOW_LINKS) &&
                        !Files.isDirectory(destDir, LinkOption.NOFOLLOW_LINKS)
                    ) {
                        throw IOException("Recovery blocked by $destDir")
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
                    val rel = stagingDrive.relativize(file)
                    val dest = prefixDrive.resolve(rel)
                    if (!ensureRealParentDirs(
                            prefixDrive,
                            dest.parent,
                        )
                    ) {
                        throw IOException("Unsafe recovery path: $dest")
                    }
                    val exists = Files.exists(dest, LinkOption.NOFOLLOW_LINKS)
                    if (exists && !(Files.isSymbolicLink(dest) && !isWineMarked(file))) {
                        if (!isWineMarked(file) && (
                                !Files.isRegularFile(dest, LinkOption.NOFOLLOW_LINKS) ||
                                    !sameContent(file.toFile(), dest.toFile())
                                )
                        ) {
                            throw IOException("Conflicting recovery file: $dest")
                        }
                        return FileVisitResult.CONTINUE
                    }
                    file.parent?.toFile()?.setWritable(true, true)
                    dest.parent?.toFile()?.setWritable(true, true)
                    Files.move(file, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    recovered++
                    return FileVisitResult.CONTINUE
                }
            },
        )
        if (recovered > 0) {
            AmphoraLog.w("prefix $id: recovered $recovered files from interrupted rebuild")
        }
    }

    /** Ensures every directory from [root] down to [dir] is a real directory (never crossing symlinks). */
    private fun ensureRealParentDirs(root: Path, dir: Path?): Boolean {
        if (dir == null || dir == root) return true
        val rel = root.relativize(dir)
        var cur = root
        for (i in 0 until rel.nameCount) {
            cur = cur.resolve(rel.getName(i))
            if (Files.exists(cur, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(cur, LinkOption.NOFOLLOW_LINKS)) return false
            } else {
                Files.createDirectory(cur)
            }
        }
        return true
    }

    private fun indexDir(dir: Path, cache: MutableMap<Path, MutableMap<String, String>>): MutableMap<String, String> =
        cache.getOrPut(dir) {
            val map = HashMap<String, String>()
            Files.newDirectoryStream(dir).use { stream ->
                for (entry in stream) {
                    val name = entry.fileName.toString()
                    map.putIfAbsent(name.lowercase(Locale.ROOT), name)
                }
            }
            map
        }

    private fun resolveChild(parent: Path, name: String, cache: MutableMap<Path, MutableMap<String, String>>): Path {
        val existing = indexDir(parent, cache)[name.lowercase(Locale.ROOT)]
        return parent.resolve(existing ?: name)
    }

    private fun isExcluded(rel: Path): Boolean {
        val parts = List(rel.nameCount) { rel.getName(it).toString().lowercase(Locale.ROOT) }
        return EXCLUDED_SUBTREES.any { prefix ->
            parts.size >= prefix.size && prefix.indices.all { parts[it] == prefix[it] }
        }
    }

    /**
     * Replays registry entries the game wrote onto [staging]'s fresh copies
     * ([WineRegistry]): a 3-way diff against the old prefix's recorded
     * baseline, or a conservative 2-way fallback where it has none. Then
     * records the fresh templates' scope as the new baseline. Each `.reg` is
     * parsed once; an unreadable file never fails the rebuild, it just leaves
     * the template's clean copy (or no baseline scope) behind.
     */
    private fun replayRegistry(dir: File, staging: File, id: String) {
        val templates = REG_FILES.associateWith { readRegistry(File(staging, it), id) }
        val baseline = readBaseline(dir, id)
        val pendingDir = File(paths.userdata(id), PENDING_REG_DIR)
        var values = 0
        var sections = 0
        var updatedUser = templates[WineRegistry.REG_USER]
        var updatedSystem = templates[WineRegistry.REG_SYSTEM]
        var oldSystem: WineRegistry.RegistryFile? = null
        for ((name, template) in templates) {
            template ?: continue
            var current = template
            val old = readRegistry(File(dir, name), id)
            if (name == WineRegistry.REG_SYSTEM) oldSystem = old
            if (old != null) {
                val scope = baseline?.scope(name)
                val patch = if (scope !=
                    null
                ) {
                    WineRegistry.diff(scope, old)
                } else {
                    WineRegistry.diffFallback(template, old)
                }
                if (!patch.empty) {
                    current = WineRegistry.applyPatch(current, patch)
                    values += patch.valueCount
                    sections += patch.sections.size
                }
            }
            val pendingText = File(pendingDir, name).readTextOrNull()
            if (pendingText != null) {
                val pendingPatch =
                    try {
                        WineRegistry.parseEligiblePatch(pendingText)
                    } catch (e: WineRegistry.FormatException) {
                        AmphoraLog.w("prefix $id: ignoring unreadable pending registry $name", e)
                        null
                    }
                if (pendingPatch != null && !pendingPatch.empty) {
                    current = WineRegistry.applyPatch(current, pendingPatch)
                    values += pendingPatch.valueCount
                    sections += pendingPatch.sections.size
                }
            }
            if (name == WineRegistry.REG_SYSTEM) {
                updatedSystem = current
            } else {
                updatedUser = current
            }
        }
        if (updatedUser !== templates[WineRegistry.REG_USER] && updatedUser != null) {
            writeTextAtomically(File(staging, WineRegistry.REG_USER), WineRegistry.emit(updatedUser))
        }
        updatedSystem?.let { system ->
            // Match Valve Proton: preserve the prefix's MachineGuid across rebuilds, or mint a
            // fresh UUID for a new prefix so games do not share the template's MachineGuid.
            val guid = oldSystem
                ?.let { WineRegistry.readStringValue(it, CRYPTOGRAPHY_KEY, MACHINE_GUID) }
                ?.takeIf { it.isNotBlank() }
                ?: UUID.randomUUID().toString()
            val guidSection = WineRegistry.RegistrySection(CRYPTOGRAPHY_KEY.split('\\')).apply {
                put(MACHINE_GUID, WineRegistry.stringValue(guid))
            }
            val vcSections = oldSystem?.let { WineRegistry.preservedVcRuntimeSections(it, system) }.orEmpty()
            val withPreserved =
                WineRegistry.applyPatch(system, WineRegistry.RegistryPatch(listOf(guidSection) + vcSections))
            writeTextAtomically(File(staging, WineRegistry.REG_SYSTEM), WineRegistry.emit(withPreserved))
        }
        if (sections > 0) AmphoraLog.i("prefix $id: replayed $values registry values in $sections keys")
        if (templates.values.any { it != null }) {
            writeTextAtomically(
                File(staging, WineRegistry.BASELINE_FILE),
                WineRegistry.encodeBaseline(templates[WineRegistry.REG_USER], templates[WineRegistry.REG_SYSTEM]),
            )
        }
    }

    /** The old prefix's baseline, or null when it has none or it cannot be used. */
    private fun readBaseline(dir: File, id: String): WineRegistry.RegistryBaseline? {
        val text = File(dir, WineRegistry.BASELINE_FILE).readTextOrNull() ?: return null
        return try {
            WineRegistry.decodeBaseline(text)
        } catch (e: WineRegistry.FormatException) {
            AmphoraLog.w("prefix $id: ignoring unusable registry baseline", e)
            null
        }
    }

    /** A parsed `.reg` file, or null when it is missing or not a registry file. */
    private fun readRegistry(file: File, id: String): WineRegistry.RegistryFile? {
        val text = file.readTextOrNull() ?: return null
        return try {
            WineRegistry.parse(text)
        } catch (e: WineRegistry.FormatException) {
            AmphoraLog.w("prefix $id: cannot read $file, not a registry file", e)
            null
        }
    }

    /**
     * A prefix Wine filled itself (before thin prefixes) has a real
     * `C:\users`: move it out before the prefix is replaced, so its saves
     * are not lost with it.
     */
    private fun keepUsers(prefix: File, userdata: File) {
        val users = File(prefix, USERS).toPath()
        if (!Files.isDirectory(users, LinkOption.NOFOLLOW_LINKS)) return
        if (!Files.exists(userdata.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            userdata.parentFile?.mkdirs()
            if (users.toFile().renameTo(userdata)) return
        }
        mergeTree(users, userdata.toPath())
    }

    /**
     * Copies the template tree at [from] into [into], which will end up at
     * [finalDir]. Links are rewritten for the new place: one that pointed
     * inside the template (`dosdevices/c:`) points inside the prefix, and
     * relative links stay relative.
     */
    private fun copyTemplate(from: Path, into: Path, finalDir: Path) {
        val driveC = from.resolve(DRIVE_C)
        val users = from.resolve(USERS)
        val server = from.resolve(PrefixTemplates.SERVER_DIR)
        Files.walkFileTree(
            from,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir == users || dir == server) return FileVisitResult.SKIP_SUBTREE
                    val dest = into.resolve(from.relativize(dir).toString())
                    Files.createDirectories(dest)
                    if (dir == driveC) tryEnableCasefold(dest.toFile())
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val relative = from.relativize(file).toString()
                    val dest = into.resolve(relative)
                    when {
                        attrs.isSymbolicLink -> {
                            val raw = Files.readSymbolicLink(file)
                            if (raw.isAbsolute) {
                                Files.createSymbolicLink(dest, raw)
                            } else {
                                val target = linkTarget(file)
                                val moved =
                                    if (target.startsWith(from)) {
                                        finalDir.resolve(from.relativize(target).toString())
                                    } else {
                                        target
                                    }
                                Files.createSymbolicLink(dest, finalDir.resolve(relative).parent.relativize(moved))
                            }
                        }
                        attrs.isRegularFile -> Files.copy(file, dest)
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }

    /** Restores missing `C:\users` template directories/symlinks into [userdata] without overwriting saves. */
    fun repairUserdata(template: File, userdata: File) {
        mergeTree(File(template, USERS).toPath(), userdata.toPath())
    }

    /** Copies what [from] has and [into] lacks; nothing in [into] is overwritten. */
    private fun mergeTree(from: Path, into: Path) {
        if (!Files.isDirectory(from, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(into)
            return
        }
        Files.walkFileTree(
            from,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val dest = into.resolve(from.relativize(dir).toString())
                    if (Files.isDirectory(dest)) return FileVisitResult.CONTINUE
                    // Something else took the directory's name in the user's data: leave theirs.
                    if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) return FileVisitResult.SKIP_SUBTREE
                    Files.createDirectories(dest)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val dest = into.resolve(from.relativize(file).toString())
                    if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) return FileVisitResult.CONTINUE
                    when {
                        attrs.isSymbolicLink -> Files.createSymbolicLink(dest, Files.readSymbolicLink(file))
                        attrs.isRegularFile -> Files.copy(file, dest)
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
    }

    /**
     * Exports game-written registry keys (`Software\<vendor>\...`, excluding Wine/OS/Microsoft)
     * from prefix [id] as standalone `WINE REGISTRY Version 2` texts. Falls back to pending
     * restored diffs when the prefix has not been initialized yet.
     */
    fun exportRegistry(id: String, templateDir: File?): PrefixRegistrySnapshot {
        val dir = paths.prefix(id)
        val pendingDir = File(paths.userdata(id), PENDING_REG_DIR)
        val baseline = readBaseline(dir, id)

        fun exportOne(name: String): String? {
            val current = readRegistry(File(dir, name), id)
            if (current != null) {
                val scope = baseline?.scope(name)
                val patch =
                    when {
                        scope != null -> WineRegistry.diff(scope, current)
                        templateDir != null -> {
                            val tpl = readRegistry(File(templateDir, name), id)
                            if (tpl != null) {
                                WineRegistry.diffFallback(tpl, current)
                            } else {
                                WineRegistry.RegistryPatch(
                                    current.sections.filter {
                                        WineRegistry.isEligible(it.components)
                                    }.map { it.copy() },
                                )
                            }
                        }
                        else -> WineRegistry.RegistryPatch(
                            current.sections.filter { WineRegistry.isEligible(it.components) }.map { it.copy() },
                        )
                    }
                return if (patch.empty) null else WineRegistry.emitPatch(patch)
            }
            val pendingText = File(pendingDir, name).readTextOrNull() ?: return null
            val pendingPatch =
                try {
                    WineRegistry.parseEligiblePatch(pendingText)
                } catch (_: WineRegistry.FormatException) {
                    return null
                }
            return if (pendingPatch.empty) null else WineRegistry.emitPatch(pendingPatch)
        }

        return PrefixRegistrySnapshot(
            userReg = exportOne(WineRegistry.REG_USER),
            systemReg = exportOne(WineRegistry.REG_SYSTEM),
        )
    }

    /**
     * Imports game-written registry keys from [snapshot] into prefix [id]. Only [WineRegistry.isEligible]
     * sections are accepted. Applies directly to an initialized prefix, or stages under
     * `userdata/<id>/.amphora-pending-reg/` to be replayed on first prefix creation.
     */
    fun importRegistry(id: String, snapshot: PrefixRegistrySnapshot) {
        if (snapshot.isEmpty) return
        val dir = paths.prefix(id)
        val userdata = paths.userdata(id)
        val pendingDir = File(userdata, PENDING_REG_DIR)

        // Parse and validate every hive before mutating anything on disk.
        val parsed =
            listOf(
                WineRegistry.REG_USER to snapshot.userReg,
                WineRegistry.REG_SYSTEM to snapshot.systemReg,
            ).mapNotNull { (name, rawText) ->
                if (rawText.isNullOrBlank()) return@mapNotNull null
                val patch =
                    try {
                        WineRegistry.parseEligiblePatch(rawText)
                    } catch (e: WineRegistry.FormatException) {
                        throw IOException("Invalid registry backup for $name: ${e.message}", e)
                    }
                if (patch.empty) null else name to patch
            }
        if (parsed.isEmpty()) return

        // Prepare live/pending writes before applying so a parse/read error on the second hive
        // never leaves the first hive half-updated.
        data class PreparedWrite(
            val liveFile: File?,
            val originalLiveBytes: ByteArray?,
            val pendingFile: File,
            val content: String,
        )
        val writes =
            parsed.map { (name, patch) ->
                val liveFile = File(dir, name)
                val live = readRegistry(liveFile, id)
                val pendingFile = File(pendingDir, name)
                if (live != null) {
                    val originalBytes = runCatching { liveFile.readBytes() }.getOrNull()
                    val merged = WineRegistry.applyPatch(live, patch)
                    PreparedWrite(liveFile, originalBytes, pendingFile, WineRegistry.emit(merged))
                } else {
                    PreparedWrite(null, null, pendingFile, WineRegistry.emitPatch(patch))
                }
            }

        val writtenLive = ArrayList<Pair<File, ByteArray?>>(writes.size)
        try {
            for (w in writes) {
                if (w.liveFile != null) {
                    writeTextAtomically(w.liveFile, w.content)
                    writtenLive += w.liveFile to w.originalLiveBytes
                    w.pendingFile.delete()
                } else {
                    if (!pendingDir.isDirectory && !pendingDir.mkdirs()) {
                        throw IOException("Cannot create pending registry dir: ${pendingDir.path}")
                    }
                    writeTextAtomically(w.pendingFile, w.content)
                }
            }
        } catch (t: Throwable) {
            for ((file, original) in writtenLive) {
                if (original != null) {
                    runCatching { writeTextAtomically(file, original.toString(Charsets.UTF_8)) }
                }
            }
            throw t
        }
    }

    internal companion object {
        const val STAGING = ".staging-"
        const val PENDING_REG_DIR = ".amphora-pending-reg"
        const val DRIVE_C = "drive_c"
        const val USERS = "drive_c/users"

        /** The `.reg` files a rebuild replays (`userdef.reg` holds nothing a game writes). */
        val REG_FILES = listOf(WineRegistry.REG_USER, WineRegistry.REG_SYSTEM)
        private const val CRYPTOGRAPHY_KEY = "Software\\Microsoft\\Cryptography"
        private const val MACHINE_GUID = "MachineGuid"

        /**
         * Subtrees under `drive_c/` that never carry across a rebuild: managed
         * independently (`users`, `windows/mono`), tied to non-replayed OS
         * registry subtrees (`Microsoft.NET`, `assembly`, `winsxs`,
         * `Installer`, `Package Cache`), or ephemeral (`temp`, `logs`).
         */
        private val EXCLUDED_SUBTREES =
            listOf(
                listOf("users"),
                listOf("windows", "mono"),
                listOf("windows", "microsoft.net"),
                listOf("windows", "assembly"),
                listOf("windows", "winsxs"),
                listOf("windows", "installer"),
                listOf("windows", "temp"),
                listOf("windows", "logs"),
                listOf("programdata", "package cache"),
            )

        /**
         * Direct3D / OpenGL translation DLLs owned by the runtime bundle
         * (DXVK, vkd3d-proton, Mesa WGL). Even if a future runtime drops one
         * back to a Wine builtin symlink, a carried copy in system32/syswow64
         * must never shadow the runtime's version.
         */
        private val GRAPHICS_DLLS =
            setOf(
                "d3d8.dll",
                "d3d9.dll",
                "d3d10.dll",
                "d3d10_1.dll",
                "d3d10core.dll",
                "d3d11.dll",
                "dxgi.dll",
                "d3d12.dll",
                "d3d12core.dll",
                "opengl32.dll",
                "libgallium_wgl.dll",
            )

        private const val PE_HEADER_PROBE_BYTES = 0x60
        private const val WINE_SIG_OFFSET = 0x40
        private val WINE_BUILTIN_SIG = "Wine builtin DLL\u0000".encodeToByteArray()
        private val WINE_PLACEHOLDER_SIG = "Wine placeholder DLL\u0000".encodeToByteArray()

        /** True when [file] starts with the PE `MZ` header magic. */
        internal fun isPe(file: Path): Boolean {
            val header = readHeader(file, 2) ?: return false
            return header.size >= 2 && header[0] == 'M'.code.toByte() && header[1] == 'Z'.code.toByte()
        }

        /**
         * True when [file] is a PE image carrying Wine's `builtin_signature` or
         * `fakedll_signature` right after `IMAGE_DOS_HEADER` (offset `0x40`,
         * matching `dlls/ntdll/loader.c:build_module` and
         * `dlls/setupapi/fakedll.c`). Follows symlinks so callers can inspect a
         * template link's target directly.
         */
        internal fun isWineMarked(file: Path): Boolean {
            val header = readHeader(file, PE_HEADER_PROBE_BYTES) ?: return false
            if (header.size < WINE_SIG_OFFSET + WINE_BUILTIN_SIG.size) return false
            if (header[0] != 'M'.code.toByte() || header[1] != 'Z'.code.toByte()) return false
            return matchesAt(header, WINE_SIG_OFFSET, WINE_BUILTIN_SIG) ||
                matchesAt(header, WINE_SIG_OFFSET, WINE_PLACEHOLDER_SIG)
        }

        private fun readHeader(file: Path, maxBytes: Int): ByteArray? = try {
            if (!Files.isRegularFile(file)) return null
            Files.newInputStream(file).use { input ->
                val buf = ByteArray(maxBytes)
                var offset = 0
                while (offset < maxBytes) {
                    val n = input.read(buf, offset, maxBytes - offset)
                    if (n < 0) break
                    offset += n
                }
                if (offset == maxBytes) buf else buf.copyOf(offset)
            }
        } catch (_: IOException) {
            null
        }

        private fun matchesAt(buf: ByteArray, offset: Int, sig: ByteArray): Boolean {
            if (buf.size < offset + sig.size) return false
            for (i in sig.indices) {
                if (buf[offset + i] != sig[i]) return false
            }
            return true
        }
    }
}
