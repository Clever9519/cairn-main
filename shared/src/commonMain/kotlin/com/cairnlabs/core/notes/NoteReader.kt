package com.cairnlabs.core.notes

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.NotePayload
import com.cairnlabs.core.format.NotePayloadCodec
import com.cairnlabs.core.format.v2.ItemV2

/**
 * Reads a note or record's payload out of the open vault (P18.3, used by the editor and, since P18.7, by the
 * incident report). The payload's bytes are wiped as soon as they are decoded; the decoded text is ordinary
 * strings. Worker thread. Throws if the vault is locked or the content does not decode.
 */
object NoteReader {
    fun read(vault: UnlockedVaultV2, item: ItemV2): NotePayload {
        val bytes = vault.openItem(item.id).use { opened ->
            val out = ArrayList<ByteArray>()
            var total = 0
            opened.reader.readAll { b, off, len ->
                out += b.copyOfRange(off, off + len)
                total += len
            }
            ByteArray(total).also { all ->
                var at = 0
                for (part in out) {
                    part.copyInto(all, at)
                    at += part.size
                    VaultCrypto.wipe(part)
                }
            }
        }
        try {
            return NotePayloadCodec.decode(bytes)
        } finally {
            VaultCrypto.wipe(bytes)
        }
    }
}
