package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.PIECE_NAME
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.VaultFileSystem

/**
 * The live vault's pieces by their backup-set names (§24.2): `<32 hex>.blob`
 * is `vault/files/<hex>.blob`, `<32 hex>.thumb` is `vault/thumbs/<hex>.thumb`.
 * They are ciphertext containers already, so they go to a destination as they are.
 */
class LocalPieces(private val files: VaultFileSystem) {

    /** The piece [name], or null if it is not a piece name or the vault does not hold it. The caller closes it. */
    fun open(name: String): FileSource? {
        if (!PIECE_NAME.matches(name)) return null
        val id = VaultPaths.idFromFilename(name) ?: return null
        val path = if (name.endsWith(VaultPaths.THUMB_SUFFIX)) VaultPaths.live.thumb(id) else VaultPaths.live.blob(id)
        return if (files.exists(path) && !files.isDirectory(path)) files.openRead(path) else null
    }
}
