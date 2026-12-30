package com.cairnlabs.core.io

/**
 * An in-memory [VaultFileSystem] for common tests, so the engine's tests also
 * run on the device (commonTest is part of the device suite) without touching
 * real storage. [copy] snapshots it, which is what lets a crash test start
 * every crash point from the same disk.
 *
 * It models a killed process, after which the kernel still writes everything
 * out, so everything here is durable at once and [syncDirectory] only checks
 * that the directory exists. [PowerCutFileSystem] models losing what was not
 * synced.
 */
internal class MemoryFileSystem private constructor(
    private val files: MutableMap<String, ByteArray>,
    private val dirs: MutableSet<String>,
    private val mtimes: MutableMap<String, Long>,
) : VaultFileSystem {

    constructor() : this(mutableMapOf(), mutableSetOf(""), mutableMapOf())

    fun copy(): MemoryFileSystem =
        MemoryFileSystem(
            files.mapValuesTo(mutableMapOf()) { it.value.copyOf() },
            dirs.toMutableSet(),
            mtimes.toMutableMap(),
        )

    /** Every file path, sorted. For assertions. */
    fun allFiles(): List<String> = files.keys.sorted()

    fun modifiedTime(path: String): Long? = mtimes[path]

    private fun parent(path: String): String = path.substringBeforeLast('/', "")

    private fun requireParent(path: String) {
        check(parent(path) in dirs) { "no such directory: ${parent(path)}" }
    }

    override fun exists(path: String) = path in files || path in dirs

    override fun isDirectory(path: String) = path in dirs

    override fun size(path: String): Long = (files[path] ?: error("not a file: $path")).size.toLong()

    override fun readBytes(path: String): ByteArray = (files[path] ?: error("not a file: $path")).copyOf()

    override fun openRead(path: String): FileSource {
        val bytes = readBytes(path)
        return object : FileSource {
            override val size = bytes.size.toLong()
            override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
                require(position >= 0 && position + length <= bytes.size) { "read past the end" }
                bytes.copyInto(into, offset, position.toInt(), position.toInt() + length)
            }
            override fun close() {}
        }
    }

    override fun openWrite(path: String): FileSink {
        requireParent(path)
        check(path !in dirs) { "is a directory: $path" }
        files[path] = ByteArray(0)
        return sinkOf(path)
    }

    override fun openAppend(path: String): FileSink {
        requireParent(path)
        check(path !in dirs) { "is a directory: $path" }
        if (path !in files) files[path] = ByteArray(0)
        return sinkOf(path)
    }

    private fun sinkOf(path: String): FileSink {
        return object : FileSink {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                files[path] = files.getValue(path) + bytes.copyOfRange(offset, offset + length)
            }
            override fun writeAt(position: Long, bytes: ByteArray) {
                val current = files.getValue(path)
                require(position >= 0 && position + bytes.size <= current.size) { "writeAt past the end" }
                bytes.copyInto(current, position.toInt())
            }
            override fun sync() {}
            override fun close() {}
        }
    }

    override fun writeDurably(path: String, bytes: ByteArray) {
        requireParent(path)
        files[path] = bytes.copyOf()
    }

    override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) {
        val current = files[path] ?: error("not a file: $path")
        require(position >= 0 && position + bytes.size <= current.size) { "overwrite past the end" }
        bytes.copyInto(current, position.toInt())
    }

    override fun rename(from: String, to: String) {
        requireParent(to)
        val file = files.remove(from)
        if (file != null) {
            check(to !in dirs) { "target is a directory: $to" }
            files[to] = file
            mtimes.remove(from)?.let { mtimes[to] = it }
            return
        }
        check(from in dirs) { "no such file or directory: $from" }
        check(!exists(to)) { "target exists: $to" }
        val prefix = "$from/"
        for (key in files.keys.filter { it.startsWith(prefix) }) {
            files["$to/${key.removePrefix(prefix)}"] = files.remove(key)!!
        }
        for (key in mtimes.keys.filter { it == from || it.startsWith(prefix) }) {
            mtimes[to + key.removePrefix(from)] = mtimes.remove(key)!!
        }
        for (dir in dirs.filter { it == from || it.startsWith(prefix) }) {
            dirs.remove(dir)
            dirs.add(to + dir.removePrefix(from))
        }
    }

    override fun syncDirectory(path: String) {
        check(path in dirs) { "no such directory: $path" }
    }

    override fun delete(path: String) {
        if (files.remove(path) != null) {
            mtimes.remove(path)
            return
        }
        if (path in dirs) {
            check(list(path).isEmpty()) { "directory not empty: $path" }
            dirs.remove(path)
            mtimes.remove(path)
        }
    }

    override fun deleteRecursively(path: String) {
        val prefix = "$path/"
        files.keys.removeAll { it == path || it.startsWith(prefix) }
        mtimes.keys.removeAll { it == path || it.startsWith(prefix) }
        dirs.removeAll { it == path || it.startsWith(prefix) }
    }

    override fun createDirectories(path: String) {
        var current = ""
        for (part in path.split('/')) {
            current = if (current.isEmpty()) part else "$current/$part"
            check(current !in files) { "is a file: $current" }
            dirs.add(current)
        }
    }

    override fun list(path: String): List<String> {
        if (path !in dirs) return emptyList()
        val prefix = if (path.isEmpty()) "" else "$path/"
        return (files.keys + dirs)
            .filter { it.startsWith(prefix) && it != path && !it.removePrefix(prefix).contains('/') }
            .map { it.removePrefix(prefix) }
            .sorted()
    }

    /** As much as a test wants; unlimited by default. */
    var usable: Long = Long.MAX_VALUE

    override fun usableSpace(): Long = usable

    /** The whole phone, as large as a test wants; unlimited by default, as [usable] is. */
    var total: Long = Long.MAX_VALUE

    override fun totalSpace(): Long = total

    override fun setModifiedTime(path: String, millis: Long): Boolean {
        if (!exists(path)) return false
        mtimes[path] = millis
        return true
    }
}
