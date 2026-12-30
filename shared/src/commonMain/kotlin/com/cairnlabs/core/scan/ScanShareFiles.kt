package com.cairnlabs.core.scan

import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.share.SharedFile

/** The copies one Share made (P23.3): a folder of its own in `share/`, and the files in it. */
class ScanShareCopy(val folder: String, val files: List<SharedFile>)

/**
 * The locked scanner's share copies (P23.3, CLAUDE.md rule 6: "a scan shared from the locked scanner"): the scan just
 * made, written from memory into a new folder of the private share folder, `share/<random>/`, the only folder the
 * share sheet's FileProvider serves. Deleted when the share returns or the scanner ends, and swept with the rest of
 * `share/` at every launch and on every lock ([com.cairnlabs.core.session.Housekeeping]).
 *
 * On the vault's I/O thread, behind the launch sweep, so a cold start from the shortcut cannot sweep a copy away
 * while it is in use. [files] is rooted at `filesDir`.
 */
class ScanShareFiles(
    private val files: VaultFileSystem,
    private val newFolderName: () -> String = { ObjectId.random().toHex() },
) {
    /**
     * Writes each of [outputs] under its own name. Null, with nothing left on disk, if any could not be written (no
     * room, or the scan was wiped meanwhile). [outputs] are only read.
     */
    fun write(outputs: List<ScanOutput>): ScanShareCopy? {
        if (outputs.isEmpty()) return null
        val folder = "${VaultPaths.SHARE}/${newFolderName()}"
        return try {
            if (files.usableSpace() < outputs.sumOf { it.size } + SPARE_BYTES) return null
            files.createDirectories(folder)
            val taken = HashSet<String>()
            val written = outputs.map { out ->
                val name = unique(out.name, taken)
                taken += name
                val path = "$folder/$name"
                files.openWrite(path).use { sink ->
                    val source = out.source()
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = source.read(buffer)
                        if (n < 0) break
                        sink.write(buffer, 0, n)
                        total += n
                    }
                    com.cairnlabs.core.crypto.VaultCrypto.wipe(buffer)
                    // Wiped while being read (the scanner ended): what was written is not the scan.
                    check(total == out.size) { "short" }
                }
                SharedFile(path, out.mimeType)
            }
            ScanShareCopy(folder, written)
        } catch (_: Exception) {
            delete(folder)
            null
        }
    }

    /** Deletes one Share's folder, whatever is in it. */
    fun delete(copy: ScanShareCopy) = delete(copy.folder)

    private fun delete(folder: String) {
        runCatching { files.deleteRecursively(folder) }
    }

    private fun unique(name: String, taken: Set<String>): String {
        if (name !in taken) return name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        return generateSequence(2) { it + 1 }.map { "$stem ($it)$ext" }.first { it !in taken }
    }

    companion object {
        /** Left free on the disk, as the vault's own share keeps. */
        const val SPARE_BYTES = com.cairnlabs.core.share.ShareModel.SPARE_BYTES
    }
}
