package com.cairnlabs.core.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.ObjectId

/** What loading one photo for the viewer gave. */
sealed interface PhotoResult<out I> {
    /** Decoded; the lease pins it until the viewer lets it go, and a lock wipes it at once. */
    class Shown<I>(val lease: ThumbnailLease<I>) : PhotoResult<I>

    /** Larger than the viewer opens (decision 2): the thumbnail stands in. */
    data object TooLarge : PhotoResult<Nothing>

    /** Would not decrypt or decode. */
    data object Failed : PhotoResult<Nothing>

    /** Its file is only in the backup ([ViewerModel.away]). */
    data object Away : PhotoResult<Nothing>
}

/** Decrypts and decodes one photo for the viewer. Worker thread. */
fun interface PhotoSource<I> {
    fun load(item: ItemV2): PhotoResult<I>
}

/** One page's state, for the screen. */
sealed interface PageState<out I> {
    data object Loading : PageState<Nothing>
    class Shown<I>(val image: I) : PageState<I>
    data object TooLarge : PageState<Nothing>
    data object Failed : PageState<Nothing>

    /** Only in the backup: the thumbnail stands in, and the page's bar says the rest. [ViewerModel.again] once the file is here. */
    data object Away : PageState<Nothing>

    /** Not decoded here: the screen gives video pages a [VideoModel] (P6.4). */
    data object Video : PageState<Nothing>
}

/**
 * The photo viewer's state (P6.3), apart from the composables so the JVM tests
 * reach it. Public calls on the main thread; decoding through [worker],
 * results through [main].
 *
 * - **The item on screen and one on each side are decoded and leased**
 *   (decision 3), so a swipe shows the next photo at once; anything further
 *   away is let go, which wipes it. A lock wipes all of them at once, leased
 *   or not.
 * - **[items] is the gallery's list**, read each time, so a delete or an
 *   import shows up here too.
 */
class ViewerModel<I>(
    private val items: () -> List<ItemV2>,
    startIndex: Int,
    private val photos: PhotoSource<I>,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** Runs once at [dispose]: closes the photo cache. */
    private val onDispose: () -> Unit = {},
) {
    var index by mutableIntStateOf(startIndex.coerceIn(0, (items().size - 1).coerceAtLeast(0)))
        private set

    private val pages = mutableStateMapOf<ObjectId, PageState<I>>()
    private val leases = HashMap<ObjectId, ThumbnailLease<I>>()

    /** Ids being decoded now, so a page is not loaded twice. */
    private val loading = HashSet<ObjectId>()

    /** Those that [again] was asked for while they were being decoded: the answer on its way may be from before. */
    private val afterThis = HashSet<ObjectId>()

    /** Whether an item that would not load is only in the backup. Worker thread. Never, unless the app says otherwise. */
    @kotlin.concurrent.Volatile
    var away: (ItemV2) -> Boolean = { false }
    private var disposed = false

    val current: ItemV2? get() = items().getOrNull(index)

    fun state(item: ItemV2): PageState<I> =
        if (item.mediaType == ItemV2.MEDIA_VIDEO) PageState.Video else pages[item.id] ?: PageState.Loading

    /** The pager settled on [newIndex], or the list changed: load the window around it and let go of the rest. */
    fun show(newIndex: Int) {
        if (disposed) return
        val list = items()
        if (list.isEmpty()) {
            index = 0
            releaseAllBut(emptySet())
            return
        }
        index = newIndex.coerceIn(0, list.size - 1)
        val window = (index - 1..index + 1).mapNotNull { list.getOrNull(it) }.filter { it.mediaType != ItemV2.MEDIA_VIDEO }
        releaseAllBut(window.mapTo(HashSet()) { it.id })
        // The page on screen first, then its neighbours.
        for (item in window.sortedBy { if (it.id == list[index].id) 0 else 1 }) {
            if (item.id in pages || item.id in loading) continue
            load(item)
        }
    }

    private fun load(item: ItemV2) {
        loading += item.id
        worker {
            val result = runCatching { photos.load(item) }.getOrDefault(PhotoResult.Failed)
            val said = if (result is PhotoResult.Failed && runCatching { away(item) }.getOrDefault(false)) PhotoResult.Away else result
            main { arrived(item.id, said) }
        }
    }

    /** The file of [id] is here now: its page is read again, unless it shows already. What it shows stays until then. */
    fun again(id: ObjectId) {
        if (disposed || pages[id] is PageState.Shown) return
        if (id in loading) { afterThis += id; return }
        if (id !in windowIds()) return
        items().firstOrNull { it.id == id }?.takeIf { it.mediaType != ItemV2.MEDIA_VIDEO }?.let(::load)
    }

    private fun arrived(id: ObjectId, result: PhotoResult<I>) {
        loading -= id
        if (afterThis.remove(id) && result !is PhotoResult.Shown) return again(id)
        val wanted = !disposed && windowIds().contains(id)
        if (!wanted) {
            (result as? PhotoResult.Shown)?.lease?.close()
            return
        }
        pages[id] = when (result) {
            is PhotoResult.Shown -> {
                leases.put(id, result.lease)?.close()
                PageState.Shown(result.lease.value)
            }
            PhotoResult.TooLarge -> PageState.TooLarge
            PhotoResult.Failed -> PageState.Failed
            PhotoResult.Away -> PageState.Away
        }
    }

    private fun windowIds(): Set<ObjectId> {
        val list = items()
        return (index - 1..index + 1).mapNotNull { list.getOrNull(it)?.id }.toSet()
    }

    private fun releaseAllBut(keep: Set<ObjectId>) {
        for (id in pages.keys.toList()) if (id !in keep) pages.remove(id)
        for (id in leases.keys.toList()) if (id !in keep) leases.remove(id)?.close()
    }

    /** The viewer closed: let go of every photo, which wipes them. */
    fun dispose() {
        if (disposed) return
        disposed = true
        releaseAllBut(emptySet())
        onDispose()
    }
}
