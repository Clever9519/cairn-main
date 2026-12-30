package com.cairnlabs.core.io

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileProtectionComplete
import platform.Foundation.NSFileProtectionCompleteUnlessOpen
import platform.Foundation.NSFileProtectionCompleteUntilFirstUserAuthentication
import platform.Foundation.NSFileProtectionKey
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSNumber
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDomainMask
import platform.posix.EINTR
import platform.posix.ENOENT
import platform.posix.F_FULLFSYNC
import platform.posix.O_RDONLY
import platform.posix.O_RDWR
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.fstat
import platform.posix.fsync
import platform.posix.ftruncate
import platform.posix.lstat
import platform.posix.pread
import platform.posix.pwrite
import platform.posix.stat
import platform.posix.timeval
import platform.posix.utimes
// Named apart: a member called `rename` or `close` would otherwise call itself.
import platform.posix.close as posixClose
import platform.posix.open as posixOpen
import platform.posix.remove as posixRemove
import platform.posix.rename as posixRename

/** A file operation iOS refused. The message never names a file. */
class IosFileException(what: String, val code: Int = 0) : Exception("$what (error $code)")

/**
 * [VaultFileSystem] in one private folder on iPhone (P33.5).
 *
 * - **Durable** means `F_FULLFSYNC`: on Apple's systems a plain `fsync` can leave the bytes in the drive's own cache.
 * - **File protection** ([FileProtection]) is set as a file or folder is created, before any byte is in it.
 * - **"Do not back up"** (CLAUDE.md, rule 7 on iPhone) is set on everything created and on the target of every rename.
 *   Apple does not promise that it lasts, so the app also calls [keepOutOfSystemBackup] at every launch.
 *
 * @param root an absolute path. Created if absent.
 */
