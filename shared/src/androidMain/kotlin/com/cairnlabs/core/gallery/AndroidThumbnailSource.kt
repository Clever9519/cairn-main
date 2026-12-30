package com.cairnlabs.core.gallery

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.media.BitmapThumbnails

/**
 * [ThumbnailSource] on Android: the vault's [BitmapThumbnails] cache, with
 * each bitmap wrapped (not copied) as a Compose [ImageBitmap].
 */
class AndroidThumbnailSource(vault: UnlockedVaultV2) : ThumbnailSource<ImageBitmap> {

    private val cache = BitmapThumbnails.cache(vault)

    override fun lease(id: ObjectId): ThumbnailLease<ImageBitmap>? = cache.lease(id)?.let(::asImage)

    override fun leaseIfCached(id: ObjectId): ThumbnailLease<ImageBitmap>? = cache.leaseIfCached(id)?.let(::asImage)

    private fun asImage(lease: ThumbnailLease<android.graphics.Bitmap>): ThumbnailLease<ImageBitmap> {
        val image = lease.value.asImageBitmap()
        return object : ThumbnailLease<ImageBitmap> {
            override val value = image
            override fun close() = lease.close()
        }
    }

    override fun clear() = cache.clear()

    override fun close() = cache.close()
}
