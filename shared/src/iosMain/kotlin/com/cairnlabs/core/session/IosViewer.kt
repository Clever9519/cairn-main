package com.cairnlabs.core.session

import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryOrder
import com.cairnlabs.core.gallery.ThumbnailRequests
import com.cairnlabs.core.ui.nameWithoutEnding
import com.cairnlabs.core.viewer.PageState
import com.cairnlabs.core.viewer.ViewerModel
import platform.UIKit.UIImage

/**
 * The photo viewer, over the grid ([IosPhotosTab.openViewer]) or over Recently Deleted ([IosDeleted.openViewer]):
 * it pages through [items], in their order.
 */
class IosViewer internal constructor(
    private val items: () -> List<ItemV2>,
    private val thumbs: ThumbnailRequests<UIImage>,
    private val viewer: ViewerModel<UIImage>,
    private val alsoWatched: () -> Any?,
    /** An item by its key, where the owner of [items] has a quicker way than looking through them. */
    private val find: ((String) -> ItemV2?)? = null,
    /** Closed: a due timer may delete the item again. Nothing to let go of over Recently Deleted, or over a note, which holds it itself. */
    private val letGo: () -> Unit = {},
    /** P33.10b: a video's bytes for Apple's player. */
    private val newVideo: (ItemV2) -> IosVideo,
) {
    private var closed = false

    fun watched(): Any? {
        viewer.index
        items().forEach { viewer.state(it) }
        alsoWatched()
        return null
    }

    private fun item(key: String): ItemV2? = if (find != null) find.invoke(key) else items().firstOrNull { it.id.toHex() == key }

    /** The items it pages through, as keys, in order. */
    val keys: List<String> get() = items().map { it.id.toHex() }

    val index: Int get() = viewer.index

    fun show(index: Int) {
        if (!closed) viewer.show(index)
    }

    /** The item on screen, or null when the list emptied under it. */
    val currentKey: String? get() = viewer.current?.id?.toHex()

    /** 0 loading, 1 shown ([photo]), 2 too large, 3 failed, 4 a video. */
    fun pageKind(key: String): Int {
        val item = item(key) ?: return 3
        return when (viewer.state(item)) {
            is PageState.Loading -> 0
            is PageState.Shown -> 1
            is PageState.TooLarge -> 2
            is PageState.Failed, is PageState.Away -> 3
            is PageState.Video -> 4
        }
    }

    /** When item [key] was taken (or added), ms since the epoch; 0 if it is gone. */
    fun dateMillis(key: String): Long = item(key)?.let(GalleryOrder::dateOf) ?: 0L

    /** The photo's name, without its ending, as Android's viewer shows it over the date; null if it has none. */
    fun title(key: String): String? =
        item(key)?.originalName?.takeIf { it.isNotBlank() }?.let(::nameWithoutEnding)

    fun favourite(key: String): Boolean = item(key)?.favourite ?: false

    fun isVideo(key: String): Boolean = item(key)?.mediaType == ItemV2.MEDIA_VIDEO

    /** Item [key]'s decoded photo, while it is shown; null otherwise. */
    fun photo(key: String): UIImage? {
        val item = item(key) ?: return null
        return (viewer.state(item) as? PageState.Shown<UIImage>)?.image
    }

    /** Item [key]'s thumbnail, shown while its photo loads. */
    fun thumbnail(key: String, onReady: (UIImage?) -> Unit): IosCancel = lease(thumbs, item(key)?.id, onReady)

    /** P33.10b: video [key]'s bytes for Apple's player, or null if it is not a video or is gone. Swift closes it. */
    fun video(key: String): IosVideo? {
        val item = item(key) ?: return null
        if (closed || item.mediaType != ItemV2.MEDIA_VIDEO) return null
        return newVideo(item)
    }

    /** P33.10b: the photos (not videos) the slideshow shows, in order. */
    val photoKeys: List<String> get() = items().filter { it.mediaType == ItemV2.MEDIA_PHOTO }.map { it.id.toHex() }

    fun close() {
        if (closed) return
        closed = true
        letGo()
        viewer.dispose()
    }
}

/**
 * The bridge for Info's note and name ([saveInfo]): for `IosPhotosTab.saveInfo`, which has the model. Waits a tenth of a
 * second between looks while the grid's model is busy.
 */
internal fun saveInfoFromViewer(
    host: com.cairnlabs.core.IosAppHost,
    vault: com.cairnlabs.core.engine.v2.UnlockedVaultV2,
    model: com.cairnlabs.core.gallery.GalleryModel<UIImage>,
    id: com.cairnlabs.core.format.ObjectId,
    note: String?,
    name: String?,
    failed: () -> Unit,
    ended: () -> Unit,
) = saveInfo(
    model, vault, id, note, name,
    later = { again ->
        platform.darwin.dispatch_after(
            platform.darwin.dispatch_time(platform.darwin.DISPATCH_TIME_NOW, 100L * platform.darwin.NSEC_PER_MSEC.toLong()),
            platform.darwin.dispatch_get_main_queue(),
        ) { again() }
    },
    addLockListener = host::addLockListener,
    failed = failed,
    ended = ended,
)
