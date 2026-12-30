package com.cairnlabs.core.media

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.VaultThumbnails
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.viewer.PhotoResult
import com.cairnlabs.core.viewer.PhotoSource
import platform.UIKit.UIImage

/**
 * P33.10: the SwiftUI grid's thumbnails, as [IosThumbnailSource] for Compose: the vault's own cache, so the vault erases
 * every decoded thumbnail when it locks or the item is deleted. One per Photos session; closing it lets go of them all.
 */
internal class IosUiThumbnailSource(vault: UnlockedVaultV2) : ThumbnailSource<UIImage> {

    private val cache: VaultThumbnails<ErasableImage> = vault.thumbnails(
        maxBytes = IosThumbnailSource.MAX_BYTES,
        sizeOf = { it.byteSize },
        // Erase, never free: a tile may still be drawing it.
        wipe = { it.erase() },
        // The vault wipes `bytes` after this returns.
        decode = { bytes -> requireNotNull(IosImages.decodeUi(bytes, ThumbnailFit.EDGE)) { "a thumbnail did not decode" } },
    )

    override fun lease(id: ObjectId): ThumbnailLease<UIImage>? = cache.lease(id)?.let(::asUiImage)

    override fun leaseIfCached(id: ObjectId): ThumbnailLease<UIImage>? = cache.leaseIfCached(id)?.let(::asUiImage)

    override fun clear() = cache.clear()

    override fun close() = cache.close()
}

/**
 * P33.10: full photos for the SwiftUI viewer, as [IosPhotos]: decrypted whole into memory, decoded to fit [longEdge]
 * with the rotation applied, the decrypted bytes zeroed at once. Nothing touches the disk.
 */
internal class IosUiPhotos(vault: UnlockedVaultV2, private val longEdge: Int) : PhotoSource<UIImage>, AutoCloseable {

    private val cache: VaultThumbnails<ErasableImage> = vault.decodedItems(
        maxBytes = 0,
        sizeOf = { it.byteSize },
        wipe = { it.erase() },
        load = { v, item -> decode(v, item) },
    )

    override fun load(item: ItemV2): PhotoResult<UIImage> {
        if (item.plaintextSize > IosPhotos.MAX_BYTES) return PhotoResult.TooLarge
        val lease = cache.lease(item.id) ?: return PhotoResult.Failed
        return PhotoResult.Shown(asUiImage(lease))
    }

    override fun close() = cache.close()

    @OptIn(kotlinx.cinterop.BetaInteropApi::class)
    private fun decode(vault: UnlockedVaultV2, item: ItemV2): ErasableImage? {
        if (item.plaintextSize > IosPhotos.MAX_BYTES) return null
        val bytes = decryptWhole(vault, item)
        try {
            return kotlinx.cinterop.autoreleasepool { IosImages.decodeUi(bytes, longEdge) }
        } finally {
            VaultCrypto.wipe(bytes)
        }
    }
}

/** Wraps (does not copy) the leased picture's `UIImage`. */
private fun asUiImage(lease: ThumbnailLease<ErasableImage>): ThumbnailLease<UIImage> {
    val image = lease.value.image
    return object : ThumbnailLease<UIImage> {
        override val value = image
        override fun close() = lease.close()
    }
}
