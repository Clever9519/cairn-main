package com.cairnlabs.core.engine

import com.cairnlabs.core.io.VaultFileSystem

/**
 * Which format a vault folder holds (P14.7). Told by its file names, `index`
 * for v2 and `manifest` for v1, **never by a header byte**, which may be
 * damaged (spec v2 §19; the draft's §21). A v2 folder never has a
 * `manifest`, a v1 folder never an `index`.
 */
enum class VaultFolder {
    NONE, V1, V2;

    companion object {
        const val LIVE = "vault"

        /** What [base] holds; [NONE] if it is missing or has neither file. */
        fun detect(fs: VaultFileSystem, base: String = LIVE): VaultFolder = when {
            !fs.isDirectory(base) -> NONE
            fs.exists("$base/index") -> V2
            fs.exists("$base/manifest") -> V1
            // A v1 vault mid-commit has its manifest in tmp/ only (v1 §7.2); its anchor finishes it at unlock.
            fs.exists("$base/tmp/manifest") -> V1
            fs.exists("$base/tmp/index") -> V2
            else -> NONE
        }
    }
}
