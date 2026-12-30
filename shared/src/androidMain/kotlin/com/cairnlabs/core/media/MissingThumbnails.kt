package com.cairnlabs.core.media

import android.media.MediaDataSource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.awayItems
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink

/**
 * A `MediaDataSource` over an item in the vault, decrypting one chunk at a
 * time ([DecryptingReader]). What the decoder copies out of it is plaintext
 * in the decoder's own memory, which this app cannot wipe; that is the same
 * for every decoder the app will ever use, and it ends with the decoder.
 */
class VaultMediaDataSource(private val reader: DecryptingReader) : MediaDataSource() {
    override fun getSize(): Long = reader.size
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
        reader.readAt(position, buffer, offset, size)
    override fun close() = reader.close()
}

/**
 * Makes thumbnails for items that have none (P4.6): after a repair (spec
 * §7.4 leaves adopted items without one) or an import whose thumbnail did not
 * decode. Run it on the vault I/O thread after an unlock; the gallery (P6.1)
 * decides when.
 *
 * Photos are decrypted whole into memory, up to [maxPhotoBytes], decoded, and
 * wiped. Videos are read through [VaultMediaDataSource], a chunk at a time.
 * Anything that will not decode, such as a file of unknown type, is skipped
 * and keeps no thumbnail. Nothing touches disk but the new thumbnail.
 */
object MissingThumbnails {

    /** Photos larger than this are skipped rather than decrypted whole. */
    const val DEFAULT_MAX_PHOTO_BYTES = 64L * 1024 * 1024

    /** Makes a thumbnail for every item without one. Returns how many were made. */
    fun regenerate(vault: UnlockedVaultV2, maxPhotoBytes: Long = DEFAULT_MAX_PHOTO_BYTES): Int =
        vault.manifest.items.filter { !it.isHistoryItem && !vault.hasThumbnailPicture(it.id) }.count { regenerate(vault, it, maxPhotoBytes) }

    /** Makes and stores [item]'s thumbnail. False if it would not decode, or is too large. */
    fun regenerate(vault: UnlockedVaultV2, item: ItemV2, maxPhotoBytes: Long = DEFAULT_MAX_PHOTO_BYTES): Boolean {
        // §8.4: an item only in a backup is not tried (and does not end the run over the others).
        if (item.id in vault.awayItems()) return false
        val made = when (item.mediaType) {
            ItemV2.MEDIA_VIDEO ->
                VaultMediaDataSource(DecryptingReader(vault.openItem(item.id))).use { AndroidThumbnails.videoFrom(it) }
            else -> {
                if (item.plaintextSize > maxPhotoBytes) return false
                val bytes = decryptWhole(vault, item)
                try {
                    AndroidThumbnails.imageFromBytes(bytes)
                } finally {
                    VaultCrypto.wipe(bytes)
                }
            }
        }
        val jpeg = made.jpeg ?: return false
        try {
            vault.setThumbnail(item.id, jpeg)
        } finally {
            VaultCrypto.wipe(jpeg)
        }
        return true
    }

    private fun decryptWhole(vault: UnlockedVaultV2, item: ItemV2): ByteArray {
        val out = ByteArray(item.plaintextSize.toInt())
        var at = 0
        vault.openItem(item.id).use { opened ->
            opened.reader.readAll(
                object : ByteSink {
                    override fun write(bytes: ByteArray, offset: Int, length: Int) {
                        bytes.copyInto(out, at, offset, offset + length)
                        at += length
                    }
                },
            )
        }
        return out
    }
}
