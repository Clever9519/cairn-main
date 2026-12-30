package com.cairnlabs.core.smart

import java.io.File
import java.security.MessageDigest

/**
 * The model files on this phone, on a plain folder so tests can run it (Android's folder: [ModelFiles]). Since
 * 2026-12-25 every Smart model is downloaded ([ModelDownloader]) and nothing is copied from the app. A file is
 * `<name>-<first 16 hex of its SHA-256>.<extension>` in the folder (the name the copies from the app had, so a phone
 * that has one keeps it); one being downloaded is that name and `.part`.
 *
 * A file is opened only once its SHA-256 matches [ModelFile.sha256]: hashed once in each process before its first use (a
 * set of checked paths), never trusted from an earlier run. A file that does not match is deleted, never opened. Only
 * the app's own model files, the same for everyone: nothing of the owner's.
 */
object ModelCopies {
    private val lock = Any()

    /** Paths whose hash was checked in this process. */
    private val checked = HashSet<String>()

    /** The finished file's name for [file]. */
    fun nameOf(file: ModelFile): String {
        val dot = file.name.lastIndexOf('.')
        val base = if (dot > 0) file.name.substring(0, dot) else file.name
        val ext = if (dot > 0) file.name.substring(dot) else ""
        return "$base-${file.sha256.take(16)}$ext"
    }

    fun fileOf(dir: File, file: ModelFile) = File(dir, nameOf(file))

    fun partOf(dir: File, file: ModelFile) = File(dir, nameOf(file) + PART)

    /** The file is here at its full size; its hash is checked at first use ([path]). Cheap: no reading. */
    fun present(dir: File, file: ModelFile): Boolean = fileOf(dir, file).let { it.isFile && it.length() == file.size }

    /** Bytes of [file] here: all of it, a cut-short part, or none. */
    fun bytesHere(dir: File, file: ModelFile): Long {
        if (present(dir, file)) return file.size
        val part = partOf(dir, file)
        return if (part.isFile) minOf(part.length(), file.size) else 0L
    }

    /** The file's path once its hash matches; null when it is not here or did not match (then it is deleted). Worker thread. */
    fun path(dir: File, file: ModelFile): String? = synchronized(lock) {
        val final = fileOf(dir, file)
        val at = final.absolutePath
        if (!final.isFile) {
            checked -= at
            return null
        }
        if (at in checked) return at
        if (final.length() == file.size && runCatching { sha256Of(final) }.getOrNull() == file.sha256) {
            checked += at
            return at
        }
        final.delete()
        checked -= at
        null
    }

    /**
     * A downloaded [part] whose hash the downloader has just checked becomes the file. False when it could not be
     * renamed. A part that does not match never comes here: the downloader deletes it.
     */
    internal fun finish(dir: File, file: ModelFile, part: File): Boolean = synchronized(lock) {
        val final = fileOf(dir, file)
        final.delete()
        if (!part.renameTo(final)) return false
        checked += final.absolutePath
        true
    }

    /**
     * [create] (a session) from the file's path. When that fails, the file is hashed again: one that no longer matches is
     * deleted (the feature then needs its download again); the failure is thrown either way.
     */
    fun <T> open(dir: File, file: ModelFile, create: (String) -> T): T {
        val at = path(dir, file) ?: error("model file not downloaded")
        return try {
            create(at)
        } catch (e: Exception) {
            synchronized(lock) { checked -= at }
            path(dir, file)
            throw e
        }
    }

    /** Deletes [file] (and any part of it), so the feature needs its download again. */
    fun discard(dir: File, file: ModelFile) = synchronized(lock) {
        val final = fileOf(dir, file)
        checked -= final.absolutePath
        final.delete()
        partOf(dir, file).delete()
        Unit
    }

    /** Deletes every file in [dir]: the owner's "Remove downloaded models". */
    fun removeAll(dir: File) = synchronized(lock) {
        checked.clear()
        dir.listFiles()?.forEach { it.delete() }
        Unit
    }

    /** Deletes what is not a file or part of [known] (an older model, a copy cut short by an older build). */
    fun sweep(dir: File, known: Collection<ModelFile>) = synchronized(lock) {
        val keep = known.flatMap { listOf(nameOf(it), nameOf(it) + PART) }.toSet()
        dir.listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
        Unit
    }

    /** Bytes of every model file and part in [dir]. */
    fun bytesIn(dir: File): Long = dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L

    fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return hex(digest.digest())
    }

    internal fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    const val PART = ".part"
}
