@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.cairnlabs.core.smart

import com.cairnlabs.core.io.FileProtection
import com.cairnlabs.core.io.IosFileException
import com.cairnlabs.core.io.IosFolders
import com.cairnlabs.core.io.IosVaultFileSystem
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreML.MLModel
import platform.CoreML.compileModelAtURL
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLVolumeAvailableCapacityForImportantUsageKey
import platform.posix.EINTR
import platform.posix.F_FULLFSYNC
import platform.posix.O_APPEND
import platform.posix.O_WRONLY
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.fsync
// Named apart: members called `write` and `close` would otherwise call themselves.
import platform.posix.close as posixClose
import platform.posix.open as posixOpen
import platform.posix.truncate as posixTruncate
import platform.posix.write as posixWrite

/*
 * The Smart features' downloaded models on iPhone (2026-12-25): their folder ([IosModelDisk]), Core ML's compiler
 * ([IosModelCompiler]) and where the loaders find a compiled model ([IosModelFolder]). The downloads themselves are the
 * shared `IosModelDownloader` (iosLogic, tested on the PC); the connection is `IosModelHttp`.
 */

/**
 * Where the compiled models are, for the loaders (`IosCoreMl.url`). Application Support/models: not in the app bundle,
 * which since 2026-12-25 carries only the Doc scan's corner model.
 */
internal object IosModelFolder {
    val root: String by lazy { IosFolders.modelsPath() }

    /** The compiled model of iPhone's package [name] ("ClipImage") on this phone, or null while it is not downloaded. */
    fun compiled(name: String): NSURL? {
        val p = IosModelPackages.named(name) ?: return null
        val path = "$root/${p.compiled}"
        if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return null
        return NSURL.fileURLWithPath(path, isDirectory = true)
    }
}

/**
 * The models' folder, Application Support/models, as the shared downloader wants it: made with file protection "until
 * first user authentication" (model files hold nothing of the owner's, and are read whenever the app runs), marked "do not
 * back up" (iPhone rule 7) when it is made, on every file made and on every rename's target, and again at every launch
 * ([keepOutOfBackup]). Through [IosVaultFileSystem], but for adding to a file's end and cutting it (posix).
 */
internal class IosModelDisk(private val root: String = IosModelFolder.root) : ModelDisk {
    /** Made at first use (it makes the folder); tried again if it could not be. */
    private val made = lazy { IosVaultFileSystem(root) { FileProtection.UNTIL_FIRST_UNLOCK } }
    private val fs: IosVaultFileSystem get() = made.value

    fun absolute(name: String): String = fs.absolutePath(name)

    /** Sets "do not back up" on the folder and everything in it again (Apple does not promise that the mark lasts). */
    fun keepOutOfBackup(): Boolean = runCatching { fs.keepOutOfSystemBackup() }.getOrDefault(false)

    override fun ready(): Boolean = runCatching { fs }.isSuccess

    /**
     * What iOS can free for something the owner asked for, its caches included, as Apple says to ask for that (the plain
     * free space would refuse a download that fits); the plain one where iOS does not say. 0 is iOS not saying, never a
     * full phone.
     */
    override fun freeBytes(): Long? = forImportantUse() ?: runCatching { fs.usableSpace() }.getOrNull()?.takeIf { it > 0L }

    /** Asked on a new URL each time: one keeps what it was told. The folder is there by now ([ready]). */
    private fun forImportantUse(): Long? = memScoped {
        val value = alloc<ObjCObjectVar<Any?>>()
        val told = NSURL.fileURLWithPath(root, isDirectory = true)
            .getResourceValue(value.ptr, NSURLVolumeAvailableCapacityForImportantUsageKey, null)
        if (told) (value.value as? NSNumber)?.longLongValue?.takeIf { it > 0L } else null
    }

    override fun exists(name: String): Boolean = fs.exists(name)

    override fun size(name: String): Long {
        val f = fs
        return if (!f.exists(name) || f.isDirectory(name)) -1L else f.size(name)
    }

