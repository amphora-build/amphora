package build.amphora.plugin.fixture

import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import build.amphora.plugin.FileBroker
import build.amphora.plugin.FileListPage
import build.amphora.plugin.FileStat
import build.amphora.plugin.IFileBroker
import build.amphora.plugin.IInstallCallback
import build.amphora.plugin.InstallCallback
import build.amphora.plugin.InstallProgress
import build.amphora.plugin.InstallState
import java.io.File
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** A broker on a temp directory that records opens and can fail the next ones. */
class FakeBroker(val root: File) : IFileBroker {
    val opened = mutableListOf<String>()
    var openFailures = ArrayDeque<Exception>()

    override fun open(relPath: String, mode: Int): ParcelFileDescriptor {
        openFailures.removeFirstOrNull()?.let { throw it }
        synchronized(opened) { opened += relPath }
        return ParcelFileDescriptor(null)
    }

    override fun rename(fromRel: String, toRel: String): Boolean = File(root, fromRel).renameTo(File(root, toRel))

    override fun delete(relPath: String, recursive: Boolean): Boolean = File(root, relPath).deleteRecursively()

    override fun stat(relPath: String): FileStat? = File(root, relPath).takeIf(File::exists)?.let {
        FileStat().apply {
            this.relPath = relPath
            sizeBytes = it.length()
            isDir = it.isDirectory
        }
    }

    override fun list(relPath: String, pageToken: String?, pageSize: Int): FileListPage = FileListPage()

    override fun allocatableBytes(): Long = Long.MAX_VALUE

    override fun asBinder(): IBinder = Binder()
}

/** The installer's file output for tests: asks the broker (to exercise its failures), writes below its root. */
fun fakeOutput(sink: FileBroker, path: String): OutputStream {
    sink.open(path, 0)
    val root = (sink.remote as FakeBroker).root
    return File(root, path).apply { parentFile!!.mkdirs() }.outputStream()
}

/** Queues every state; [await] consumes up to the first state with the given status. */
class FakeCallback : IInstallCallback {
    val states = LinkedBlockingQueue<InstallState>()
    val history = mutableListOf<InstallState>()
    val progress = mutableListOf<InstallProgress>()

    override fun onProgress(p: InstallProgress) {
        synchronized(progress) { progress += p }
    }

    override fun onState(s: InstallState) {
        synchronized(history) { history += s }
        states.put(s)
    }

    override fun asBinder(): IBinder = Binder()

    fun await(status: Int): InstallState {
        while (true) {
            val s = states.poll(10, TimeUnit.SECONDS) ?: error("No state $status; saw ${history.map { it.status }}")
            if (s.status == status) return s
        }
    }

    fun wrap(): InstallCallback = InstallCallback(this)
}
