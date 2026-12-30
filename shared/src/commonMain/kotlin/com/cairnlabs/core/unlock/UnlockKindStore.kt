package com.cairnlabs.core.unlock

import com.cairnlabs.core.io.VaultFileSystem

/**
 * Remembers whether the vault takes a pattern or a PIN, so the unlock screen
 * knows which pad to show before anything is decrypted (P5.1, decision 1;
 * spec §1 and §16).
 *
 * `vault.hdr` has no field for it and the format stays frozen, so it lives in
 * its own five-byte file, `<filesDir>/unlock.kind`, **outside** `vault/`:
 * it is in no backup, and a restore or repair chooses a new secret anyway.
 * It tells an attacker nothing the unlock screen does not already show. It
 * holds no length, no hint, nothing else.
 *
 * ```
 * 0  3  magic "VUK"
 * 3  1  version 1
 * 4  1  kind: 1 = pattern, 2 = PIN
 * ```
 *
 * It only says which pad is shown **first**: each area keeps its own kind, and
 * the other pad is one tap away on every screen that asks for a current secret
 * (spec v2 §2, W-15; P21.12). A missing or unreadable file reads as null, and
 * the pattern pad is then shown first. It is never a reason to refuse an
 * unlock or to count a guess differently.
 */
class UnlockKindStore(private val fs: VaultFileSystem) {

    /** The configured kind, or null if the file is absent or damaged. */
    fun read(): UnlockKind? {
        val bytes = runCatching { if (fs.exists(PATH)) fs.readBytes(PATH) else null }.getOrNull() ?: return null
        if (bytes.size != SIZE) return null
        for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return null
        if (bytes[3] != VERSION) return null
        return when (bytes[4]) {
            PATTERN_BYTE -> UnlockKind.PATTERN
            PIN_BYTE -> UnlockKind.PIN
            else -> null
        }
    }

    /** Writes [kind] atomically: a temp file, fsync, rename, fsync of `filesDir` (spec §9's rule). */
    fun write(kind: UnlockKind) {
        val bytes = MAGIC + VERSION + if (kind == UnlockKind.PATTERN) PATTERN_BYTE else PIN_BYTE
        fs.writeDurably(TMP, bytes)
        fs.rename(TMP, PATH)
        fs.syncDirectory(ROOT)
    }

    /** Removes the file, for when the vault itself is deleted (P5.3's wipe). */
    fun delete() {
        fs.delete(TMP)
        fs.delete(PATH)
        fs.syncDirectory(ROOT)
    }

    companion object {
        const val PATH = "unlock.kind"
        const val TMP = "unlock.kind.tmp"
        private const val ROOT = ""
        private const val SIZE = 5
        private val MAGIC = byteArrayOf(0x56, 0x55, 0x4B) // "VUK"
        private const val VERSION: Byte = 1
        private const val PATTERN_BYTE: Byte = 1
        private const val PIN_BYTE: Byte = 2
    }
}
