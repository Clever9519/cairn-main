package com.cairnlabs.core.backup

import com.cairnlabs.core.backup.auto.ChildFolder
import com.cairnlabs.core.backup.auto.SetFolderChooser
import com.cairnlabs.core.backup.set.BackupSetSource
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.backup.set.FolderSetSource
import com.cairnlabs.core.io.FileSink
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.IosFileException
import com.cairnlabs.core.io.VaultFileSystem
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import platform.Foundation.NSFileCoordinator
import platform.Foundation.NSFileCoordinatorReadingWithoutChanges
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.posix.EINTR
import platform.posix.ENOENT
import platform.posix.O_CLOEXEC
import platform.posix.O_NOFOLLOW
import platform.posix.O_RDONLY
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.errno
import platform.posix.fstat
import platform.posix.lstat
import platform.posix.pread
import platform.posix.stat
import platform.posix.close as posixClose
import platform.posix.open as posixOpen

/**
 * What the restore reads on iPhone (P33.6): a backup file (`.vault`, VAULT_FORMAT §15) or a backup set kept in a folder
 * (§24, §26), each picked in the Files app and **read where it is**, never copied onto the phone. Nothing here
 * writes: the picked file or folder is the owner's, on whatever provider holds it.
 *
 * The picker's URLs are security-scoped: access starts when they are picked (main thread) and ends at [release].
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosPickedUrl(val url: NSURL) {
    private val scoped = url.startAccessingSecurityScopedResource()

    /** The file system path, or null when the URL has none. */
    val path: String? get() = url.path

    /** Ends the access the picker gave. Idempotent. Any thread. */
    fun release() {
        if (scoped && released.compareAndSet(false, true)) url.stopAccessingSecurityScopedResource()
    }

    private val released = AtomicFlag()
}

/** A tiny compare-and-set flag. */
private class AtomicFlag {
    private val value = kotlin.concurrent.AtomicInt(0)
    fun compareAndSet(expected: Boolean, new: Boolean): Boolean =
        value.compareAndSet(if (expected) 1 else 0, if (new) 1 else 0)
}

/** A `.vault` file picked to restore from ([PickedBackup]). Worker thread. */
@OptIn(ExperimentalForeignApi::class)
internal class IosPickedBackup(private val picked: IosPickedUrl) : PickedBackup {

    /** Ends the access the picker gave (P33.14a, "Check a Backup"). */
    fun release() = picked.release()

    override val size: Long
        get() = picked.path?.let { runCatching { coordinatedRead(it, ::fileSize) }.getOrNull() } ?: -1L

    override fun openRandomAccess(): FileSource? = picked.path?.let { runCatching { coordinatedRead(it, ::openPosixRead) }.getOrNull() }

    override fun openStream(): BackupStream {
        val source = coordinatedRead(checkNotNull(picked.path) { "the picked file has no path" }, ::openPosixRead)
        return object : BackupStream {
            private var at = 0L

            override fun read(into: ByteArray): Int {
                if (at >= source.size) return -1
                val n = minOf(into.size.toLong(), source.size - at).toInt()
                source.readFully(at, into, 0, n)
                at += n
                return n
            }

            override fun close() = source.close()
        }
    }
}

/**
 * A folder picked to restore a backup set from ([PickedSet]): the set's own folder, or the newest set folder inside
 * it, chosen by the same [SetFolderChooser] as on Android. Built by [from] on the worker thread.
 */
internal class IosPickedSet private constructor(
    private val folder: IosReadFolder?,
    private val chosen: String?,
    override val newestOfSeveral: Boolean,
) : PickedSet {

    override fun openSource(): BackupSetSource? {
        if (folder == null || chosen == null) return null
        return FolderSetSource(folder, chosen)
    }

    companion object {
        /** A failure is a folder with no backup, as on Android. */
        fun from(picked: IosPickedUrl): PickedSet {
            val none = IosPickedSet(null, null, false)
            val path = picked.path?.trimEnd('/') ?: return none
            val name = path.substringAfterLast('/')
            val parent = path.substringBeforeLast('/', "")
            if (name.isEmpty() || parent.isEmpty()) return none
            return try {
                // Rooted one level up, so the set folder keeps its own name: FolderSetSource reads the set id from it.
                val fs = IosReadFolder(parent)
                fun heads(folder: String) = listOf(BackupSetV1.HEAD, BackupSetV1.HEAD_NEW)
                    .map { "$folder/$it" }
                    .filter { fs.isFile(it) }
                val rootHeads = heads(name)
                val children = ArrayList<ChildFolder>()
                // As on Android (P21.31): set folders one level further in count too.
                fun scan(folder: String, depth: Int) {
                    val found = heads(folder)
                    children += ChildFolder(folder, found.isNotEmpty(), found.maxOfOrNull { fs.modified(it) } ?: 0L)
                    if (depth > 0) {
                        for (inner in fs.list(folder)) {
                            if (SetFolderChooser.isSetFolderName(inner) && fs.isDirectory("$folder/$inner")) scan("$folder/$inner", depth - 1)
                        }
                    }
                }
                for (child in fs.list(name)) {
                    if (SetFolderChooser.isSetFolderName(child) && fs.isDirectory("$name/$child")) scan("$name/$child", depth = 1)
                }
                val choice = SetFolderChooser.choose(name, rootHeads.isNotEmpty(), children.map { ChildFolder(it.name.substringAfterLast('/'), it.holdsHead, it.headModified) }, rootHeads.maxOfOrNull { fs.modified(it) } ?: 0L)
                when {
                    choice == null -> none
                    choice.name == null -> IosPickedSet(fs, name, false)
                    else -> IosPickedSet(fs, children.first { it.name.substringAfterLast('/') == choice.name }.name, choice.newestOfSeveral)
                }
            } catch (e: Exception) {
                none
            }
        }
    }
}

