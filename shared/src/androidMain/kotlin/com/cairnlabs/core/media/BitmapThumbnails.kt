package com.cairnlabs.core.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultThumbnails

/**
 * The gallery grid's cache of decoded thumbnails (P4.6, closing the gap P4.4
 * left). Decoded pixels are the larger plaintext — about 576 KB for a
 * 384 × 384 thumbnail against ~30 KB of JPEG — so they live in the vault's
 * own cache: the vault wipes every entry when it locks or when the item is
 * deleted, by erasing the pixels and recycling the bitmap. A grid must use
 * this, never a cache of its own.
 */
object BitmapThumbnails {

    /** About 48 MiB: ~85 thumbnails at 384 × 384, a few screens of a 3–4 column grid. */
    const val DEFAULT_MAX_BYTES = 48L * 1024 * 1024

    fun cache(vault: UnlockedVaultV2, maxBytes: Long = DEFAULT_MAX_BYTES): VaultThumbnails<Bitmap> =
        vault.thumbnails(
            maxBytes = maxBytes,
            sizeOf = { it.allocationByteCount.toLong() },
            // Erase, never recycle: a grid tile may still be drawing it (P6.1 decision 1).
            wipe = AndroidThumbnails::erase,
            decode = { bytes ->
                // Mutable so that wipe can erase it; the vault wipes `bytes` after this returns.
                val options = BitmapFactory.Options().apply { inMutable = true }
                requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)) { "a thumbnail did not decode" }
            },
        )
}
