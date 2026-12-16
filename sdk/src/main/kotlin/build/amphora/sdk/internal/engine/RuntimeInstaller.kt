package build.amphora.sdk.internal.engine

import build.amphora.sdk.engine.InstalledRuntime
import build.amphora.sdk.engine.RuntimeArtifact
import build.amphora.sdk.engine.RuntimeManifest
import build.amphora.sdk.internal.AmphoraJson
import build.amphora.sdk.internal.io.deleteTree
import java.io.File
import java.io.IOException
import kotlinx.serialization.SerializationException

/** The archive or the tree it produced does not match what the recipe pins. */
internal class RuntimeMismatchException(message: String) : IOException(message)

/**
 * Turns a verified archive into an installed runtime: extract into a staging
 * directory, check the manifest and the totals against the recipe, then
 * rename into place. The final directory only ever appears complete, so
 * "the directory exists and its manifest matches" means "installed".
 */
internal class RuntimeInstaller(private val runtimes: File) {
    /** Extracts [archive]; [onProgress] gets compressed bytes consumed. */
    suspend fun install(archive: File, artifact: RuntimeArtifact, onProgress: (Long) -> Unit): InstalledRuntime {
        val staging = File(runtimes, ".staging-${artifact.name}")
        deleteTree(staging)
        staging.mkdirs()
        try {
            // Generous ceilings: an archive that keeps going past the recipe's totals is not ours.
            val counted =
                TarXz.extract(
                    archive,
                    staging,
                    maxFiles = artifact.files + 1,
                    maxBytes = artifact.bytes + MANIFEST_SLACK,
                    counts = { it != RuntimeManifest.FILE_NAME },
                    onProgress = onProgress,
                )
            val manifest =
                readManifest(staging) ?: throw RuntimeMismatchException("archive has no ${RuntimeManifest.FILE_NAME}")
            check(manifest, artifact)
            if (counted.files != manifest.files || counted.bytes != manifest.bytes) {
                throw RuntimeMismatchException(
                    "archive holds ${counted.files} files / ${counted.bytes} bytes, manifest says ${manifest.files} / ${manifest.bytes}",
                )
            }
            val target = File(runtimes, artifact.name)
            deleteTree(target)
            if (!staging.renameTo(target)) throw IOException("cannot move runtime into place")
            // After the move: a directory without write permission cannot be renamed everywhere.
            seal(target)
            return InstalledRuntime(manifest, target)
        } catch (e: Throwable) {
            runCatching { deleteTree(staging) }
            throw e
        }
    }

    /**
     * Prefixes link into the runtime (12 §3.3): files are already read-only,
     * and without write permission on the directories nothing in it can be
     * deleted, renamed or added either, should a write ever get past the
     * wineserver's copy-on-write. [deleteTree] restores it to delete.
     */
    private fun seal(root: File) {
        root.walkBottomUp().filter { it.isDirectory }.forEach { it.setWritable(false, false) }
    }

    /** Cheap check of an installed runtime: its manifest parses and matches. */
    fun installed(artifact: RuntimeArtifact): InstalledRuntime? {
        val dir = File(runtimes, artifact.name)
        val manifest = readManifest(dir) ?: return null
        return try {
            check(manifest, artifact)
            InstalledRuntime(manifest, dir).takeIf { it.loader.isFile && it.server.isFile }
        } catch (_: RuntimeMismatchException) {
            null
        }
    }

    /** Runtimes on disk other than [keep], plus leftovers of interrupted installs. */
    fun stale(keep: String): List<File> = stale(setOf(keep))

    /** Runtimes on disk other than [keep] names, plus leftovers of interrupted installs. */
    fun stale(keep: Set<String>): List<File> = runtimes.listFiles()?.filter { it.name !in keep }.orEmpty()

    private fun readManifest(dir: File): RuntimeManifest? {
        val file = File(dir, RuntimeManifest.FILE_NAME)
        if (!file.isFile) return null
        return try {
            AmphoraJson.decodeFromString(RuntimeManifest.serializer(), file.readText())
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun check(manifest: RuntimeManifest, artifact: RuntimeArtifact) {
        fun fail(what: String): Nothing = throw RuntimeMismatchException("manifest $what does not match the recipe")
        if (manifest.format !in SUPPORTED_FORMATS) fail("format ${manifest.format}")
        if (manifest.name != artifact.name) fail("name ${manifest.name}")
        if (manifest.files != artifact.files) fail("file count ${manifest.files}")
        if (manifest.bytes != artifact.bytes) fail("size ${manifest.bytes}")
        if (manifest.abi != "arm64-v8a") fail("abi ${manifest.abi}")
        val paths =
            listOf(manifest.loader, manifest.server) + manifest.libraryPath +
                listOfNotNull(
                    manifest.dxvk?.dir,
                    manifest.vkd3d?.dir,
                    manifest.mesa?.vulkanDriver,
                    manifest.mesa?.vulkanWrapper,
                    manifest.mesa?.wgl?.dir,
                    manifest.media?.pluginDir,
                    manifest.fossilize?.layer,
                    manifest.fossilize?.replayer,
                )
        for (path in paths) {
            try {
                TarReader.normalize(path, TarEntryType.File)
            } catch (_: TarFormatException) {
                fail("path $path")
            }
        }
    }

    private companion object {
        const val MANIFEST_SLACK = 1L shl 20
        val SUPPORTED_FORMATS = RuntimeManifest.FORMAT..2
    }
}
