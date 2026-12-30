package com.cairnlabs.core.io

/** Thrown in place of a process death. Nothing should ever catch it but a test. */
internal class SimulatedCrash : Error("simulated crash")

/**
 * Wraps a [VaultFileSystem] and dies just before mutating step [crashAtStep]
 * (1-based), leaving the disk exactly as it was after step `crashAtStep - 1`.
 * With [crashAtStep] null it only counts, which is how a test learns how many
 * steps an operation takes before trying a crash at each one.
 *
 * A step is every call that changes the disk: opening a file for writing,
 * each write or patch to it, each fsync, each durable write, overwrite,
 * rename, delete, directory creation and directory fsync. Setting an mtime is not counted: a
 * crash before it leaves one un-normalised timestamp, which hides less but
 * breaks nothing, and counting it would multiply the steps for no new case.
 *
 * [die] defaults to throwing [SimulatedCrash]; the real-process test passes
 * `Runtime.halt` instead. Open files are closed first, so a real filesystem
 * on Windows can still rename and delete them afterwards.
 */
internal class CrashingFileSystem(
    private val delegate: VaultFileSystem,
    /** May be set later, past [steps], to die in the middle of one thing of many. */
    var crashAtStep: Int? = null,
    private val die: () -> Nothing = { throw SimulatedCrash() },
) : VaultFileSystem by delegate {

    var steps = 0
        private set

    private val open = mutableListOf<AutoCloseable>()

    private fun step() {
        steps++
        if (steps == crashAtStep) {
            open.forEach { runCatching { it.close() } }
            open.clear()
            die()
        }
    }

    override fun openRead(path: String): FileSource {
        val source = delegate.openRead(path)
        open += source
        return object : FileSource by source {
            override fun close() {
                open -= source
                source.close()
            }
        }
    }

    override fun openWrite(path: String): FileSink {
        step()
        return counting(delegate.openWrite(path))
    }

    override fun openAppend(path: String): FileSink {
        step()
        return counting(delegate.openAppend(path))
    }

    private fun counting(sink: FileSink): FileSink {
        open += sink
        return object : FileSink {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                step()
                sink.write(bytes, offset, length)
            }
            override fun writeAt(position: Long, bytes: ByteArray) {
                step()
                sink.writeAt(position, bytes)
            }
            override fun sync() {
                step()
                sink.sync()
            }
            override fun close() {
                open -= sink
                sink.close()
            }
        }
    }

    override fun writeDurably(path: String, bytes: ByteArray) {
        step()
        delegate.writeDurably(path, bytes)
    }

    override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) {
        step()
        delegate.overwriteDurably(path, position, bytes)
    }

    override fun rename(from: String, to: String) {
        step()
        delegate.rename(from, to)
    }

    override fun syncDirectory(path: String) {
        step()
        delegate.syncDirectory(path)
    }

    override fun delete(path: String) {
        step()
        delegate.delete(path)
    }

    override fun deleteRecursively(path: String) {
        step()
        delegate.deleteRecursively(path)
    }

    override fun createDirectories(path: String) {
        step()
        delegate.createDirectories(path)
    }
}
