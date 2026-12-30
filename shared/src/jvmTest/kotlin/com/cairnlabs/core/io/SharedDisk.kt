package com.cairnlabs.core.io

/**
 * A disk in memory as a phone's is for several threads: whoever has a file open sees what others write to it, also after it was renamed or deleted
 * ([MemoryFileSystem] hands out a copy). [written] hears of everything that is put on it.
 */
internal class SharedDisk : VaultFileSystem {
    private class Node(var bytes: ByteArray = ByteArray(0))

    private val files = HashMap<String, Node>()
    private val dirs = hashSetOf("")
    var usable = Long.MAX_VALUE
    var written: (path: String, at: Long, bytes: ByteArray) -> Unit = { _, _, _ -> }

    /** What a bad disk does to a file that is made durable. */
    var onSync: (bytes: ByteArray) -> Unit = {}

    private fun <R> alone(block: () -> R): R = synchronized(this, block)
    private fun node(path: String) = files[path] ?: throw java.io.FileNotFoundException("no such file")

    /** As a process that dies now leaves it. */
    fun copy(): MemoryFileSystem = alone {
        MemoryFileSystem().also { to ->
            for (d in dirs) if (d.isNotEmpty()) to.createDirectories(d)
            for ((path, n) in files) to.writeDurably(path, n.bytes)
        }
    }

    override fun exists(path: String) = alone { path in files || path in dirs }
    override fun isDirectory(path: String) = alone { path in dirs }
    override fun size(path: String) = alone { node(path).bytes.size.toLong() }
    override fun readBytes(path: String) = alone { node(path).bytes.copyOf() }

    override fun openRead(path: String): FileSource {
        val node = alone { node(path) }
        return object : FileSource {
            private var closed = false
            override val size = alone { node.bytes.size.toLong() }
            override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) = alone {
                if (closed) throw java.io.IOException("closed")
                node.bytes.copyInto(into, offset, position.toInt(), position.toInt() + length)
                Unit
            }
            override fun close() = alone { closed = true }
        }
    }

    override fun openWrite(path: String): FileSink = alone {
        check(path.substringBeforeLast('/', "") in dirs) { "no such directory" }
        sink(path, files.getOrPut(path) { Node() }.also { it.bytes = ByteArray(0) })
    }

    override fun openAppend(path: String): FileSink = alone { sink(path, files.getOrPut(path) { Node() }) }

    private fun sink(path: String, node: Node) = object : FileSink {
        private var closed = false
        private fun <R> open(block: () -> R): R = alone { if (closed) throw java.io.IOException("closed"); block() }
        override fun write(bytes: ByteArray, offset: Int, length: Int) = open {
            written(path, node.bytes.size.toLong(), bytes.copyOfRange(offset, offset + length))
            node.bytes += bytes.copyOfRange(offset, offset + length)
        }
        override fun writeAt(position: Long, bytes: ByteArray) = open {
            require(position >= 0 && position + bytes.size <= node.bytes.size) { "writeAt past the end" }
            written(path, position, bytes.copyOf())
            bytes.copyInto(node.bytes, position.toInt())
            Unit
        }
        override fun sync() = open { onSync(node.bytes) }
        override fun close() = alone { closed = true }
    }

    override fun writeDurably(path: String, bytes: ByteArray) = alone { written(path, 0, bytes.copyOf()); files[path] = Node(bytes.copyOf()) }
    override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) = alone {
        written(path, position, bytes.copyOf())
        bytes.copyInto(node(path).bytes, position.toInt())
        Unit
    }

    override fun rename(from: String, to: String) = alone {
        val file = files.remove(from)
        if (file != null) files[to] = file else {
            check(from in dirs && to !in dirs) { "cannot rename" }
            for (path in files.keys.filter { it.startsWith("$from/") }) files[to + path.removePrefix(from)] = files.remove(path)!!
            for (d in dirs.filter { it == from || it.startsWith("$from/") }) { dirs -= d; dirs += to + d.removePrefix(from) }
        }
    }

    override fun syncDirectory(path: String) = check(isDirectory(path)) { "no such directory" }
    override fun delete(path: String) = alone { files.remove(path); if (list(path).isEmpty()) dirs -= path }
    override fun deleteRecursively(path: String) = alone {
        files.keys.removeAll { it == path || it.startsWith("$path/") }
        dirs.removeAll { it == path || it.startsWith("$path/") }
        Unit
    }
    override fun createDirectories(path: String) = alone { path.split('/').runningReduce { a, b -> "$a/$b" }.forEach { dirs += it } }
    override fun list(path: String): List<String> = alone {
        val prefix = if (path.isEmpty()) "" else "$path/"
        (files.keys + dirs).filter { it.startsWith(prefix) && it != path && '/' !in it.removePrefix(prefix) }.map { it.removePrefix(prefix) }.sorted()
    }
    override fun setModifiedTime(path: String, millis: Long) = exists(path)
    override fun usableSpace() = usable
    override fun totalSpace() = Long.MAX_VALUE
}
