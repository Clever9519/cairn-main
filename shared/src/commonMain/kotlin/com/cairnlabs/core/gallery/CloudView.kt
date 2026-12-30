package com.cairnlabs.core.gallery

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import com.cairnlabs.core.backup.auto.Places
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2

/** What the lists of Photos, Files and Audio show (docs/PLAN_CLOUD_3.md): what is on this phone, what is only in the backup, or both. */
enum class Shelf { PHONE, CLOUD, ALL }

/** The order of [Shelf.CLOUD], its own. [LARGEST] goes by the file that would come down. */
enum class CloudSort { NEWEST, LARGEST }

/** Why a list shows nothing. No wording. The pages "everything is in albums" and "in folders" go before it, as ever. */
enum class ShelfEmpty {
    /** There is nothing here at all, wherever it might be. */
    NOTHING,

    /** Nothing of this place is on the phone, but [ShelfPage.more] of it are in the cloud. */
    ONLY_IN_CLOUD,

    /** Nothing on the phone matches the filter or the search, but [ShelfPage.more] in the cloud do. */
    NO_MATCH_HERE,

    /** Nothing matches the filter or the search. */
    NO_MATCH,

    /** [Shelf.CLOUD] is chosen, and nothing of this place is there. */
    NOTHING_IN_CLOUD,
}

/**
 * What one tab has to say about the three choices, as values.
 *
 * @property bar the three choices are shown.
 * @property cloudItems how many items [Shelf.CLOUD] shows with the album or folder, the filter and the search of now, and [cloudBytes] how much would come down.
 * @property more on [Shelf.PHONE], how many more are in the cloud: exactly what [Shelf.CLOUD] then shows. 0 on the others.
 * @property empty null while the list shows something, and while it is not known yet.
 */
data class ShelfPage(val bar: Boolean = false, val cloudItems: Int = 0, val cloudBytes: Long = 0, val more: Int = 0, val empty: ShelfEmpty? = null)

/**
 * docs/PLAN_CLOUD_3.md, job 2: the choice between "On this phone", "Cloud" and "All", **one for Photos, Files and Audio**, so that a search goes on in the same place on
 * the next tab. Memory only, never in the index or a setting: it is part of [GalleryView], which is made again at every lock, so each unlock starts with
 * [Shelf.PHONE], but for the one after a restore with a choice ([startWithAll]).
 *
 * Without [places] (the switch is off, a decoy, another area) every list is as it was before there was a cloud. Main thread.
 */
class CloudView {
    var shelf by mutableStateOf(Shelf.PHONE)
        private set
    var sort by mutableStateOf(CloudSort.NEWEST)
        private set
    var places by mutableStateOf<Places?>(null, referentialEqualityPolicy())
        private set

    /** [startWithAll] was asked for, and where the items are is not known yet. */
    private var startAll by mutableStateOf(false)

    private val lists = ArrayList<(shelfChanged: Boolean) -> Unit>()

    /** The three choices are there: a backup is on, and something is only in it. */
    val barShown: Boolean get() = places?.let { it.known && it.backupOn && it.any } == true

    /**
     * What the lists go by. **Without the bar they show everything**: with the backup off, what is only there stays in its place, with its mark, and does not vanish. While
     * it is not known yet, what is listed is left out, so that nothing comes and goes again.
     */
    val showing: Shelf
        get() = when {
            places == null -> Shelf.ALL
            places?.known == false -> if (startAll) Shelf.ALL else Shelf.PHONE
            barShown -> shelf
            else -> Shelf.ALL
        }

    fun isInCloud(id: ObjectId): Boolean = places?.cloud?.containsKey(id) == true

    /** What would come down for [id]; 0 for one that is not in the cloud. */
    fun bytesOf(id: ObjectId): Long = places?.cloud?.get(id)?.bytes ?: 0L

