// Implemented by the host and handed to the plugin; the plugin only ever sees
// paths relative to the game root. Methods are only ever appended.
package build.amphora.plugin;

import android.os.ParcelFileDescriptor;
import build.amphora.plugin.FileListPage;
import build.amphora.plugin.FileStat;

interface IFileBroker {
    /**
     * Opens a file below the game root; mode takes ParcelFileDescriptor.MODE_* flags.
     * Rejects absolute paths, "..", NUL and symlink escapes; MODE_CREATE implies mkdir -p of the parents;
     * case is preserved on create and matched case-insensitively on lookup.
     */
    ParcelFileDescriptor open(String relPath, int mode);

    /** Atomic rename within the root (e.g. ".part" to the final name); implies mkdir -p of the target parent. */
    boolean rename(String fromRel, String toRel);

    /** Deletes a file, or a directory when recursive is true. */
    boolean delete(String relPath, boolean recursive);

    /** Metadata, or null when the path does not exist. */
    @nullable FileStat stat(String relPath);

    /** One page of a directory listing (<= 64 KB). */
    FileListPage list(String relPath, @nullable String pageToken, int pageSize);

    /** Bytes the host volume can still allocate (StorageManager.getAllocatableBytes). */
    long allocatableBytes();
}
