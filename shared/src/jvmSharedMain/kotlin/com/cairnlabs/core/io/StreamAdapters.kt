package com.cairnlabs.core.io

import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * A backup file the user picked, read with random access through its
 * [FileChannel]. On Android that is
 * `ParcelFileDescriptor.AutoCloseInputStream(contentResolver.openFileDescriptor(uri, "r")).channel`.
 *
 * **Not** `FileInputStream(pfd.fileDescriptor)`: that stream does not keep the
 * `ParcelFileDescriptor` alive, and when the garbage collector reclaims it, it
 * closes the descriptor mid-read ("Bad file descriptor"). Found on the OnePlus
 * in P4.3; the AutoClose streams hold the descriptor and close it themselves.
 *
 * The channel must be seekable: a local file, or a provider that hands out a
 * real file descriptor. A provider that streams through a pipe cannot be read
 * this way, and this throws at construction rather than failing part-way.
 */
class ChannelSource(private val channel: FileChannel) : FileSource {

    override val size: Long = try {
        channel.size()
    } catch (e: IOException) {
        throw IOException("this file cannot be read with random access", e)
    }

    override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
        require(position >= 0 && position + length <= size) { "read past the end" }
        val buffer = ByteBuffer.wrap(into, offset, length)
        var at = position
        while (buffer.hasRemaining()) {
            val n = channel.read(buffer, at)
            if (n < 0) throw IOException("the file ended early")
            at += n
        }
    }

    override fun close() = channel.close()
}

/**
 * Writes a backup to an [OutputStream], such as
 * `contentResolver.openOutputStream(uri, "wt")` for a file the user picked,
 * or `ParcelFileDescriptor.AutoCloseOutputStream(pfd)` (never a bare
 * `FileOutputStream(pfd.fileDescriptor)`; see [ChannelSource]).
 * [sync] flushes, and fsyncs too when the stream is a [FileOutputStream].
 */
class StreamSink(private val stream: OutputStream) : ByteSink, AutoCloseable {

    override fun write(bytes: ByteArray, offset: Int, length: Int) = stream.write(bytes, offset, length)

    fun sync() {
        stream.flush()
        (stream as? FileOutputStream)?.fd?.sync()
    }

    override fun close() = stream.close()
}
