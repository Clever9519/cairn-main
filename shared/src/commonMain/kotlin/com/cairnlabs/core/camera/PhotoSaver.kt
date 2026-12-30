package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.MediaSniffer
import com.cairnlabs.core.io.ByteSource

/** What the platform reads from a photo before it is stored: its thumbnail and size after rotation (0 if unknown). */
class PhotoFacts(val thumbnail: ByteArray?, val width: Long, val height: Long)

/**
 * Puts a photo from the camera into the vault (P7.2 decision 1): the JPEG as
 * the camera made it, with a thumbnail from the same bytes, never written
 * anywhere but the encrypted item. Worker thread.
 *
 * Nothing is removed from it (P21.21, Owner 2026-11-29): the vault stores
 * what the camera hands it.
 *
 * [camera]'s bytes are wiped when this returns, whatever happens. A lock while saving
 * throws [com.cairnlabs.core.engine.VaultLockedException] and nothing is kept
 * (P4.5: work in progress loses).
 */
class PhotoSaver(
    private val describe: (ByteArray) -> PhotoFacts,
    private val now: () -> Long,
) {
    fun save(vault: UnlockedVaultV2, camera: ByteArray): ItemV2 = save(vault, camera, ItemV2.SOURCE_VAULT_CAMERA)

    /** [source]: the vault camera's 1, or the phone camera's 2 for a phone-camera JPEG (spec §8.3 field 25; P18.8 fix round). */
    private fun save(vault: UnlockedVaultV2, camera: ByteArray, source: Long): ItemV2 =
        withCameraPhoto(camera, describe) { _, facts, content ->
            val taken = now()
            vault.addItem(
                NewItemV2(
                    mediaType = ItemV2.MEDIA_PHOTO,
                    mimeType = "image/jpeg",
                    createdAt = taken,
                    addedAt = taken,
                    width = facts?.width ?: 0,
                    height = facts?.height ?: 0,
                    modifiedOnImport = false,
                    // Spec §8.3 field 25 (review M3): the vault's own camera, as the locked camera writes it.
                    source = source,
                ),
                content,
                facts?.thumbnail,
            )
        }

    /**
     * A photo the phone's own camera app took (P8.6), read whole into memory
     * from its temp file. Unlike our camera, the phone's may write HEIC and
     * may embed location, so the type comes from the first bytes. It is stored
     * as received, location and all (P21.21).
     *
     * - **Anything that is not a photo** (a video, unknown bytes) is refused.
     *
     * Refusals throw. [photo] is wiped when this returns, whatever happens.
     */
    fun savePhoneCameraPhoto(vault: UnlockedVaultV2, photo: ByteArray): ItemV2 {
        val guess = MediaSniffer.sniff(photo)
        if (guess.mediaType != ItemV2.MEDIA_PHOTO || guess.mimeType == MediaSniffer.UNKNOWN_MIME) {
            VaultCrypto.wipe(photo)
            throw NotAPhotoException()
        }
        if (guess.mimeType == "image/jpeg") return save(vault, photo, source = ItemV2.SOURCE_PHONE_CAMERA)
        var facts: PhotoFacts? = null
        try {
            facts = describeOrNull(photo)
            val raw = arraySource(photo)
            val taken = now()
            return vault.addItem(
                NewItemV2(
                    mediaType = ItemV2.MEDIA_PHOTO,
                    mimeType = guess.mimeType,
                    createdAt = taken,
                    addedAt = taken,
                    width = facts?.width ?: 0,
                    height = facts?.height ?: 0,
                    modifiedOnImport = false,
                    source = ItemV2.SOURCE_PHONE_CAMERA,
                ),
                raw,
                facts?.thumbnail,
            )
        } finally {
            VaultCrypto.wipe(photo)
            facts?.thumbnail?.let(VaultCrypto::wipe)
        }
    }

    private fun describeOrNull(photo: ByteArray): PhotoFacts? = describeOrNull(describe, photo)

}

/** What the phone's camera app wrote is not a photo the vault knows (P8.6). The message is fixed. */
class NotAPhotoException : Exception("not a photo")

/**
 * What every photo from the vault's own camera goes through before it is sealed, with the vault
 * open ([PhotoSaver.save], P7.2) or locked ([InboxSavers.savePhotoLocked], P17.2), so the two cannot
 * drift apart:
 *
 * the thumbnail and size are made ([describe]), or left unknown if that fails (P8.8). Nothing is removed from the JPEG
 * (P21.21, Owner 2026-11-29: the vault stores what the camera hands it).
 *
 * [use] gets the JPEG, the facts and a stream of it, and does the sealing. When this
 * returns or throws, [camera], the JPEG and the thumbnail are wiped, whatever happens.
 */
internal fun <T> withCameraPhoto(
    camera: ByteArray,
    describe: (ByteArray) -> PhotoFacts,
    use: (jpeg: ByteArray, facts: PhotoFacts?, content: ByteSource) -> T,
): T {
    var facts: PhotoFacts? = null
    try {
        facts = describeOrNull(describe, camera)
        return use(camera, facts, arraySource(camera))
    } finally {
        VaultCrypto.wipe(camera)
        facts?.thumbnail?.let(VaultCrypto::wipe)
    }
}

/**
 * The thumbnail and size, or null if making them failed (P8.8). A camera
 * photo has no other copy, so a thumbnail that cannot be made must not
 * cost the photo: it is stored without one, with its size unknown (spec
 * §6.3 allows 0), and the gallery makes the thumbnail after the next
 * unlock, as it does for an import whose thumbnail failed. Videos already
 * did this ([VideoSaver]).
 */
internal fun describeOrNull(describe: (ByteArray) -> PhotoFacts, photo: ByteArray): PhotoFacts? =
    runCatching { describe(photo) }.getOrNull()

/** [bytes] as a stream, read in place. */
internal fun arraySource(bytes: ByteArray): ByteSource {
    var at = 0
    return ByteSource { into ->
        if (at >= bytes.size) return@ByteSource -1
        val n = minOf(into.size, bytes.size - at)
        bytes.copyInto(into, 0, at, at + n)
        at += n
        n
    }
}
