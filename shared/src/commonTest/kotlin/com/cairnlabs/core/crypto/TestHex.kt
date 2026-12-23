package com.cairnlabs.core.crypto

/**
 * Hex helpers for the test vectors. Test-only: production code never turns key
 * material into a `String`, which is what a hex encoder does.
 */
internal fun hex(s: String): ByteArray {
    val clean = s.filterNot { it.isWhitespace() }
    require(clean.length % 2 == 0) { "odd hex length: ${clean.length}" }
    return ByteArray(clean.length / 2) { i ->
        clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }
}

internal fun ByteArray.toHex(): String =
    joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

/**
 * Closes a [SecretBytes] after [block]. Needed because `SecretBytes.use` is the
 * member that lends out the raw bytes, which shadows the standard `use` that
 * closes.
 */
internal inline fun <R> SecretBytes.closing(block: (SecretBytes) -> R): R =
    try {
        block(this)
    } finally {
        close()
    }
