package com.cairnlabs.core.io

/**
 * Every disk operation the vault engine performs, and nothing else.
 *
 * Paths are relative to one root (on Android, `filesDir`), use `/` as the
 * separator, and never contain `..`. Keeping the engine behind this interface
 * does three things: common code needs no I/O library (CLAUDE.md: ask before
 * adding one), the same engine runs on a future iOS app, and the tests can put
 * a crash between any two operations (docs/VAULT_FORMAT.md §9: "P4.2 tests
 * every step by killing the process at each point").
 *
 * **Durability is explicit.** A file's bytes are not durable until
 * [FileSink.sync] or [writeDurably] returns, and a directory's entries — a
 * file created, renamed or deleted in it — are not durable until
 * [syncDirectory] on that directory returns. Spec §9's rule, write into
 * `tmp/` → fsync → rename → fsync the directory, is built from these pieces
 * by the engine; this interface does not hide it.
 */
interface VaultFileSystem {

    fun exists(path: String): Boolean

    fun isDirectory(path: String): Boolean

    /** Size in bytes of the file at [path]. Throws if it is not a file. */
    fun size(path: String): Long

    /** The whole file. Only for small files: headers, the manifest, the state. */
    fun readBytes(path: String): ByteArray

    /** Opens [path] for random-access reads. The caller closes it. */
    fun openRead(path: String): FileSource

    /**
     * Creates or truncates [path] and opens it for writing. Nothing is durable
     * until [FileSink.sync]. The parent directory must exist.
     */
    fun openWrite(path: String): FileSink

    /**
     * Opens [path] for writing behind what it holds, creating it if it is missing: a download that was cut off goes on where it was
     * (docs/DESIGN_CLOUD_2.md, part C). As [openWrite] in all else. [FileSink.writeAt] counts from the start of the file.
     */
    fun openAppend(path: String): FileSink

    /** Writes [bytes] to [path], replacing it, and fsyncs before returning. */
    fun writeDurably(path: String, bytes: ByteArray)

    /**
     * Overwrites [bytes] at [position] inside an existing file, never
     * extending it, and fsyncs before returning. Spec §9.1 uses this to destroy
     * a container's wrapped key before the file is deleted.
     */
    fun overwriteDurably(path: String, position: Long, bytes: ByteArray)

    /**
     * Renames [from] to [to], replacing [to] if it exists. Atomic with respect
     * to a crash: afterwards a reader sees the old [to] or the new one, never
     * part of either. Both must be on the same filesystem. Also renames a
     * directory, provided [to] does not exist.
     */
    fun rename(from: String, to: String)

    /**
     * Makes the entries of the directory at [path] durable: every file or
     * folder created, renamed into or out of, or deleted from it so far
     * survives a power cut once this returns. `""` is the root. Spec §9.
     *
     * Without it a rename is atomic but not durable: on f2fs, which most
     * Android phones use, it can stay unwritten until the next checkpoint (up
     * to about a minute), even after a later fsync of some other file (N-1).
     */
    fun syncDirectory(path: String)

    /** Deletes a file or an empty directory. Does nothing if it is absent. */
    fun delete(path: String)

    /** Deletes [path] and everything under it. Does nothing if it is absent. */
    fun deleteRecursively(path: String)

    /** Creates [path] and any missing parents. */
    fun createDirectories(path: String)

    /** The names (not paths) of the entries directly inside [path], or empty if absent. */
    fun list(path: String): List<String>

    /**
     * Sets the modification time, in milliseconds since the epoch. Best effort:
     * returns false where the platform refuses. Spec §6.3: the vault sets every
     * mtime to one fixed value so the filesystem says less about when items
     * were added. It cannot touch ctime; see §13.
     */
    fun setModifiedTime(path: String, millis: Long): Boolean

    /** Bytes free for this app on the storage holding the root. Restore checks it before writing. */
    fun usableSpace(): Long

    /** How large the storage holding the root is, in bytes, whatever is on it: some of it stays free beside what is fetched from a backup. */
    fun totalSpace(): Long
}

/** A file open for reading. */
interface FileSource : RandomAccessSource, AutoCloseable

/** A file open for writing. Appends with [write]; [writeAt] patches earlier bytes. */
interface FileSink : SeekableSink, AutoCloseable {
    /** Flushes everything written so far to the storage device (fsync). */
    fun sync()

    /**
     * Makes a file that was just opened with [VaultFileSystem.openWrite], and is still empty, [size] zero bytes long, so that [writeAt] can
     * fill it in any order. A real disk takes no room for what is not written yet.
     */
    fun reserve(size: Long) {
        val zeros = ByteArray(minOf(size, 64L * 1024).toInt())
        var left = size
        while (left > 0) {
            val n = minOf(left, zeros.size.toLong()).toInt()
            write(zeros, 0, n)
            left -= n
        }
    }
}
