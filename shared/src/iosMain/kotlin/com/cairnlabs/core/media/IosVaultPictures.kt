package com.cairnlabs.core.media

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.VaultThumbnails
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.viewer.PhotoResult
import com.cairnlabs.core.viewer.PhotoSource
import org.jetbrains.skia.Bitmap

/**
 * The grid's thumbnails on iPhone (P33.6), as `AndroidThumbnailSource` with `BitmapThumbnails`: the vault's own
 * cache, so the vault erases every decoded thumbnail when it locks or the item is deleted. A grid must use this,
 * never a cache of its own.
 */
internal class IosThumbnailSource(vault: UnlockedVaultV2) : ThumbnailSource<ImageBitmap> {

    private val cache: VaultThumbnails<Bitmap> = vault.thumbnails(
        maxBytes = MAX_BYTES,
        sizeOf = ::byteSize,
        // Erase, never close: a grid tile may still be drawing it (P6.1 decision 1).
        wipe = IosImages::erase,
        // The vault wipes `bytes` after this returns.
        decode = { bytes -> requireNotNull(IosImages.decode(bytes, ThumbnailFit.EDGE)) { "a thumbnail did not decode" } },
    )

    override fun lease(id: ObjectId): ThumbnailLease<ImageBitmap>? = cache.lease(id)?.let(::asImage)

    override fun leaseIfCached(id: ObjectId): ThumbnailLease<ImageBitmap>? = cache.leaseIfCached(id)?.let(::asImage)

    override fun clear() = cache.clear()

    override fun close() = cache.close()

    companion object {
        /** About 48 MiB, as on Android: ~85 thumbnails at 384 × 384. */
        const val MAX_BYTES = 48L * 1024 * 1024
    }
}

/**
 * Full photos for the viewer on iPhone (P33.6), as `AndroidPhotos`: decrypted whole into memory, decoded to fit
 * [longEdge] with the rotation applied, and the decrypted bytes zeroed at once. Nothing touches the disk.
 */
internal class IosPhotos(vault: UnlockedVaultV2, private val longEdge: Int) : PhotoSource<ImageBitmap>, AutoCloseable {

    /** maxBytes 0: nothing is kept once the viewer lets go of a photo; the viewer's leases are the cache. */
    private val cache: VaultThumbnails<Bitmap> = vault.decodedItems(
        maxBytes = 0,
        sizeOf = ::byteSize,
        wipe = IosImages::erase,
        load = { v, item -> decode(v, item, longEdge) },
    )

    override fun load(item: ItemV2): PhotoResult<ImageBitmap> {
        if (item.plaintextSize > MAX_BYTES) return PhotoResult.TooLarge
        val lease = cache.lease(item.id) ?: return PhotoResult.Failed
        return PhotoResult.Shown(asImage(lease))
    }

    override fun close() = cache.close()

    companion object {
        /** Larger files show their thumbnail instead (as on Android). */
        const val MAX_BYTES = 128L shl 20

        /** Longest edge of a decoded photo: about 50 MB at 4096 × 3072. */
        const val MAX_EDGE = 4096

        /** About twice the screen's longest edge in pixels, at most [MAX_EDGE]. */
        fun longEdgeFor(screenWidth: Int, screenHeight: Int): Int = minOf(2 * maxOf(screenWidth, screenHeight), MAX_EDGE).coerceAtLeast(1)

        fun decode(vault: UnlockedVaultV2, item: ItemV2, longEdge: Int): Bitmap? {
            if (item.plaintextSize > MAX_BYTES) return null
            val bytes = decryptWhole(vault, item)
            try {
                return IosImages.decode(bytes, longEdge)
            } finally {
                VaultCrypto.wipe(bytes)
            }
        }
    }
}

/**
 * Makes and stores a missing thumbnail (P33.6), as Android's `MissingThumbnails.regenerate` does for photos. Videos
 * are not read on iPhone yet (P33.10): false, and the grid shows its placeholder.
 */
internal object IosMissingThumbnails {
    /** The largest photo read whole to make one, as on Android. */
    private const val MAX_PHOTO_BYTES = 64L shl 20

    fun regenerate(vault: UnlockedVaultV2, item: ItemV2): Boolean {
        if (item.mediaType != ItemV2.MEDIA_PHOTO || item.plaintextSize > MAX_PHOTO_BYTES) return false
        val bytes = decryptWhole(vault, item)
        val made = try {
            kotlinx.cinterop.autoreleasepool { IosImages.thumbnail(bytes) }
        } finally {
            VaultCrypto.wipe(bytes)
        }
        val jpeg = made?.jpeg ?: return false
        try {
            vault.setThumbnail(item.id, jpeg)
        } finally {
            VaultCrypto.wipe(jpeg)
        }
        return true
    }
}

/** The whole item, decrypted into a new array the caller wipes. */
internal fun decryptWhole(vault: UnlockedVaultV2, item: ItemV2): ByteArray {
    val out = ByteArray(item.plaintextSize.toInt())
    var at = 0
    try {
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
    } catch (e: Throwable) {
        VaultCrypto.wipe(out)
        throw e
    }
    return out
}

private fun byteSize(bitmap: Bitmap): Long = bitmap.rowBytes.toLong() * bitmap.height

/** Wraps (does not copy) the leased bitmap as a Compose image. */
private fun asImage(lease: ThumbnailLease<Bitmap>): ThumbnailLease<ImageBitmap> {
    val image = lease.value.asComposeImageBitmap()
    return object : ThumbnailLease<ImageBitmap> {
        override val value = image
        override fun close() = lease.close()
    }
}
