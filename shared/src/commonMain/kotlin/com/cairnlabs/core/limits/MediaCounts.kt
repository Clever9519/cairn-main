package com.cairnlabs.core.limits

import com.cairnlabs.core.format.v2.ItemV2

/**
 * An area's photos, videos and files (Phase 11 plan §4.1): the one count both the Storage page and [ItemAllowance]
 * read, so the limit and the page never disagree. Give it `UnlockedVaultV2.items`, which leaves out Recently deleted
 * and the hidden unlock-history item. An in-memory filter of the open index: nothing is read or decrypted.
 */
class MediaCounts private constructor(val photos: List<ItemV2>, val videos: List<ItemV2>, val files: List<ItemV2>) {

    fun count(kind: LimitKind): Int = when (kind) {
        LimitKind.PHOTOS -> photos.size
        LimitKind.VIDEOS -> videos.size
        LimitKind.FILES -> files.size
    }

    companion object {
        fun of(items: List<ItemV2>): MediaCounts = MediaCounts(
            items.filter { it.mediaType == ItemV2.MEDIA_PHOTO },
            items.filter { it.mediaType == ItemV2.MEDIA_VIDEO },
            items.filter { it.mediaType == ItemV2.MEDIA_FILE },
        )
    }
}
