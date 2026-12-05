package build.amphora.plugin

import android.os.ParcelFileDescriptor
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Plugin-side wrapper around the host's [IFileBroker]. Paths are relative to the game root.
 * A `DeadObjectException` from any call means the host died: move the task to
 * `STATUS_WAITING_HOST` and wait for `attachInstall` with a new broker; fds already open stay valid.
 */
public class FileBroker(
    /** The host's broker. */
    public val remote: IFileBroker,
) {
    /** Opens [relPath] with `ParcelFileDescriptor.MODE_*` flags; `MODE_CREATE` implies `mkdir -p`. */
    public fun open(relPath: String, mode: Int): ParcelFileDescriptor = remote.open(relPath, mode)

    /** Read-only channel on [relPath]; closing it closes the descriptor. */
    public fun openReadChannel(relPath: String): FileChannel =
        ParcelFileDescriptor.AutoCloseInputStream(open(relPath, ParcelFileDescriptor.MODE_READ_ONLY)).channel

    /**
     * Write-only channel on [relPath], created if missing and never truncated, for positional
     * (out-of-order chunk) writes via `FileChannel.write(buffer, position)`; closing it closes the descriptor.
     */
    public fun openWriteChannel(relPath: String): FileChannel =
        ParcelFileDescriptor.AutoCloseOutputStream(open(relPath, WRITE_MODE)).channel

    /** Writes all of [data] at [offset] in [relPath] (one broker call; hold a channel for many chunks). */
    public fun writeAt(relPath: String, offset: Long, data: ByteBuffer): Int =
        openWriteChannel(relPath).use { channel ->
            var written = 0
            while (data.hasRemaining()) written += channel.write(data, offset + written)
            written
        }

    /** Atomically renames within the root; implies `mkdir -p` of the target parent. */
    public fun rename(fromRel: String, toRel: String): Boolean = remote.rename(fromRel, toRel)

    /** Deletes a file, or a directory tree when [recursive]. */
    public fun delete(relPath: String, recursive: Boolean = false): Boolean = remote.delete(relPath, recursive)

    /** Metadata, or null when [relPath] does not exist. */
    public fun stat(relPath: String): FileStat? = remote.stat(relPath)

    /** One page of the listing of [relPath]. */
    public fun list(
        relPath: String,
        pageToken: String? = null,
        pageSize: Int = PluginContract.DEFAULT_PAGE_SIZE,
    ): FileListPage = remote.list(relPath, pageToken, pageSize)

    /** Every entry of [relPath], following page tokens. */
    public fun listAll(relPath: String): List<FileStat> {
        val all = mutableListOf<FileStat>()
        var token: String? = null
        do {
            val page = list(relPath, token)
            page.entries?.let(all::addAll)
            token = page.nextPageToken
        } while (token != null)
        return all
    }

    /** Bytes the host volume can still allocate. */
    public fun allocatableBytes(): Long = remote.allocatableBytes()

    private companion object {
        const val WRITE_MODE = ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE
    }
}