@OptIn(ExperimentalForeignApi::class)
class IosVaultFileSystem(
    private val root: String,
    private val protection: (String) -> FileProtection = FileProtection::of,
) : VaultFileSystem {

    private val manager get() = NSFileManager.defaultManager

    init {
        makeDirectory(root, FileProtection.UNTIL_FIRST_UNLOCK)
        exclude(root)
    }

    /** [path]'s absolute path, for an Apple API that wants a URL (P33.10b: the picked video, a share copy). */
    fun absolutePath(path: String): String = full(path)

    private fun full(path: String): String {
        require(path.isNotEmpty() && !path.startsWith("/")) { "paths are relative to the root" }
        require(path.split('/').none { it == ".." || it == "." || it.isEmpty() }) { "malformed path" }
        return "$root/$path"
    }

    private enum class Kind { FILE, DIRECTORY, OTHER }

    /** What is at [full], or null when nothing is. A link is never followed. */
    private fun kind(full: String): Kind? = memScoped {
        val s = alloc<stat>()
        if (lstat(full, s.ptr) != 0) {
            val code = errno
            if (code == ENOENT) return null
            throw IosFileException("could not look at a file", code)
        }
        when (s.st_mode.toInt() and S_IFMT.toInt()) {
            S_IFREG.toInt() -> Kind.FILE
            S_IFDIR.toInt() -> Kind.DIRECTORY
            else -> Kind.OTHER
        }
    }

    override fun exists(path: String): Boolean = kind(full(path)) != null

    override fun isDirectory(path: String): Boolean = kind(full(path)) == Kind.DIRECTORY

    override fun size(path: String): Long {
        val f = full(path)
        if (kind(f) != Kind.FILE) throw IosFileException("not a file")
        val fd = openFd(f, O_RDONLY)
        try {
            return sizeOf(fd)
        } finally {
            posixClose(fd)
        }
    }

    override fun readBytes(path: String): ByteArray = openRead(path).use { source ->
        ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }
    }

    override fun openRead(path: String): FileSource {
        val f = full(path)
        if (kind(f) != Kind.FILE) throw IosFileException("not a file")
        val fd = openFd(f, O_RDONLY)
        val total = try {
            sizeOf(fd)
        } catch (e: IosFileException) {
            posixClose(fd)
            throw e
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

    override fun openWrite(path: String): FileSink = openToWrite(path, keeps = false)

    override fun openAppend(path: String): FileSink = openToWrite(path, keeps = true)

    private fun openToWrite(path: String, keeps: Boolean): FileSink {
        val f = full(path)
        create(f, protection(path))
        val fd = openFd(f, O_RDWR)
        if (!keeps && ftruncate(fd, 0) != 0) {
            val code = errno
            posixClose(fd)
            throw IosFileException("could not empty a file", code)
        }
        val from = try {
            sizeOf(fd)
        } catch (e: IosFileException) {
            posixClose(fd)
            throw e
        }
        return object : FileSink {
            private var isOpen = true
            private var end = from

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                check(isOpen) { "closed" }
                writeAll(fd, end, bytes, offset, length)
                end += length
            }

            override fun writeAt(position: Long, bytes: ByteArray) {
                check(isOpen) { "closed" }
                require(position >= 0 && position + bytes.size <= end) { "writeAt past the end" }
                writeAll(fd, position, bytes, 0, bytes.size)
            }

            override fun sync() {
                check(isOpen) { "closed" }
                syncFd(fd)
            }

            override fun reserve(size: Long) {
                check(isOpen) { "closed" }
                check(end == 0L) { "the file is not empty" }
                if (ftruncate(fd, size) != 0) throw IosFileException("could not make room", errno)
                end = size
            }

            override fun close() {
                if (!isOpen) return
                isOpen = false
                posixClose(fd)
            }
        }
    }

    override fun writeDurably(path: String, bytes: ByteArray) {
        openWrite(path).use { sink ->
            sink.write(bytes, 0, bytes.size)
            sink.sync()
        }
    }

    override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) {
        val f = full(path)
        if (kind(f) != Kind.FILE) throw IosFileException("not a file")
        val fd = openFd(f, O_RDWR)
        try {
            require(position >= 0 && position + bytes.size <= sizeOf(fd)) { "overwrite past the end" }
            writeAll(fd, position, bytes, 0, bytes.size)
            syncFd(fd)
        } finally {
            posixClose(fd)
        }
    }

    override fun rename(from: String, to: String) {
        val target = full(to)
        if (posixRename(full(from), target) != 0) throw IosFileException("could not rename", errno)
        exclude(target)
    }

    override fun syncDirectory(path: String) {
        val f = if (path.isEmpty()) root else full(path)
        if (kind(f) != Kind.DIRECTORY) throw IosFileException("not a directory")
        val fd = openFd(f, O_RDONLY)
        try {
            syncFd(fd)
        } finally {
            posixClose(fd)
        }
    }

    override fun delete(path: String) {
        if (posixRemove(full(path)) == 0) return
        val code = errno
        if (code != ENOENT) throw IosFileException("could not delete", code)
    }

    override fun deleteRecursively(path: String) {
        val f = full(path)
        if (kind(f) == null) return
        manager.removeItemAtPath(f, null)
        if (kind(f) != null) throw IosFileException("could not delete everything")
    }

    override fun createDirectories(path: String) {
        full(path) // checks the whole path first
        var soFar = ""
        for (name in path.split('/')) {
            soFar = if (soFar.isEmpty()) name else "$soFar/$name"
            val f = full(soFar)
            when (kind(f)) {
                Kind.DIRECTORY -> {}
                null -> {
                    makeDirectory(f, protection(soFar))
                    exclude(f)
                }
                else -> throw IosFileException("a file is in the way")
            }
        }
    }

    override fun list(path: String): List<String> =
        manager.contentsOfDirectoryAtPath(full(path), null)?.map { it as String }?.sorted() ?: emptyList()

    override fun setModifiedTime(path: String, millis: Long): Boolean = memScoped {
        val times = allocArray<timeval>(2)
        for (i in 0..1) {
            times[i].tv_sec = (millis / 1000).convert()
            times[i].tv_usec = (millis % 1000 * 1000).convert()
        }
        utimes(full(path), times) == 0
    }

    override fun usableSpace(): Long =
        (manager.attributesOfFileSystemForPath(root, null)?.get(NSFileSystemFreeSize) as? NSNumber)?.longLongValue ?: 0L

    override fun totalSpace(): Long =
        (manager.attributesOfFileSystemForPath(root, null)?.get(platform.Foundation.NSFileSystemSize) as? NSNumber)?.longLongValue ?: 0L

    /** Sets "do not back up" on the root and everything in it, at every launch. False if iOS refused any of it. */
    fun keepOutOfSystemBackup(): Boolean {
        var all = exclude(root)
        val walk = manager.enumeratorAtPath(root) ?: return false
        while (true) {
            val name = walk.nextObject() as? String ?: break
            if (!exclude("$root/$name")) all = false
        }
        return all
    }

    /** True when iOS says [path] carries the mark. */
    fun isKeptOutOfSystemBackup(path: String): Boolean {
        val values = NSURL.fileURLWithPath(full(path)).resourceValuesForKeys(listOf(NSURLIsExcludedFromBackupKey), null)
        return (values?.get(NSURLIsExcludedFromBackupKey) as? NSNumber)?.boolValue == true
    }

    private fun exclude(full: String): Boolean =
        NSURL.fileURLWithPath(full).setResourceValue(NSNumber(bool = true), NSURLIsExcludedFromBackupKey, null)

    private fun attributes(p: FileProtection): Map<Any?, *> = mapOf(
        NSFileProtectionKey to when (p) {
            FileProtection.COMPLETE -> NSFileProtectionComplete
            FileProtection.COMPLETE_UNLESS_OPEN -> NSFileProtectionCompleteUnlessOpen
            FileProtection.UNTIL_FIRST_UNLOCK -> NSFileProtectionCompleteUntilFirstUserAuthentication
        },
    )

    private fun makeDirectory(full: String, p: FileProtection) {
        if (!manager.createDirectoryAtPath(full, true, attributes(p), null)) throw IosFileException("could not make a folder")
    }

    /** An empty file at [full] with its protection already set, or the one there with its protection set again. */
    private fun create(full: String, p: FileProtection) {
        val done = when (kind(full)) {
            null -> manager.createFileAtPath(full, null, attributes(p))
            Kind.FILE -> manager.setAttributes(attributes(p), full, null)
            else -> false
        }
        if (!done) throw IosFileException("could not create a file")
        exclude(full)
    }

    private fun openFd(full: String, flags: Int): Int {
        val fd = posixOpen(full, flags)
        if (fd < 0) throw IosFileException("could not open", errno)
        return fd
    }

    private fun sizeOf(fd: Int): Long = memScoped {
        val s = alloc<stat>()
        if (fstat(fd, s.ptr) != 0) throw IosFileException("could not look at a file", errno)
        s.st_size
    }

    private fun writeAll(fd: Int, position: Long, bytes: ByteArray, offset: Int, length: Int) {
        require(offset >= 0 && length >= 0 && offset + length <= bytes.size) { "outside the array" }
        if (length == 0) return
        bytes.usePinned { pin ->
            var done = 0
            while (done < length) {
                val n = pwrite(fd, pin.addressOf(offset + done), (length - done).convert(), position + done)
                val code = errno
                if (n < 0 && code == EINTR) continue
                if (n <= 0) throw IosFileException("could not write", if (n < 0) code else 0)
                done += n.toInt()
            }
        }
    }

    /** `F_FULLFSYNC`, or `fsync` where the file system has none. */
    private fun syncFd(fd: Int) {
        if (fcntl(fd, F_FULLFSYNC) == -1 && fsync(fd) != 0) throw IosFileException("could not save to the drive", errno)
    }
}

/** The app's two roots, both in Application Support: Android's `filesDir` and `noBackupFilesDir`; and the models' folder. */
object IosFolders {
    fun files(): IosVaultFileSystem = IosVaultFileSystem("${support()}/files")

    fun noBackup(): IosVaultFileSystem = IosVaultFileSystem("${support()}/no-backup")

    /** The Smart features' downloaded models (`IosModelDisk`): nothing of the owner's, never in a backup. */
    fun modelsPath(): String = "${support()}/models"

    private fun support(): String =
        NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).firstOrNull() as? String
            ?: throw IosFileException("no Application Support folder")
}