    /** Those of [items] that [showing] shows, in their order. */
    fun shown(items: List<ItemV2>): List<ItemV2> = when (showing) {
        Shelf.ALL -> items
        Shelf.PHONE -> items.filter { !isInCloud(it.id) }
        Shelf.CLOUD -> items.filter { isInCloud(it.id) }
    }

    /** Those of [items] that are in the cloud; none while there is no bar, since nothing is said of it then. */
    fun inCloud(items: List<ItemV2>): List<ItemV2> = if (barShown) items.filter { isInCloud(it.id) } else emptyList()

    /** [newestFirst] in the order of [Shelf.CLOUD]. Equal sizes stay newest first. */
    fun ordered(newestFirst: List<ItemV2>): List<ItemV2> = if (sort == CloudSort.LARGEST) newestFirst.sortedByDescending { bytesOf(it.id) } else newestFirst

    /** Only while the bar is shown. */
    fun choose(shelf: Shelf) {
        if (!barShown) return
        startAll = false
        if (this.shelf == shelf) return
        this.shelf = shelf
        lists.toList().forEach { it(true) }
    }

    /**
     * After a restore that left files in the cloud: this unlock starts with [Shelf.ALL], since the phone's own shelf would be empty and the vault look lost
     * (docs/PLAN_CLOUD_3.md, 3.13). Once: a lock ends it ([locked], and a new [GalleryView]), and nothing of it is saved. Until it is known where the items are,
     * all of them show.
     */
    fun startWithAll() {
        startAll = true
        if (places?.known == true) begin()
    }

    /** Whether [Shelf.ALL] was chosen just now. Nothing in the cloud: there is nothing to start with. A backup that does not say it is on yet: later. */
    private fun begin(): Boolean {
        if (!startAll || places?.known != true) return false
        if (places?.any != true) startAll = false
        if (!barShown) return false
        startAll = false
        shelf = Shelf.ALL
        return true
    }

    fun choose(sort: CloudSort) {
        if (this.sort == sort) return
        this.sort = sort
        lists.toList().forEach { it(false) }
    }

    /** Where the items are now ([com.cairnlabs.core.backup.auto.Whereabouts]). Once the last one of the cloud is back, or the backup is off, the choice is "On this phone" again. */
    fun tell(next: Places?) {
        if (next === places) return
        places = next
        val back = !barShown && shelf != Shelf.PHONE
        if (back) shelf = Shelf.PHONE
        val began = begin()
        lists.toList().forEach { it(back || began) }
    }

    /** [list] hears of every change; the choice of what is selected goes with the shelf. The answer ends it. */
    fun follow(list: (shelfChanged: Boolean) -> Unit): () -> Unit {
        lists += list
        return { lists -= list }
    }

    /** Inside the lock. The lists are not asked to read a vault that is closing. */
    fun locked() {
        shelf = Shelf.PHONE
        sort = CloudSort.NEWEST
        startAll = false
        places = null
    }

    /**
     * [shown]: how many the list shows. Of its album or folder, before the filter and the search: [onShelf] what [showing] has, [anywhere] all. [cloud]: what
     * [Shelf.CLOUD] shows, and [inCloudBefore] what it had before the filter and the search.
     */
    internal fun page(shown: Int, onShelf: Int, anywhere: Int, inCloudBefore: Int, cloud: List<ItemV2>): ShelfPage {
        val bar = barShown
        val more = if (bar && shelf == Shelf.PHONE) cloud.size else 0
        val empty = when {
            shown > 0 || places?.known == false -> null
            bar && shelf == Shelf.CLOUD -> if (inCloudBefore == 0) ShelfEmpty.NOTHING_IN_CLOUD else ShelfEmpty.NO_MATCH
            more > 0 -> if (onShelf == 0) ShelfEmpty.ONLY_IN_CLOUD else ShelfEmpty.NO_MATCH_HERE
            else -> if (anywhere == 0) ShelfEmpty.NOTHING else ShelfEmpty.NO_MATCH
        }
        return ShelfPage(bar, cloud.size, cloud.sumOf { bytesOf(it.id) }, more, empty)
    }
}
