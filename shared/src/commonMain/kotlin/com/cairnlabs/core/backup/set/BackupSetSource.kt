package com.cairnlabs.core.backup.set

import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.io.VaultFileSystem

/**
 * Where a restore reads a backup set from (§24.7): its heads and its pieces.
 * The folder (P10.7) and Drive (P10.8) implement it.
 */
interface BackupSetSource {

    /** The set's id from its folder's name (§24.2), when known; the head's `set_id` must then equal it (§24.4). */
    val setId: ByteArray?

    /**
     * The heads to try, in order: `head.new` first, only if its trailer
     * verifies, then `head` (§24.6). Empty when the set has no head. The
     * restore closes every one that is [AutoCloseable].
     */
    fun heads(): List<RandomAccessSource>

    /** The piece [name] (`<32 hex>.blob` or `.thumb`, §24.2), or null if the set does not hold it. The caller closes it. */
    fun openPiece(name: String): FileSource?
}

/**
 * A set kept as a folder, `<set_id hex>/` (§24.2), on [fs]. [folder] is the
 * set's folder; its last path part is the set id when it is exactly 32
 * lowercase hex characters, and otherwise the set id is not known.
 */
class FolderSetSource(private val fs: VaultFileSystem, private val folder: String) : BackupSetSource {

    private val dir = folder.trimEnd('/')
    private val parsedSetId: ByteArray? = dir.substringAfterLast('/').let { name ->
        if (SET_NAME.matches(name)) ByteArray(name.length / 2) { name.substring(2 * it, 2 * it + 2).toInt(16).toByte() } else null
    }

    override val setId: ByteArray? get() = parsedSetId?.copyOf()

    /**
     * §24.6: `head.new` if it exists and its trailer verifies, then `head` if
     * it exists. A `head` that fails its trailer is still listed, so opening
     * it reports the damage.
     */
    override fun heads(): List<RandomAccessSource> {
        val out = mutableListOf<FileSource>()
        try {
            val headNew = path(BackupSetV1.HEAD_NEW)
            if (fs.exists(headNew)) {
                val source = fs.openRead(headNew)
                val verified = try {
                    BackupSetV1.verify(source)
                } catch (e: Throwable) {
                    source.close()
                    throw e
                }
                if (verified) out += source else source.close()
            }
            val head = path(BackupSetV1.HEAD)
            if (fs.exists(head)) out += fs.openRead(head)
            return out
        } catch (e: Throwable) {
            for (s in out) {
                try {
                    s.close()
                } catch (c: Throwable) {
                    e.addSuppressed(c)
                }
            }
            throw e
        }
    }

    /** Refuses a [name] that is not a piece's (§24.2), so no other path is ever read. */
    override fun openPiece(name: String): FileSource? {
        require(PIECE_NAME.matches(name)) { "not a piece name" }
        val p = path(name)
        return if (fs.exists(p)) fs.openRead(p) else null
    }

    private fun path(name: String) = if (dir.isEmpty()) name else "$dir/$name"

    private companion object {
        val SET_NAME = Regex("^[0-9a-f]{32}$")
    }
}
