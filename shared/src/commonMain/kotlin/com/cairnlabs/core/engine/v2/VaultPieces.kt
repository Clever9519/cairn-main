package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.sync.LocalPieces
import com.cairnlabs.core.sync.SyncNames

/**
 * A v2 vault's containers under [paths], by piece name (§26.1): `<hex>.blob`
 * in `files/`, `<hex>.thumb` in `thumbs/`. A piece is the container itself,
 * so nothing is decrypted or sealed again: the set holds the same bytes the
 * vault does (same `vault_id`, area and VMK). Used on the live vault and on
 * a join's staging folder.
 */
internal class VaultPieces(private val fs: VaultFileSystem, private val paths: PathsV2) : LocalPieces {

    private class Where(val final: String, val tmp: String, val dir: String)

    private fun where(name: String): Where? = when (val p = SyncNames.parse(name)) {
        is SyncNames.Piece ->
            if (p.thumb) Where(paths.thumb(p.id), paths.tmpThumb(p.id), paths.thumbs)
            else Where(paths.blob(p.id), paths.tmpBlob(p.id), paths.files)
        else -> null
    }

    override fun has(name: String): Boolean = where(name)?.let { fs.exists(it.final) } ?: false

    override fun open(name: String): FileSource? = where(name)?.final?.takeIf { fs.exists(it) }?.let { fs.openRead(it) }

    /** Written to `tmp/` in parts of [PART_BYTES], fsynced, then renamed into place and its folder fsynced. */
    override fun receive(name: String, size: Long, read: (from: Long, toInclusive: Long) -> ByteArray) {
        val w = requireNotNull(where(name)) { "not a piece name" }
        require(size >= 0) { "a size is not negative" }
        fs.delete(w.tmp)
        try {
            fs.openWrite(w.tmp).use { sink ->
                var from = 0L
                while (from < size) {
                    val to = minOf(size, from + PART_BYTES) - 1
                    val part = read(from, to)
                    check(part.size.toLong() == to - from + 1) { "the set gave a part of the wrong length" }
                    sink.write(part, 0, part.size)
                    from = to + 1
                }
                sink.sync()
            }
            fs.rename(w.tmp, w.final)
        } catch (e: Throwable) {
            fs.delete(w.tmp)
            throw e
        }
        fs.syncDirectory(w.dir)
    }

    companion object {
        const val PART_BYTES = 4L * 1024 * 1024
    }
}
