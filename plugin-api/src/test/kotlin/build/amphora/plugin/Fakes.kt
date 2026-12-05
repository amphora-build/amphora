package build.amphora.plugin

import android.os.DeadObjectException
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import java.io.FileDescriptor

/** An IBinder that records death links and can be killed. */
class FakeBinder(var alive: Boolean = true) : IBinder {
    val recipients = mutableListOf<IBinder.DeathRecipient>()
    val unlinked = mutableListOf<IBinder.DeathRecipient>()

    fun die() {
        alive = false
        recipients.toList().forEach { it.binderDied() }
    }

    override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
        if (!alive) throw RemoteException()
        recipients += recipient
    }

    override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int): Boolean {
        unlinked += recipient
        return recipients.remove(recipient)
    }

    override fun getInterfaceDescriptor(): String? = null

    override fun pingBinder(): Boolean = alive

    override fun isBinderAlive(): Boolean = alive

    override fun queryLocalInterface(descriptor: String): IInterface? = null

    override fun dump(fd: FileDescriptor, args: Array<out String>?) = Unit

    override fun dumpAsync(fd: FileDescriptor, args: Array<out String>?) = Unit

    override fun transact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = false
}

/** Records every callback; throws DeadObjectException once [dead]. */
class FakeInstallCallback(val binder: FakeBinder = FakeBinder()) : IInstallCallback {
    val progress = mutableListOf<InstallProgress>()
    val states = mutableListOf<InstallState>()
    val events = mutableListOf<String>()
    var dead = false

    override fun onProgress(p: InstallProgress) {
        if (dead) throw DeadObjectException()
        progress += p
        events += "progress:${p.bytesDone}"
    }

    override fun onState(s: InstallState) {
        if (dead) throw DeadObjectException()
        states += s
        events += "state:${s.status}"
    }

    override fun asBinder(): IBinder = binder
}

/** Records calls and returns canned results. */
class FakeFileBroker : IFileBroker {
    val calls = mutableListOf<String>()
    val pfd = ParcelFileDescriptor(null)
    var stat: FileStat? = null
    val pages = ArrayDeque<FileListPage>()

    override fun open(relPath: String, mode: Int): ParcelFileDescriptor {
        calls += "open($relPath,$mode)"
        return pfd
    }

    override fun rename(fromRel: String, toRel: String): Boolean {
        calls += "rename($fromRel,$toRel)"
        return true
    }

    override fun delete(relPath: String, recursive: Boolean): Boolean {
        calls += "delete($relPath,$recursive)"
        return true
    }

    override fun stat(relPath: String): FileStat? {
        calls += "stat($relPath)"
        return stat
    }

    override fun list(relPath: String, pageToken: String?, pageSize: Int): FileListPage {
        calls += "list($relPath,$pageToken,$pageSize)"
        return pages.removeFirst()
    }

    override fun allocatableBytes(): Long {
        calls += "allocatableBytes()"
        return 42L
    }

    override fun asBinder(): IBinder = FakeBinder()
}

fun progress(done: Long, total: Long = 1000, id: String = "i1"): InstallProgress = InstallProgress().apply {
    installId = id
    bytesDone = done
    bytesTotal = total
}

fun fileStat(path: String): FileStat = FileStat().apply { relPath = path }

fun fileListPage(vararg paths: String, next: String? = null): FileListPage = FileListPage().apply {
    entries = paths.map(::fileStat)
    nextPageToken = next
}
