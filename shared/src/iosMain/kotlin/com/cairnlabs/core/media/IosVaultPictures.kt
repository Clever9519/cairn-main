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
import platform.darwin.DISPATCH_TIME_FOREVER
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait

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

/**
 * A photo's pixels for Smart features' reading, as Android's `DecodeSandbox.pixels`: decrypted whole into memory,
 * decoded to fit [side] with the rotation applied, and the decrypted bytes zeroed at once. Nothing touches the disk
 * (rule 6 on iPhone). iOS has no isolated decoding process, so ImageIO decodes in the app, as it does for the grid and
 * the viewer. Smart worker.
 */
internal object IosSmartPixels {
    /** The largest photo read whole for it, as [IosMissingThumbnails]. */
    private const val MAX_PHOTO_BYTES = 64L shl 20

    /** From here on a photo is read one at a time: the reading and the People page's faces have a queue each. */
    private const val BIG_BYTES = 16L shl 20

    /**
     * Held while a big photo is decrypted and decoded, never on the main thread and with nothing else waited for inside. A
     * lock waits no longer for it: it waits for the photo being decoded anyway, and the one that waits here then finds the
     * vault locked and ends.
     */
    private val oneBig = dispatch_semaphore_create(1)

    /**
     * [file]'s pixels: the file this phone holds, the photo's own or its smaller Drive copy (§26.10), at the length its
     * opened reader gives (review F1, 2026-12-25), never the original's size.
     */
    fun pixels(file: com.cairnlabs.core.smart.SmartFile, side: Int): com.cairnlabs.core.scan.ScanArgb? {
        if (file.mediaType != ItemV2.MEDIA_PHOTO || file.size <= 0 || file.size > MAX_PHOTO_BYTES) return null
        val big = file.size > BIG_BYTES
        if (big) dispatch_semaphore_wait(oneBig, DISPATCH_TIME_FOREVER)
        try {
            val bytes = file.open().use { opened -> decryptOpened(opened, MAX_PHOTO_BYTES) } ?: return null
            return argb(bytes, side)
        } finally {
            if (big) dispatch_semaphore_signal(oneBig)
        }
    }

    /** A picture already in memory (an item's preview, for a face crop). [encoded] stays the caller's to wipe. */
    fun pixels(encoded: ByteArray, side: Int): com.cairnlabs.core.scan.ScanArgb? =
        if (encoded.isEmpty()) null else kotlinx.cinterop.autoreleasepool { IosImages.argb(encoded, side) }

    private fun argb(bytes: ByteArray, side: Int): com.cairnlabs.core.scan.ScanArgb? {
        try {
            return kotlinx.cinterop.autoreleasepool { IosImages.argb(bytes, side) }
        } finally {
            VaultCrypto.wipe(bytes)
        }
    }
}

/**
 * The whole item as this phone holds it, its own file or its smaller Drive copy (§26.10), decrypted into a new array the
 * caller wipes. Sized by the opened reader, never by [ItemV2.plaintextSize], which is the original's.
 */
internal fun decryptWhole(vault: UnlockedVaultV2, item: ItemV2): ByteArray =
    // Never more than the original's size, which every caller has checked against its own limit: a copy is smaller.
    vault.openItem(item.id).use { opened -> requireNotNull(decryptOpened(opened, item.plaintextSize)) { "too large" } }

/** [opened]'s plaintext, read whole into a new array the caller wipes; null when it is longer than [max]. */
internal fun decryptOpened(opened: com.cairnlabs.core.engine.v2.OpenedItemV2, max: Long): ByteArray? {
    val size = opened.reader.trueLength
    if (size < 0 || size > max || size > Int.MAX_VALUE) return null
    val out = ByteArray(size.toInt())
    var at = 0
    try {
        opened.reader.readAll(
            object : ByteSink {
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    bytes.copyInto(out, at, offset, offset + length)
                    at += length
                }
            },
        )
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
