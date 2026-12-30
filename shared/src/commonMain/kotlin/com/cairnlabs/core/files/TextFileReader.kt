package com.cairnlabs.core.files

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.media.DecryptingReader

/** A plain-text file's text for the reader; [truncated] when the file was longer than [TextFileReader.MAX_BYTES]. */
data class TextContent(val text: String, val truncated: Boolean)

/** P16.5: reads a text file item into memory for the in-vault reader. */
object TextFileReader {

    const val MAX_BYTES = 1_048_576

    private const val BOM = '\uFEFF'

    /**
     * Worker thread. Reads at most [MAX_BYTES] and decodes UTF-8, bad bytes
     * becoming U+FFFD. A multi-byte sequence split by the cut is dropped, and
     * a leading byte-order mark is removed. The byte buffer is wiped; the
     * returned String cannot be (as for notes).
     */
    fun read(vault: UnlockedVaultV2, item: ItemV2): TextContent {
        val buffer: ByteArray
        val length: Int
        val truncated: Boolean
        DecryptingReader(vault.openItem(item.id)).use { reader ->
            truncated = reader.size > MAX_BYTES
            length = minOf(reader.size, MAX_BYTES.toLong()).toInt()
            buffer = ByteArray(length)
            try {
                var at = 0
                while (at < length) {
                    val n = reader.readAt(at.toLong(), buffer, at, length - at)
                    check(n > 0) { "the file ended early" }
                    at += n
                }
            } catch (e: Throwable) {
                VaultCrypto.wipe(buffer)
                throw e
            }
        }
        try {
            val end = if (truncated) withoutSplitTail(buffer, length) else length
            return TextContent(buffer.decodeToString(0, end).removePrefix(BOM.toString()), truncated)
        } finally {
            VaultCrypto.wipe(buffer)
        }
    }

    /** [length], less a trailing UTF-8 sequence that the cut left incomplete. */
    private fun withoutSplitTail(bytes: ByteArray, length: Int): Int {
        var start = length - 1
        // Step back over continuation bytes (10xxxxxx), at most 3, to the lead byte.
        while (start > 0 && length - start < 4 && (bytes[start].toInt() and 0xC0) == 0x80) start--
        if (start < 0) return length
        val lead = bytes[start].toInt() and 0xFF
        val needed = when {
            lead >= 0xF0 -> 4
            lead >= 0xE0 -> 3
            lead >= 0xC0 -> 2
            else -> 1
        }
        return if (length - start < needed) start else length
    }
}
