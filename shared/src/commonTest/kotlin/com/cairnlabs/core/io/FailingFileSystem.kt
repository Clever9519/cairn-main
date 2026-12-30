package com.cairnlabs.core.io

/**
 * A [VaultFileSystem] whose writes or deletes can be made to fail (P8.8), as
 * on a full or failing disk: unlike [CrashingFileSystem], the process lives on
 * and the caller sees an exception it must cope with.
 */
internal class FailingFileSystem(private val inner: VaultFileSystem) : VaultFileSystem by inner {

    /** While true, every write throws. */
    var failWrites = false

    /** Deleting anything at or under one of these paths throws. */
    val undeletable = mutableSetOf<String>()

    class DiskFailure : Exception("the disk refused")

    override fun openWrite(path: String): FileSink {
        if (failWrites) throw DiskFailure()
        return inner.openWrite(path)
    }

    override fun openAppend(path: String): FileSink {
        if (failWrites) throw DiskFailure()
        return inner.openAppend(path)
    }

    override fun writeDurably(path: String, bytes: ByteArray) {
        if (failWrites) throw DiskFailure()
        inner.writeDurably(path, bytes)
    }

    override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) {
        if (failWrites) throw DiskFailure()
        inner.overwriteDurably(path, position, bytes)
    }

    override fun delete(path: String) {
        refuseDelete(path)
        inner.delete(path)
    }

    override fun deleteRecursively(path: String) {
        refuseDelete(path)
        inner.deleteRecursively(path)
    }

    private fun refuseDelete(path: String) {
        if (undeletable.any { path == it || path.startsWith("$it/") || it.startsWith("$path/") }) throw DiskFailure()
    }
}
