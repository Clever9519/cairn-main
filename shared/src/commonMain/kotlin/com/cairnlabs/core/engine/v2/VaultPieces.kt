package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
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
internal class VaultPieces(
    private val fs: VaultFileSystem,
    private val paths: PathsV2,
    /** Whether a file is that of a piece, with so many bytes in it, all of it ([opensWhole]). Null: this vault cannot tell. */
    private val opens: ((file: FileSource, piece: ObjectId, content: Long) -> Boolean)? = null,
    private val waiting: (String) -> Boolean = { false },
) : LocalPieces {

    private class Where(val final: String, val tmp: String, val dir: String)

    private fun where(name: String): Where? = when (val p = SyncNames.parse(name)) {
        is SyncNames.Piece ->
            if (p.thumb) Where(paths.thumb(p.id), paths.tmpThumb(p.id), paths.thumbs)
            else Where(paths.blob(p.id), paths.tmpBlob(p.id), paths.files)
        else -> null
    }

    override fun has(name: String): Boolean = where(name)?.let { fs.exists(it.final) } ?: false

    /** In `arriving/`, whole or not, or wherever [waiting] knows of. */
    override fun waits(name: String): Boolean = fs.exists("${paths.arriving}/$name") || waiting(name)

    override fun open(name: String): FileSource? = where(name)?.final?.takeIf { fs.exists(it) }?.let { fs.openRead(it) }

    /** Written to `tmp/` in parts of [PART_BYTES], fsynced, then renamed into place and its folder fsynced. */
    override fun receive(name: String, size: Long, read: (from: Long, toInclusive: Long) -> ByteArray) = receive(name, size, read, check = null)

    private class DoesNotOpen : Exception()

    override fun receiveInstead(name: String, size: Long, piece: ObjectId, content: Long, sha256: String?, read: (from: Long, toInclusive: Long) -> ByteArray): Boolean = try {
        receive(name, size, read, check = opens?.let { opens -> { file -> if (!opensHere(opens, file, piece, content)) { if (sha256 != null && sha256Of(file) != sha256) throw DestinationException(Problem.UNREACHABLE) else throw DoesNotOpen() } } })
        true
    } catch (e: DoesNotOpen) {
        false
    }

    /** One that only a newer app could open is no use here either. Thrown on, it would come again with every sync, and never be taken. */
    private fun opensHere(opens: (FileSource, ObjectId, Long) -> Boolean, file: FileSource, piece: ObjectId, content: Long): Boolean = try {
        opens(file, piece, content)
    } catch (e: UnsupportedFormatVersionException) {
        false
    }

    private fun sha256Of(file: FileSource): String {
        val sha = VaultCrypto.streamingSha256()
        val part = ByteArray(minOf(PART_BYTES, maxOf(file.size, 1L)).toInt())
        var at = 0L
        while (at < file.size) {
            val n = minOf(part.size.toLong(), file.size - at).toInt()
            file.readFully(at, part, 0, n)
            sha.update(part, 0, n)
            at += n
        }
        return hexOf(sha.finish())
    }

    /** As the other, and [check] looks at the whole file while it is still in `tmp/`: what it throws leaves no file behind. */
    fun receive(name: String, size: Long, read: (from: Long, toInclusive: Long) -> ByteArray, check: ((FileSource) -> Unit)?) {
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
            if (check != null) fs.openRead(w.tmp).use(check)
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
