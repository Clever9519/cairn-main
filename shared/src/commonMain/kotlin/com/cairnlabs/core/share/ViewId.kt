package com.cairnlabs.core.share

import com.cairnlabs.core.crypto.VaultCrypto

/**
 * The share chooser's per-view id (P12-8): 8 bytes from libsodium, like every other random value (rule 1), never 0.
 * Not key material: it only tells this app's own "which app was chosen" report apart from a stale or forged one.
 */
internal object ViewId {
    fun next(): Long = generateSequence { fromLittleEndian(VaultCrypto.randomBytes(8)) }.first { it != 0L }

    fun fromLittleEndian(bytes: ByteArray): Long {
        require(bytes.size == 8)
        return bytes.foldIndexed(0L) { i, acc, b -> acc or ((b.toLong() and 0xFF) shl (8 * i)) }
    }
}
