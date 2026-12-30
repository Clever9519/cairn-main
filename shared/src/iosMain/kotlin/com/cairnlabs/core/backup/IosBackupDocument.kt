package com.cairnlabs.core.backup

import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.IosFileException
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.EEXIST
import platform.posix.EINTR
import platform.posix.EINVAL
import platform.posix.ENOTSUP
import platform.posix.F_FULLFSYNC
import platform.posix.F_OK
import platform.posix.O_CLOEXEC
import platform.posix.O_CREAT
import platform.posix.O_EXCL
import platform.posix.O_NOFOLLOW
import platform.posix.O_WRONLY
import platform.posix.RENAME_EXCL
import platform.posix.access
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.fsync
import platform.posix.renamex_np
import platform.posix.unlink
import platform.posix.close as posixClose
import platform.posix.open as posixOpen
import platform.posix.rename as posixRename
import platform.posix.write as posixWrite

/**
 * "Save a Backup File" on iPhone (P33.14a): one `.vault` file (VAULT_FORMAT §15), written straight into the folder the
 * owner picked. Only ciphertext goes in.
 *
 * - **Never over an older file**: the first free name of `backup-YYYY-MM-DD.vault`, then `… 2.vault`, and so on.
 * - Until it is whole its name ends in `.part`, so one cut off never looks like a backup.
 *
 * Worker thread, but [interrupt], which ends a wait for the folder's owner (a cloud service, a server) from any thread:
 * the vault's own worker writes the file, and a lock must not wait for it. [release] ends the access the picker gave.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosBackupDocument(private val folder: IosPickedUrl, private val fileName: String) : BackupDocument {

    private val base = fileName.removeSuffix(SUFFIX)
    private val coordination = IosCoordination()

    @kotlin.concurrent.Volatile
    private var current: String? = null

    /** What the file is called now, `.part` included while it is not whole: the owner may be told to delete it by name. */
    override val name: String get() = current?.substringAfterLast('/') ?: fileName

    fun interrupt() = coordination.interrupt()

    private fun pathOf(n: Int): String {
        val dir = checkNotNull(folder.path) { "the folder has no path" }.trimEnd('/')
        return "$dir/${if (n == 1) base else "$base $n"}$SUFFIX"
    }

    override fun openForWriting(): BackupSink {
        val part = (1..MOST_NAMES).firstNotNullOf { n ->
            val path = pathOf(n) + PART
            val fd = posixOpen(path, O_WRONLY or O_CREAT or O_EXCL or O_NOFOLLOW or O_CLOEXEC, 0x1A4) // 0644
            val code = errno
            when {
                fd >= 0 -> path to fd
                code == EEXIST && n < MOST_NAMES -> null
                else -> throw IosFileException("could not make the file", code)
            }
        }
        current = part.first
        return Sink(part.second)
    }

    /** Gives the whole file its name, the first that is free. */
    private fun settle() {
        val part = checkNotNull(current)
        for (n in 1..MOST_NAMES) {
            val path = pathOf(n)
            var taken = false
            var failed = 0
            // Coordinated, so a cloud service sees one finished file under its last name.
            coordination.write(path, 0.convert()) { to ->
                when (val code = nameIt(part, to)) {
                    0 -> current = to
                    EEXIST -> taken = true
                    else -> failed = code
                }
            }
            if (failed != 0) throw IosFileException("could not name the file", failed)
            if (taken) continue
            if (current == part) throw IosFileException("could not name the file")
            return
        }
        throw IosFileException("no free name")
    }

    /** Renames [part] to [to] unless something is there already, as one step; 0, or what went wrong. */
    private fun nameIt(part: String, to: String): Int {
        if (renamex_np(part, to, RENAME_EXCL.convert()) == 0) return 0
        val code = errno
        if (code != ENOTSUP && code != EINVAL) return code
        // A folder of a server may not know that call: look first, then rename.
        if (access(to, F_OK) == 0) return EEXIST
        return if (posixRename(part, to) == 0) 0 else errno
    }

    override fun openForReading(): FileSource? = current?.let { path -> runCatching { coordination.read(path, ::openPosixRead) }.getOrNull() }

    override fun delete(): Boolean {
        val path = current ?: return true // nothing was made
        if (unlink(path) != 0) return false
        current = null
        return true
    }

    fun release() = folder.release()

    private inner class Sink(private val fd: Int) : BackupSink {
        private var isOpen = true

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            check(isOpen) { "closed" }
            if (length == 0) return
            bytes.usePinned { pin ->
                var done = 0
                while (done < length) {
                    val n = posixWrite(fd, pin.addressOf(offset + done), (length - done).convert())
                    val code = errno
                    if (n < 0 && code == EINTR) continue
                    if (n <= 0) throw IosFileException("could not write", if (n < 0) code else 0)
                    done += n.toInt()
                }
            }
        }

        override fun sync() {
            if (fcntl(fd, F_FULLFSYNC) != 0 && fsync(fd) != 0) throw IosFileException("could not sync", errno)
            close()
            settle()
        }

        override fun close() {
            if (!isOpen) return
            isOpen = false
            posixClose(fd)
        }
    }

    private companion object {
        const val SUFFIX = ".vault"
        const val PART = ".part"
        const val MOST_NAMES = 99
    }
}