    override fun append(name: String): ModelSink {
        val f = fs
        // A new file is made through the file system, so it has its protection and its "do not back up" mark.
        if (!f.exists(name)) f.openWrite(name).close()
        val fd = posixOpen(f.absolutePath(name), O_WRONLY or O_APPEND)
        if (fd < 0) throw IosFileException("could not open", errno)
        return PosixAppend(fd)
    }

    override fun cut(name: String, length: Long) {
        if (posixTruncate(fs.absolutePath(name), length) != 0) throw IosFileException("could not cut a file", errno)
    }

    override fun read(name: String, each: (ByteArray, Int) -> Unit) {
        fs.openRead(name).use { source ->
            val buf = ByteArray(READ_PIECE)
            var at = 0L
            while (at < source.size) {
                val n = minOf(READ_PIECE.toLong(), source.size - at).toInt()
                source.readFully(at, buf, 0, n)
                each(buf, n)
                at += n
            }
        }
    }

    override fun rename(from: String, to: String): Boolean = runCatching { fs.rename(from, to) }.isSuccess

    override fun delete(name: String) = fs.deleteRecursively(name)

    override fun makeFolders(name: String) = fs.createDirectories(name)

    override fun link(from: String, to: String): Boolean {
        val manager = NSFileManager.defaultManager
        val a = fs.absolutePath(from)
        val b = fs.absolutePath(to)
        return manager.linkItemAtPath(a, toPath = b, error = null) || manager.copyItemAtPath(a, toPath = b, error = null)
    }

    override fun names(): List<String> {
        fs // makes the folder
        return NSFileManager.defaultManager.contentsOfDirectoryAtPath(root, null)?.mapNotNull { it as? String } ?: emptyList()
    }

    /** A file opened to add to its end (`O_APPEND`). */
    private class PosixAppend(private val fd: Int) : ModelSink {
        private var open = true

        override fun write(bytes: ByteArray, count: Int) {
            check(open) { "closed" }
            require(count in 0..bytes.size) { "outside the array" }
            if (count == 0) return
            bytes.usePinned { pin ->
                var done = 0
                while (done < count) {
                    val n = posixWrite(fd, pin.addressOf(done), (count - done).convert())
                    val code = errno
                    if (n < 0 && code == EINTR) continue
                    if (n <= 0) throw IosFileException("could not write", if (n < 0) code else 0)
                    done += n.toInt()
                }
            }
        }

        /** `F_FULLFSYNC`, or `fsync` where the file system has none. */
        override fun sync() {
            check(open) { "closed" }
            if (fcntl(fd, F_FULLFSYNC) == -1 && fsync(fd) != 0) throw IosFileException("could not save to the drive", errno)
        }

        override fun close() {
            if (!open) return
            open = false
            posixClose(fd)
        }
    }

    private companion object {
        const val READ_PIECE = 1 shl 16
    }
}

/**
 * Core ML's own compiler (part of iOS): the package folder the downloader put together from its three checked files,
 * compiled into a `.mlmodelc` folder in Core ML's temporary place, then moved into the models' folder and marked "do not
 * back up". Only ever given the downloader's own package, whose files were checked against their SHA-256 just before.
 * Worker thread (it takes a few seconds for the larger models).
 */
internal class IosModelCompiler(private val disk: IosModelDisk) : ModelCompiler {
    override fun compile(packageName: String, into: String): Boolean = autoreleasepool {
        val manager = NSFileManager.defaultManager
        val source = NSURL.fileURLWithPath(disk.absolute(packageName), isDirectory = true)
        // The blocking form: this already runs on the downloads' own queue.
        @Suppress("DEPRECATION")
        val made: NSURL? = MLModel.compileModelAtURL(source, error = null)
        val madePath = made?.path
        if (madePath == null) {
            false
        } else {
            val target = disk.absolute(into)
            manager.removeItemAtPath(target, error = null)
            if (manager.moveItemAtPath(madePath, toPath = target, error = null)) {
                disk.keepOutOfBackup()
                true
            } else {
                manager.removeItemAtPath(madePath, error = null)
                false
            }
        }
    }
}