/**
 * A folder of the owner's, read only, as a [VaultFileSystem] for [FolderSetSource]. Every write throws: nothing in a
 * picked folder is ever changed. Links are never followed.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosReadFolder(private val root: String) : VaultFileSystem {

    private fun full(path: String): String {
        require(path.isNotEmpty() && !path.startsWith("/")) { "paths are relative to the root" }
        require(path.split('/').none { it == ".." || it == "." || it.isEmpty() }) { "malformed path" }
        return "$root/$path"
    }

    /** The kind of what is at [full] (S_IFREG, S_IFDIR, other) and its modified time in milliseconds; null if absent. */
    private fun look(full: String): Pair<Int, Long>? = memScoped {
        val s = alloc<stat>()
        if (lstat(full, s.ptr) != 0) {
            val code = errno
            if (code == ENOENT) return null
            throw IosFileException("could not look at a file", code)
        }
        val millis = s.st_mtimespec.tv_sec * 1000L + s.st_mtimespec.tv_nsec / 1_000_000L
        (s.st_mode.toInt() and S_IFMT.toInt()) to millis
    }

    fun isFile(path: String): Boolean = look(full(path))?.first == S_IFREG.toInt()

    fun modified(path: String): Long = look(full(path))?.second ?: 0L

    override fun exists(path: String): Boolean = look(full(path)) != null

    override fun isDirectory(path: String): Boolean = look(full(path))?.first == S_IFDIR.toInt()

    override fun size(path: String): Long = coordinatedRead(full(path), ::fileSize)

    override fun readBytes(path: String): ByteArray = openRead(path).use { source ->
        ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }
    }

    override fun openRead(path: String): FileSource = coordinatedRead(full(path), ::openPosixRead)

    override fun list(path: String): List<String> = coordinatedRead(full(path)) { dir ->
        NSFileManager.defaultManager.contentsOfDirectoryAtPath(dir, null)?.filterIsInstance<String>().orEmpty()
    }

    override fun usableSpace(): Long = 0L
    override fun totalSpace(): Long = 0L

    override fun openWrite(path: String): FileSink = readOnly()
    override fun openAppend(path: String): FileSink = readOnly()
    override fun writeDurably(path: String, bytes: ByteArray) = readOnly()
    override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) = readOnly()
    override fun rename(from: String, to: String) = readOnly()
    override fun syncDirectory(path: String) = readOnly()
    override fun delete(path: String) = readOnly()
    override fun deleteRecursively(path: String) = readOnly()
    override fun createDirectories(path: String) = readOnly()
    override fun setModifiedTime(path: String, millis: Long): Boolean = readOnly()

    private fun readOnly(): Nothing = throw UnsupportedOperationException("a picked folder is read only")
}

/**
 * Runs [read] on [full] inside a coordinated read (`NSFileCoordinator`), so a file kept by a cloud provider in the Files
 * app (iCloud Drive, Google Drive, ...) is brought onto the phone first, as Apple asks of an app reading a picked file
 * in place. What [read] opens stays open after the coordination ends. If the coordination itself fails, [read] runs on
 * [full] as it is. Worker thread: it waits for the provider.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun <T> coordinatedRead(full: String, read: (String) -> T): T {
    var result: Result<T>? = null
    NSFileCoordinator(filePresenter = null).coordinateReadingItemAtURL(
        NSURL.fileURLWithPath(full),
        options = NSFileCoordinatorReadingWithoutChanges,
        error = null,
    ) { url -> result = runCatching { read(url?.path ?: full) } }
    return (result ?: runCatching { read(full) }).getOrThrow()
}

/** The size of the regular file at [full]. */
@OptIn(ExperimentalForeignApi::class)
private fun fileSize(full: String): Long = openPosixRead(full).use { it.size }

/** Opens the regular file at [full] (never through a link: `O_NOFOLLOW`, then its type from the open descriptor). */
@OptIn(ExperimentalForeignApi::class)
internal fun openPosixRead(full: String): FileSource {
    val fd = posixOpen(full, O_RDONLY or O_NOFOLLOW or O_CLOEXEC)
    if (fd < 0) throw IosFileException("could not open", errno)
    val total = memScoped {
        val s = alloc<stat>()
        if (fstat(fd, s.ptr) != 0) {
            val code = errno
            posixClose(fd)
            throw IosFileException("could not look at a file", code)
        }
        if ((s.st_mode.toInt() and S_IFMT.toInt()) != S_IFREG.toInt()) {
            posixClose(fd)
            throw IosFileException("not a file")
        }
        s.st_size
    }
    return object : FileSource {
        private var isOpen = true
        override val size: Long = total

        override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
            check(isOpen) { "closed" }
            require(position >= 0 && length >= 0 && position + length <= size) { "read past the end" }
            require(offset >= 0 && offset + length <= into.size) { "outside the array" }
            if (length == 0) return
            into.usePinned { pin ->
                var done = 0
                while (done < length) {
                    val n = pread(fd, pin.addressOf(offset + done), (length - done).convert(), position + done)
                    val code = errno
                    if (n < 0 && code == EINTR) continue
                    if (n <= 0) throw IosFileException("could not read", if (n < 0) code else 0)
                    done += n.toInt()
                }
            }
        }

        override fun close() {
            if (!isOpen) return
            isOpen = false
            posixClose(fd)
        }
    }
}
