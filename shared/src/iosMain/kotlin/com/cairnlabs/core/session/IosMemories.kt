package com.cairnlabs.core.session

import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.GallerySort
import com.cairnlabs.core.memories.Memory
import com.cairnlabs.core.memories.MemoryKind
import com.cairnlabs.core.memories.MemoryPlayback
import com.cairnlabs.core.ui.ON_THIS_DAY
import com.cairnlabs.core.ui.memoryCardLabel
import com.cairnlabs.core.ui.memoryName
import com.cairnlabs.core.ui.showsMemories
import platform.UIKit.UIImage

/*
 * Memories on the shared `GalleryModel`: the row's cards, the full-screen player (`memories/MemoryPlayback`) and the
 * switch is `IosMemorySwitch`. The open memory and its decoded photos go with the lock.
 */

/** One card of the row. [onThisDay] is "On this day", or empty for a year's recap. */
class IosMemoryCard internal constructor(
    val key: String,
    val onThisDay: String,
    val year: String,
    /** What VoiceOver says. */
    val label: String,
    val coverKey: String,
)

class IosMemories internal constructor(
    private val host: IosAppHost,
    private val vault: UnlockedVaultV2,
    private val model: GalleryModel<UIImage>,
    /** The Photos tab's own watch, for its viewer over a memory's video: Share, timers and notes are the tab's. */
    private val tabWatched: () -> Any?,
) {
    private var closed = false
    private var player: IosMemoryPlayer? = null
    private val live: Boolean get() = !closed && !vault.isLocked

    fun watched(): Any? {
        model.memories
        model.openMemory
        return null
    }

    private fun keyOf(memory: Memory): String = "${memory.kind}-${memory.year}"

    val cards: List<IosMemoryCard>
        get() = if (!live) emptyList() else model.memories.map {
            IosMemoryCard(
                key = keyOf(it),
                onThisDay = if (it.kind == MemoryKind.ON_THIS_DAY) ON_THIS_DAY else "",
                year = it.year.toString(),
                label = memoryCardLabel(it),
                coverKey = it.highlights.first().id.toHex(),
            )
        }

    /** The row is there: the whole of Photos in an order by date, with nothing looked for or chosen. */
    fun shows(searching: Boolean, selecting: Boolean): Boolean = live && showsMemories(
        model.memories,
        inAlbum = model.open != null,
        searching = searching || model.searchTerms.isNotEmpty(),
        filtered = model.filter.active,
        selecting = selecting,
        bySize = model.sort == GallerySort.LARGEST,
    )

    fun cover(key: String, onReady: (UIImage?) -> Unit): IosCancel =
        lease(model, if (live) model.memories.firstOrNull { keyOf(it) == key }?.highlights?.first()?.id else null, onReady)

    /** The player on the card [key]; null if it is gone. Swift closes it. */
    fun open(key: String): IosMemoryPlayer? {
        if (!live) return null
        val memory = model.memories.firstOrNull { keyOf(it) == key } ?: return null
        closePlayer()
        model.openMemory(memory)
        val items = { model.openMemory?.highlights.orEmpty() }
        val viewer = IosViewer(items, model, host.newSwiftViewer(vault, items, 0), ::watched, letGo = host.holdTimers(vault)) { host.newSwiftVideo(vault, it) }
        return IosMemoryPlayer(model, viewer, host.screenHolder()) { at ->
            IosViewer(items, model, host.newSwiftViewer(vault, items, at), tabWatched, letGo = host.holdTimers(vault)) { host.newSwiftVideo(vault, it) }
        }.also { player = it }
    }

    /** At a lock, and before another memory: the player's photos are let go of. */
    internal fun closePlayer() {
        player?.close()
        player = null
    }

    fun close() {
        if (closed) return
        closePlayer()
        closed = true
    }
}

/** One memory, full screen: a highlight at a time for 4 s each. */
class IosMemoryPlayer internal constructor(
    private val model: GalleryModel<UIImage>,
    /** Decodes the highlights, and plays a video's bytes. */
    val viewer: IosViewer,
    private val screenOn: (Boolean) -> Unit,
    private val newViewer: (Int) -> IosViewer,
) {
    private val playback = MemoryPlayback()
    private var closed = false

    private val items get() = model.openMemory?.highlights.orEmpty()

    /** 0 once every highlight has gone (deleted, a timer) or the player is closed: Swift closes the screen. */
    val count: Int get() = if (closed) 0 else items.size

    val index: Int get() = playback.index.coerceIn(0, (count - 1).coerceAtLeast(0))

    val currentKey: String? get() = if (closed) null else items.getOrNull(index)?.id?.toHex()

    /** A viewer of its own over the memory, at the highlight on screen, for its video. Swift closes it. */
    fun openVideo(): IosViewer? = if (count == 0) null else videos.give(newViewer(index))

    private val videos = LastGiven(IosViewer::close)

    /** What VoiceOver says of the highlight on screen. */
    val spoken: String
        get() {
            val item = items.getOrNull(index)
            return if (closed || item == null) "" else memorySentence(item.mediaType == ItemV2.MEDIA_VIDEO, index, count, title)
        }

    /** "On this day, 2025" or "2025". */
    val title: String get() = if (closed) "" else model.openMemory?.let(::memoryName).orEmpty()

    var paused: Boolean
        get() = playback.paused
        set(value) {
            playback.paused = value
        }

    /** How full highlight [n]'s mark is, 0 to 1. */
    fun mark(n: Int): Float = playback.mark(n)

    private var awake = false

    /** The screen stays on while it plays, as in the slideshow; the idle lock still counts from the last touch. */
    fun keepAwake(on: Boolean) {
        val now = on && !closed
        if (now == awake) return
        awake = now
        screenOn(now)
    }

    fun watched(): Any? {
        model.openMemory
        playback.index
        playback.progress
        playback.paused
        viewer.watched()
        return null
    }

    /** [ms] of time on screen with nothing holding it. True when the player is over. */
    fun run(ms: Int): Boolean {
        if (count == 0) return true
        playback.keepWithin(count)
        val before = playback.index
        val over = playback.run(ms.toLong(), count)
        if (playback.index != before) viewer.show(playback.index)
        return over
    }

    /** True: that was the last one. */
    fun next(): Boolean {
        if (count == 0) return true
        playback.keepWithin(count)
        val over = playback.next(count)
        viewer.show(playback.index)
        return over
    }

    fun back() {
        if (count == 0) return
        playback.keepWithin(count)
        playback.back()
        viewer.show(playback.index)
    }

    fun close() {
        if (closed) return
        keepAwake(false)
        closed = true
        videos.close()
        viewer.close()
        model.closeMemory()
    }
}
