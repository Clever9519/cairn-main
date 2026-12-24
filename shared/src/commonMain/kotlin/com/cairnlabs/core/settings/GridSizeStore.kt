package com.cairnlabs.core.settings

import com.cairnlabs.core.io.VaultFileSystem

/**
 * `<filesDir>/grid` (Owner, build 21: the Photos grid kept forgetting its size): the grid's step, four bytes beside
 * `settings` and `camera`, outside `vault/`, so no backup carries it. Plain, like them: it says how big the owner likes
 * the tiles, nothing about what is in the vault, and one size serves every area. The vault's eraser deletes it.
 *
 * ```
 * 0  3  magic "VGS"
 * 3  1  the step, 0 to [LAST]
 * ```
 *
 * A missing or damaged file reads as null: the screen's own default.
 */
class GridSizeStore(private val fs: VaultFileSystem) {

    fun read(): Int? {
        val bytes = runCatching { if (fs.exists(PATH)) fs.readBytes(PATH) else null }.getOrNull() ?: return null
        if (bytes.size != SIZE || !bytes.copyOf(3).contentEquals(MAGIC)) return null
        val step = bytes[3].toInt()
        return if (step in 0..LAST) step else null
    }

    /** Atomic, as every other file: temp file, fsync, rename, fsync of `filesDir`. */
    fun write(step: Int) {
        require(step in 0..LAST) { "the grid's step is 0 to $LAST" }
        fs.writeDurably(TMP, MAGIC + byteArrayOf(step.toByte()))
        fs.rename(TMP, PATH)
        fs.syncDirectory(ROOT)
    }

    fun delete() {
        fs.delete(TMP)
        fs.delete(PATH)
        fs.syncDirectory(ROOT)
    }

    companion object {
        const val PATH = "grid"
        const val TMP = "grid.tmp"
        private const val ROOT = ""
        const val SIZE = 4
        /** The grid's last step (`GridZoom.LAST`). */
        const val LAST = 2
        private val MAGIC = byteArrayOf(0x56, 0x47, 0x53) // "VGS"
    }
}
