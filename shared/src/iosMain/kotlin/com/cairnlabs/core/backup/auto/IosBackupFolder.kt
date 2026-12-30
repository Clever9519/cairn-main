package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.IosCoordination
import com.cairnlabs.core.backup.openPosixRead
import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.FolderHeadSwap
import com.cairnlabs.core.backup.set.FolderOps
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.IosFileException
import com.cairnlabs.core.io.RandomAccessSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSDataBase64DecodingIgnoreUnknownCharacters
import platform.Foundation.NSFileCoordinatorWritingForDeleting
import platform.Foundation.NSFileCoordinatorWritingForReplacing
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSURLBookmarkResolutionWithoutUI
import platform.Foundation.base64EncodedStringWithOptions
import platform.Foundation.create
import platform.posix.EDQUOT
import platform.posix.EEXIST
import platform.posix.EINTR
import platform.posix.EINVAL
import platform.posix.ENOENT
import platform.posix.ENOSPC
import platform.posix.ENOTSUP
import platform.posix.F_FULLFSYNC
import platform.posix.O_CLOEXEC
import platform.posix.O_CREAT
import platform.posix.O_NOFOLLOW
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.fsync
import platform.posix.lstat
import platform.posix.mkdir
import platform.posix.rmdir
import platform.posix.stat
import platform.posix.unlink
// Named apart: a member called `rename` or `open` would otherwise call itself.
import platform.posix.close as posixClose
import platform.posix.open as posixOpen
import platform.posix.rename as posixRename
import platform.posix.write as posixWrite

private const val PART = ".part"
private const val PROBE = ".probe"
private const val CHUNK = 256 * 1024

/** What the chosen folder itself refused, kept apart from a piece that could not be read on the phone. No name in it. */
private class FolderRefused(val code: Int) : Exception("the folder refused (error $code)")

private fun problemOf(code: Int): Problem = when (code) {
    ENOSPC, EDQUOT -> Problem.FULL
    // Gone, moved, or iPhone no longer lets the app in.
    else -> Problem.UNREACHABLE
}

/**
 * The folder the owner chose for automatic backup (P33.14a, choice 5), kept as iPhone's own bookmark: it names the
 * folder's place and carries the permission to it, and nothing from the vault. As base64 it is
 * [FolderDestinationState.treeUri], so deleting the state file (turned off, a duress or auto-wipe erase) deletes the
 * permission with it.
 */
@OptIn(ExperimentalForeignApi::class)
internal object IosFolderMark {

    /** The bookmark of a folder just picked, while its access is active; "" when iPhone gives none. */
    fun of(url: NSURL): String = url.bookmarkDataWithOptions(
        options = 0.convert(), includingResourceValuesForKeys = null, relativeToURL = null, error = null,
    )?.base64EncodedStringWithOptions(0.convert()).orEmpty()

    /** The folder [mark] names, wherever it is now, or null if it is gone. Its access has to be started. */
    fun find(mark: String): NSURL? {
        if (mark.isEmpty()) return null
        // Build 23 (parked): the app's own iCloud Drive folder, found again each time; it needs no bookmark.
        if (mark == IosICloud.MARK) return IosICloud.folder()
        val data = NSData.create(base64EncodedString = mark, options = NSDataBase64DecodingIgnoreUnknownCharacters) ?: return null
        return NSURL.URLByResolvingBookmarkData(
            data, options = NSURLBookmarkResolutionWithoutUI, relativeToURL = null, bookmarkDataIsStale = null, error = null,
        )
    }
}

