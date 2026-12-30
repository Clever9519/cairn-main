package com.cairnlabs.core.io

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * [VaultFileSystem] over `java.io` and `java.nio.file`, for Android and the
 * desktop test JVM. `java.nio.file.Files` exists from API 26, which is minSdk.
 *
 * fsync is `FileDescriptor.sync()`. A rename is `Files.move` with
 * `ATOMIC_MOVE`, which is `rename(2)` on Android's ext4 and f2fs: atomic, and
 * replacing the target. A directory fsync is [directorySync]'s, because
 * `java.io` has none; on Android pass `OsDirectorySync` (spec §9).
 */
class JavaVaultFileSystem(
    private val root: File,
    private val directorySync: DirectorySync,
) : VaultFileSystem {

    private fun file(path: String): File {
        require(path.isNotEmpty() && !path.startsWith("/")) { "paths are relative to the root" }
        require(path.split('/').none { it == ".." || it == "." || it.isEmpty() }) { "malformed path" }
        return File(root, path)
    }

    override fun exists(path: String): Boolean = file(path).exists()

    override fun isDirectory(path: String): Boolean = file(path).isDirectory

    override fun size(path: String): Long {
        val f = file(path)
        if (!f.isFile) throw FileNotFoundException("not a file")
        return f.length()
    }

    override fun readBytes(path: String): ByteArray = file(path).readBytes()

    override fun openRead(path: String): FileSource {
        val raf = RandomAccessFile(file(path), "r")
        return object : FileSource {
            override val size: Long = raf.length()

            override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
                require(position >= 0 && position + length <= size) { "read past the end" }
                raf.seek(position)
                raf.readFully(into, offset, length)
            }

            override fun close() = raf.close()
        }
    }

    override fun openWrite(path: String): FileSink = openToWrite(path, keeps = false)

    override fun openAppend(path: String): FileSink = openToWrite(path, keeps = true)

    private fun openToWrite(path: String, keeps: Boolean): FileSink {
        val raf = RandomAccessFile(file(path), "rw")
        val from = try {
            if (!keeps) raf.setLength(0)
            raf.length()
        } catch (e: IOException) {
            raf.close()
            throw e
        }
        return object : FileSink {
            private var end = from

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                raf.seek(end)
                raf.write(bytes, offset, length)
                end += length
            }

            override fun writeAt(position: Long, bytes: ByteArray) {
                require(position >= 0 && position + bytes.size <= end) { "writeAt past the end" }
                raf.seek(position)
                raf.write(bytes)
            }

            override fun sync() = raf.fd.sync()

            override fun reserve(size: Long) {
                check(end == 0L) { "the file is not empty" }
                raf.setLength(size)
                end = size
            }

            override fun close() = raf.close()
        }
    }

    override fun writeDurably(path: String, bytes: ByteArray) {
        openWrite(path).use { sink ->
            sink.write(bytes, 0, bytes.size)
            sink.sync()
        }
    }

    override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) {
        RandomAccessFile(file(path), "rw").use { raf ->
            require(position >= 0 && position + bytes.size <= raf.length()) { "overwrite past the end" }
            raf.seek(position)
            raf.write(bytes)
            raf.fd.sync()
        }
    }

    override fun rename(from: String, to: String) {
        Files.move(
            file(from).toPath(),
            file(to).toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    }

    override fun syncDirectory(path: String) {
        val dir = if (path.isEmpty()) root else file(path)
        if (!dir.isDirectory) throw FileNotFoundException("not a directory")
        directorySync.sync(dir)
    }

    override fun delete(path: String) {
        Files.deleteIfExists(file(path).toPath())
    }

    override fun deleteRecursively(path: String) {
        val f = file(path)
        if (f.exists() && !f.deleteRecursively()) throw IOException("could not delete everything")
    }

    override fun createDirectories(path: String) {
        Files.createDirectories(file(path).toPath())
    }

    override fun list(path: String): List<String> = file(path).list()?.sorted() ?: emptyList()

    override fun setModifiedTime(path: String, millis: Long): Boolean = file(path).setLastModified(millis)

    override fun usableSpace(): Long = root.usableSpace

    override fun totalSpace(): Long = root.totalSpace
}
