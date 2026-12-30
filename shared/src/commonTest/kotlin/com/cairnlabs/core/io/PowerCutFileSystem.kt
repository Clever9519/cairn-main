package com.cairnlabs.core.io

/**
 * A [VaultFileSystem] that remembers what would survive a power cut, under
 * the POSIX rules and nothing kinder:
 *
 * - **A file's bytes** survive as of its last fsync ([FileSink.sync],
 *   [writeDurably], [overwriteDurably]). A file never synced survives empty.
 * - **A directory's entries** — a file or folder created, renamed in or out,
 *   or deleted — survive only as of that directory's last [syncDirectory].
 *   Until then the directory still lists what it listed at its last sync.
 *
 * So a rename is lost unless the directories on both sides are synced
 * afterwards, which is what f2fs (most Android phones) actually does for up to
 * a minute, until its next checkpoint (spec §9, finding N-1). A real
 * filesystem may keep more than this model does, never less, so an engine
 * that is correct here is correct on ext4 and f2fs.
 *
 * Unlike [CrashingFileSystem], which models a killed process (the kernel still
 * writes everything out), [afterPowerCut] returns only what reached storage.
 * Mtimes are not modelled.
 */
internal class PowerCutFileSystem private constructor(private val root: Dir) : VaultFileSystem {

    private sealed class Node

    private class FileNode(var data: ByteArray, var durable: ByteArray) : Node()

    private class Dir(
        val children: MutableMap<String, Node> = mutableMapOf(),
        var durableChildren: Map<String, Node> = emptyMap(),
    ) : Node()

    /** The disk as storage holds it after the power is cut now. */
    fun afterPowerCut(): MemoryFileSystem {
        val out = MemoryFileSystem()
        fun walk(dir: Dir, path: String) {
            for ((name, node) in dir.durableChildren) {
                val child = if (path.isEmpty()) name else "$path/$name"
                when (node) {
                    is Dir -> {
                        out.createDirectories(child)
                        walk(node, child)
                    }
                    is FileNode -> out.writeDurably(child, node.durable)
                }
            }
        }
        walk(root, "")
        return out
    }

    private fun parentPath(path: String) = path.substringBeforeLast('/', "")

    private fun name(path: String) = path.substringAfterLast('/')

    private fun node(path: String): Node? {
        if (path.isEmpty()) return root
        var current: Node = root
        for (part in path.split('/')) {
            current = (current as? Dir)?.children?.get(part) ?: return null
        }
        return current
    }

    private fun dir(path: String): Dir = node(path) as? Dir ?: error("no such directory: $path")

    private fun file(path: String): FileNode = node(path) as? FileNode ?: error("not a file: $path")

    override fun exists(path: String) = node(path) != null

    override fun isDirectory(path: String) = node(path) is Dir

    override fun size(path: String): Long = file(path).data.size.toLong()

    override fun readBytes(path: String): ByteArray = file(path).data.copyOf()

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

    override fun openWrite(path: String): FileSink = openToWrite(path, keeps = false)

    override fun openAppend(path: String): FileSink = openToWrite(path, keeps = true)

    private fun openToWrite(path: String, keeps: Boolean): FileSink {
        val parent = dir(parentPath(path))
        val node = when (val existing = parent.children[name(path)]) {
            null -> FileNode(ByteArray(0), ByteArray(0)).also { parent.children[name(path)] = it }
            is FileNode -> existing.also { if (!keeps) it.data = ByteArray(0) }
            is Dir -> error("is a directory: $path")
        }
        return object : FileSink {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                node.data += bytes.copyOfRange(offset, offset + length)
            }
            override fun writeAt(position: Long, bytes: ByteArray) {
                require(position >= 0 && position + bytes.size <= node.data.size) { "writeAt past the end" }
                bytes.copyInto(node.data, position.toInt())
            }
            override fun sync() {
                node.durable = node.data.copyOf()
            }
            override fun close() {}
        }
    }

    override fun writeDurably(path: String, bytes: ByteArray) {
        openWrite(path).use { sink ->
            sink.write(bytes, 0, bytes.size)
            sink.sync()
        }
    }

    override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) {
        val node = file(path)
        require(position >= 0 && position + bytes.size <= node.data.size) { "overwrite past the end" }
        bytes.copyInto(node.data, position.toInt())
        node.durable = node.data.copyOf()
    }

    override fun rename(from: String, to: String) {
        val source = dir(parentPath(from))
        val target = dir(parentPath(to))
        val moving = source.children[name(from)] ?: error("no such file or directory: $from")
        val existing = target.children[name(to)]
        if (moving is Dir) check(existing == null) { "target exists: $to" }
        if (moving is FileNode) check(existing !is Dir) { "target is a directory: $to" }
        source.children.remove(name(from))
        target.children[name(to)] = moving
    }

    override fun delete(path: String) {
        val parent = node(parentPath(path)) as? Dir ?: return
        val existing = parent.children[name(path)] ?: return
        if (existing is Dir) check(existing.children.isEmpty()) { "directory not empty: $path" }
        parent.children.remove(name(path))
    }

    override fun deleteRecursively(path: String) {
        val parent = node(parentPath(path)) as? Dir ?: return
        parent.children.remove(name(path))
    }

    override fun createDirectories(path: String) {
        var current = root
        for (part in path.split('/')) {
            current = when (val next = current.children[part]) {
                null -> Dir().also { current.children[part] = it }
                is Dir -> next
                is FileNode -> error("is a file: $part")
            }
        }
    }

    override fun syncDirectory(path: String) {
        val d = dir(path)
        d.durableChildren = d.children.toMap()
    }

    override fun list(path: String): List<String> = (node(path) as? Dir)?.children?.keys?.sorted() ?: emptyList()

    override fun setModifiedTime(path: String, millis: Long): Boolean = exists(path)

    override fun usableSpace(): Long = Long.MAX_VALUE

    override fun totalSpace(): Long = Long.MAX_VALUE

    companion object {
        /** Everything in [disk] counts as already on storage, as if the phone had been off since. */
        fun startingFrom(disk: MemoryFileSystem): PowerCutFileSystem {
            val root = Dir()
            fun copy(path: String, into: Dir) {
                for (name in disk.list(path)) {
                    val child = if (path.isEmpty()) name else "$path/$name"
                    if (disk.isDirectory(child)) {
                        copy(child, Dir().also { into.children[name] = it })
                    } else {
                        val bytes = disk.readBytes(child)
                        into.children[name] = FileNode(bytes, bytes.copyOf())
                    }
                }
                into.durableChildren = into.children.toMap()
            }
            copy("", root)
            return PowerCutFileSystem(root)
        }
    }
}