/**
 * A backup set's folder, `<set_id hex>/` (§24.2), inside the folder the owner chose in the Files app (P33.14a), as
 * Android's `SafFolderDestination`. Only ciphertext goes in.
 *
 * Pieces are written as `<name>.part`, synced, and renamed into place, so a name that [list] shows is whole; [list]
 * deletes any `.part`. Every change is a coordinated one (`NSFileCoordinator`), as Apple asks for folders other apps and
 * cloud services share. Only a [DestinationException] leaves the public methods. Calls never overlap.
 *
 * [stop] is asked inside a piece too: iPhone gives an app that was left only seconds. [interrupt] brings back a call that
 * waits for the folder's owner. [close] ends the access; the bookmark stays.
 *
 * @param locked the phone is locked, so a folder of another app may refuse for that reason alone: [giveUp] then ends the
 * run as a stopped one, not as a folder that cannot be reached.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosFolderDestination(
    private val mark: String,
    private val setName: String,
    private val stop: () -> Boolean,
    private val locked: () -> Boolean = { false },
    private val giveUp: () -> Unit = {},
) : BackupDestination, FolderOps {

    private var access: NSURL? = null
    private var root: String? = null

    private val coordination = IosCoordination()

    /** Any thread. */
    fun interrupt() = coordination.interrupt()

    fun close() {
        access?.stopAccessingSecurityScopedResource()
        access = null
        root = null
    }

    // ---- BackupDestination ----

    override fun list(): Set<String> = guarded {
        val dir = setDir()
        val names = NSFileManager.defaultManager.contentsOfDirectoryAtPath(dir, null)?.filterIsInstance<String>()
            // Never "empty": every piece would be copied again.
            ?: throw DestinationException(Problem.UNREACHABLE)
        val whole = HashSet<String>()
        for (name in names) if (name.endsWith(PART)) remove("$dir/$name") else whole += name
        whole
    }

    override fun put(name: String, piece: RandomAccessSource) = writeSynced(name, piece)

    override fun putHead(head: RandomAccessSource) = guarded { FolderHeadSwap.replace(this, head) }

    override fun holdsHead(head: ByteArray): Boolean = guarded { FolderHeadSwap.holds(this, head) }

    override fun delete(name: String) = guarded { remove("${setDir()}/$name") }

    // ---- FolderOps ----

    override fun exists(name: String): Boolean = guarded { kindOf("${setDir()}/$name") != null }

    override fun open(name: String): FileSource = guarded {
        val full = "${setDir()}/$name"
        try {
            coordination.read(full, ::openPosixRead)
        } catch (e: IosFileException) {
            throw FolderRefused(e.code)
        }
    }

    override fun rename(from: String, to: String) = guarded {
        val dir = setDir()
        coordinated("$dir/$to", NSFileCoordinatorWritingForReplacing) {
            goOn() // it may have waited for the folder's owner
            move("$dir/$from", it)
        }
        syncFolder(dir)
    }

    /** A failure or a stop leaves the old [name] (or none) and at most a `.part`, which [list] removes. */
    override fun writeSynced(name: String, source: RandomAccessSource) = guarded {
        val dir = setDir()
        coordinated("$dir/$name", NSFileCoordinatorWritingForReplacing) { full ->
            val part = full + PART
            try {
                write(part, source)
                goOn() // no new file appears while another vault is open
                move(part, full)
            } catch (e: Throwable) {
                unlink(part)
                throw e
            }
        }
        syncFolder(dir)
    }

    /**
     * Whether a file can be made, renamed and deleted in the chosen folder (plan decision 5). Leaves nothing. False for a
     * folder in the trash.
     */
    fun probe(): Boolean = try {
        guarded {
            val dir = "${chosen()}/$PROBE"
            remove("$dir/a")
            remove("$dir/b")
            if (kindOf(dir) == null) makeFolder(dir)
            coordinated("$dir/a", NSFileCoordinatorWritingForReplacing) { write(it, ByteSource1) }
            coordinated("$dir/b", NSFileCoordinatorWritingForReplacing) { move("$dir/a", it) }
            val made = kindOf("$dir/b") != null && kindOf("$dir/a") == null
            remove("$dir/b")
            coordinated(dir, NSFileCoordinatorWritingForDeleting) { rmdir(it) }
            made && kindOf(dir) == null
        }
    } catch (e: Exception) {
        false
    }

    // ---- Inside ----

    private object ByteSource1 : RandomAccessSource {
        override val size: Long get() = 1
        override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) = into.fill(0, offset, offset + length)
    }

    /** A swap of the head may stop between its steps as well: a whole one is there after each of them (`FolderHeadSwap`). */
    private fun goOn() {
        if (stop()) throw DestinationException(Problem.FAILED)
    }

    private fun <T> guarded(block: () -> T): T = try {
        goOn()
        block()
    } catch (e: Exception) {
        val problem = when (e) {
            is DestinationException -> e.problem
            is FolderRefused -> problemOf(e.code)
            else -> Problem.FAILED
        }
        if (problem == Problem.UNREACHABLE && locked()) giveUp()
        throw e as? DestinationException ?: DestinationException(problem, e)
    }

    /** The chosen folder's path, its access started; [DestinationException] UNREACHABLE when it is gone. */
    private fun chosen(): String {
        root?.let { return it }
        val url = IosFolderMark.find(mark) ?: throw DestinationException(Problem.UNREACHABLE)
        val given = url.startAccessingSecurityScopedResource()
        val path = url.path?.trimEnd('/')
        // A deleted folder is still found, in the Files app's Recently Deleted, where it would be emptied away.
        if (path.isNullOrEmpty() || "/.Trash" in path || kindOf(path) != S_IFDIR.toInt()) {
            if (given) url.stopAccessingSecurityScopedResource()
            throw DestinationException(Problem.UNREACHABLE)
        }
        if (given) access = url
        root = path
        return path
    }

    /** The set's folder in it, made if it is missing. */
    private fun setDir(): String {
        val dir = "${chosen()}/$setName"
        if (kindOf(dir) == null) {
            makeFolder(dir)
            syncFolder(chosen())
        }
        return dir
    }

    private fun makeFolder(dir: String) = coordinated(dir, 0.convert()) {
        if (mkdir(it, 0x1EDu) != 0) errno.let { code -> if (code != EEXIST) throw FolderRefused(code) } // 0755
    }

    /** S_IFREG, S_IFDIR or another kind; null when nothing is there. */
    private fun kindOf(full: String): Int? = memScoped {
        val s = alloc<stat>()
        if (lstat(full, s.ptr) != 0) {
            val code = errno
            if (code == ENOENT) return null
            throw FolderRefused(code)
        }
        s.st_mode.toInt() and S_IFMT.toInt()
    }

    private fun remove(full: String) {
        if (kindOf(full) == null) return
        coordinated(full, NSFileCoordinatorWritingForDeleting) {
            if (unlink(it) != 0) errno.let { code -> if (code != ENOENT) throw FolderRefused(code) }
        }
    }

    private fun move(from: String, to: String) {
        if (posixRename(from, to) != 0) throw FolderRefused(errno)
    }

    private fun write(full: String, source: RandomAccessSource) {
        val fd = posixOpen(full, O_WRONLY or O_CREAT or O_TRUNC or O_NOFOLLOW or O_CLOEXEC, 0x1A4) // 0644
        if (fd < 0) throw FolderRefused(errno)
        try {
            val buffer = ByteArray(CHUNK)
            var at = 0L
            while (at < source.size) {
                goOn()
                val n = minOf(buffer.size.toLong(), source.size - at).toInt()
                source.readFully(at, buffer, 0, n)
                buffer.usePinned { pin ->
                    var done = 0
                    while (done < n) {
                        val wrote = posixWrite(fd, pin.addressOf(done), (n - done).convert())
                        val code = errno
                        if (wrote < 0 && code == EINTR) continue
                        if (wrote <= 0) throw FolderRefused(if (wrote < 0) code else ENOSPC)
                        done += wrote.toInt()
                    }
                }
                at += n
            }
            // A cloud or network folder may not know Apple's full sync; its own is then the most there is.
            if (fcntl(fd, F_FULLFSYNC) != 0 && fsync(fd) != 0) throw FolderRefused(errno)
        } finally {
            posixClose(fd)
        }
    }

    /** Best effort: a folder of a cloud service may not allow it. */
    private fun syncFolder(dir: String) {
        val fd = posixOpen(dir, O_CLOEXEC)
        if (fd < 0) return
        fsync(fd)
        posixClose(fd)
    }

    /**
     * [change] on [full] inside a coordinated write, on this thread. It waits for whoever holds the file; [interrupt] ends
     * the wait. A coordination that fails is a folder that cannot be reached.
     */
    private fun coordinated(full: String, options: ULong, change: (String) -> Unit) {
        if (!coordination.write(full, options, change)) throw DestinationException(if (stop()) Problem.FAILED else Problem.UNREACHABLE)
    }
}
