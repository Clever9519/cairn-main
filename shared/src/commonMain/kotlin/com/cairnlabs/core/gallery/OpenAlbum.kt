package com.cairnlabs.core.gallery

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartCategory
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.smart.face.PersonShown

/*
 * Categories and people as albums (docs/SMART_SCREENS_SPEC.md, approved by Owner 2026-12-26). One idea of an open album
 * with three kinds, so the page, the viewer, the selection and Back are the album's. Nothing here is stored: it is worked
 * out again in every unlock, held in memory, and dropped at the lock.
 */

/** What the Photos grid is open on. It never changes: what is found later makes a new one with the same [key]. */
sealed class OpenAlbum {
    /** The same for as long as this one is open, and the key of its card in the Albums row. Holds no name. */
    abstract val key: String

    /** An album the owner made. Its name and photos are read from the vault. */
    class Own(val id: ObjectId) : OpenAlbum() {
        override val key: String = id.toHex()
    }

    /** Made by a Smart feature: its photos are [photos], as they were last worked out. */
    sealed class Smart : OpenAlbum() {
        abstract val name: String
        abstract val photos: Set<ObjectId>

        /** The `SmartShard.KIND_` whose results it is made of. */
        abstract val kind: Long
        internal abstract fun keyed(key: String): Smart

        /** Without [ids], for the time until the correction that takes them out has been worked out again. */
        internal abstract fun without(ids: Set<ObjectId>): Smart
    }

    class Category(
        override val name: String,
        override val photos: Set<ObjectId>,
        override val key: String = "",
        /** The one of [photos] the owner chose to show, for a card of the Albums row; an open page does not know it. */
        internal val thumb: ObjectId? = null,
    ) : Smart() {
        override val kind: Long get() = SmartShard.KIND_IMAGE_VECTORS
        override fun keyed(key: String) = Category(name, photos, key, thumb)
        override fun without(ids: Set<ObjectId>) = Category(name, photos - ids, key, thumb)
    }

    class Person(
        val shown: PersonShown,
        override val photos: Set<ObjectId> = shown.photos,
        override val key: String = "",
        /** Corrected by hand while open: when no one has the name any more, nobody else takes its place, so Undo finds it here. */
        internal val corrected: Boolean = false,
    ) : Smart() {
        override val name: String get() = shown.name ?: com.cairnlabs.core.ui.PeopleText.UNNAMED
        override val kind: Long get() = SmartShard.KIND_FACES
        override fun keyed(key: String) = Person(shown, photos, key, corrected)

        /**
         * As [person], whom a rename on their page has just made of them. So the page follows them by the new name, also
         * where they have no face to be found by, only photos and videos added by hand.
         */
        internal fun renamed(person: SmartPerson) = Person(shown.keptAs(person), photos, key, corrected)

        /** Someone opened without a name is still found by their faces: "Who is this?" has just named them. */
        override fun without(ids: Set<ObjectId>) = Person(shown, photos - ids, key, corrected = corrected || shown.name != null)
    }
}

/** One card of the Albums row: an own album, a person or a category. */
data class RowAlbum(
    val key: String,
    val name: String,
    val count: Int,
    val cover: ItemV2?,
    /** Made by a Smart feature, which the card says. */
    val smart: Boolean = false,
)

/**
 * The new look's two folders at the start of the Albums row (Owner 2026-12-27): up to [MOST] of the people, and one photo
 * for each of up to [MOST] categories. An empty list: that folder is not there.
 */
class RowFolders(val people: List<PersonShown> = emptyList(), val categories: List<ItemV2> = emptyList()) {
    val any: Boolean get() = people.isNotEmpty() || categories.isNotEmpty()

    companion object {
        const val MOST = 4
    }
}

/**
 * One photo for each of [categories], best first, and none twice while a category has another. What the owner chose for a
 * category ([chosen], in the same order; null: nothing) is always its own, while it is in it.
 */
internal fun <T : Any> differentCovers(categories: List<List<T>>, chosen: List<T?> = emptyList()): List<T?> {
    val own = categories.mapIndexed { i, photos -> chosen.getOrNull(i)?.takeIf { it in photos } }
    val used = own.filterNotNullTo(HashSet())
    return categories.mapIndexed { i, photos -> own[i] ?: (photos.firstOrNull { it !in used } ?: photos.firstOrNull())?.also { used += it } }
}

/** What the Smart features last found in the open area that shows as albums. One per open vault. Main thread. */
class SmartAlbums {
    /** Everyone in the photos, named or not. Null: not worked out yet. */
    private var people: List<PersonShown>? = null

    /** Each category with its photos, best first. Null: not worked out yet. */
    private var categories: List<Pair<String, List<ObjectId>>>? = null

    /** In place of names, so none ends up in a key a list may keep. */
    private val keys = HashMap<String, Int>()

    /** How often the results of a kind went away, by [SmartShard]'s kinds. */
    private val gone = HashMap<Long, Int>()

    fun foundPeople(shown: List<PersonShown>) {
        people = shown
    }

    fun foundCategories(found: List<Pair<SmartCategory, List<ObjectId>>>) {
        categories = found.map { (c, ids) -> c.name to ids }
    }

    /** The feature of [kind] went off or its results were deleted: what it found goes, and what is open of it closes ([goneCount]). */
    fun resultsGone(kind: Long) {
        when (kind) {
            SmartShard.KIND_IMAGE_VECTORS -> categories = null
            SmartShard.KIND_FACES -> people = null
            else -> return
        }
        gone[kind] = goneCount(kind) + 1
    }

    fun goneCount(kind: Long): Int = gone[kind] ?: 0

    /** The lock: names, faces and photos are let go of. */
    fun clear() {
        people = null
        categories = null
        keys.clear()
    }

    private fun keyOf(of: OpenAlbum.Smart): String = when (of) {
        is OpenAlbum.Category -> number("category", of.name.trim().lowercase())
        is OpenAlbum.Person -> of.shown.name?.let { number("person", it.trim().lowercase()) }
            ?: number("face", of.shown.cover?.let { "${it.itemId.toHex()}/${it.index}" }.orEmpty())
    }

    private fun number(kind: String, what: String) = "$kind:${keys.getOrPut("$kind/$what") { keys.size }}"

    internal fun keyed(of: OpenAlbum.Smart): OpenAlbum.Smart = of.keyed(keyOf(of))

    /**
     * The people, then the categories, that the Albums row shows: named people who are not hidden, in the People page's
     * order, and the categories of the owner's list, in its order; each with a photo among [live]. [kept] and [list] are the
     * vault's people and categories as they are now, null while the feature is off: whoever is no longer named, or a
     * category no longer there, is left out at once, before the rest is worked out again.
     */
    internal fun inRow(kept: List<SmartPerson>?, list: List<SmartCategory>?): List<OpenAlbum.Smart> {
        val names = kept.orEmpty().filter { !it.hidden && it.name.isNotBlank() }.mapTo(HashSet()) { it.name.trim().lowercase() }
        val named = people.orEmpty().filter { p -> !p.hidden && p.name?.trim()?.lowercase()?.let { it in names } == true }.map { OpenAlbum.Person(it) }
        return (named + filled(list)).map(::keyed).distinctBy { it.key }
    }

    /** The categories of the owner's [list], in its order, each with the photos found for it that were not taken out since. */
    private fun filled(list: List<SmartCategory>?): List<OpenAlbum.Category> {
        val found = categories.orEmpty().associate { (name, ids) -> name.trim().lowercase() to ids }
        return list.orEmpty().mapNotNull { c ->
            val out = c.removed.toHashSet()
            found[c.name.trim().lowercase()]?.filterTo(LinkedHashSet()) { it !in out }?.let { ids -> OpenAlbum.Category(c.name.trim(), ids, thumb = c.thumb?.takeIf { it in ids }) }
        }
    }

    /** Of [shown], those that [terms] name: a person with every word somewhere in the name, as the search finds them, and a category with a word that starts as they do. */
    internal fun fitting(shown: List<OpenAlbum.Smart>, terms: List<String>): List<OpenAlbum.Smart> {
        val typed = terms.joinToString(" ")
        if (typed.length < 2) return emptyList()
        return shown.filter { of ->
            val name = of.name.trim().lowercase()
            when (of) {
                is OpenAlbum.Person -> terms.all { it in name }
                is OpenAlbum.Category -> typed == name + "s" || name.startsWith(typed) || " $typed" in name
            }
        }
    }

    /** Which of the owner's [list] hold [photo] now: found or put in by hand, and not taken out. */
    internal fun categoriesOf(photo: ObjectId, list: List<SmartCategory>): List<String> {
        val found = categories.orEmpty().associate { (name, ids) -> name.trim().lowercase() to ids }
        return list.filter { c -> photo in c.added || (photo !in c.removed && photo in found[c.name.trim().lowercase()].orEmpty()) }.map { it.name }
    }

    /**
     * What the two folders show of [live]: people as their page has them, named or not and none who is hidden, and the
     * categories with a photo. [kept] and [list] as [inRow]'s: someone hidden since is left out at once.
     */
    internal fun folders(kept: List<SmartPerson>?, list: List<SmartCategory>?, live: Map<ObjectId, ItemV2>): RowFolders {
        val hidden = kept.orEmpty().filter { it.hidden }.flatMapTo(HashSet()) { it.anchors }
        // With the faces of photos that are here only, so that one just deleted never stays as someone's picture.
        val who = if (kept == null) emptyList() else people.orEmpty().filter { p -> !p.hidden && p.faces.none { it.anchor in hidden } }
            .map { p -> p.only { it in live } }.filter { it.photos.isNotEmpty() }
        val first = filled(list).filter { c -> c.photos.any { it in live } }.take(RowFolders.MOST)
        return RowFolders(who.take(RowFolders.MOST), differentCovers(first.map { c -> c.photos.mapNotNull(live::get) }, first.map { c -> c.thumb?.let(live::get) }).filterNotNull())
    }

    /** The person or category [open] is, as it was last worked out; itself when that says nothing of it, null when it is not there any more. */
    internal fun followed(open: OpenAlbum.Smart): OpenAlbum.Smart? = when (open) {
        is OpenAlbum.Category -> categories?.let { list ->
            list.firstOrNull { it.first.trim().equals(open.name.trim(), ignoreCase = true) }?.let { (name, ids) -> OpenAlbum.Category(name, LinkedHashSet(ids), open.key) }
        } ?: open.takeIf { categories == null }
        is OpenAlbum.Person -> people?.let { follow(open, it) } ?: open.takeIf { people == null }
    }

    /**
     * Who the open person is among [now]: the same one, else the one of that name, else (renamed, joined, or named only now)
     * the one with most of their faces. Someone hidden since closes. Nobody: the page stays, with no photos when they had a
     * name.
     */
    private fun follow(open: OpenAlbum.Person, now: List<PersonShown>): OpenAlbum.Person? {
        val was = open.shown
        val name = was.name
        val found = now.firstOrNull { it.person != null && it.person == was.person }
            ?: name?.let { n -> now.firstOrNull { it.name?.trim().equals(n.trim(), ignoreCase = true) } }
            ?: if (open.corrected) null else {
                val faces = was.faces.mapTo(HashSet()) { it.anchor }
                now.map { p -> p to p.faces.count { it.anchor in faces } }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
            }
        return when {
            found != null -> OpenAlbum.Person(found, key = open.key).takeIf { !found.hidden || was.hidden }
            name != null -> OpenAlbum.Person(was, emptySet(), open.key, open.corrected)
            else -> open
        }
    }
}

/** The card of [of]; null when none of its photos is among [live]. Its cover is what the owner chose, else a person's best face's photo, or a category's best photo. */
internal fun rowAlbum(of: OpenAlbum.Smart, live: Map<ObjectId, ItemV2>): RowAlbum? {
    val here = of.photos.mapNotNull { live[it] }
    if (here.isEmpty()) return null
    val cover = when (of) {
        is OpenAlbum.Person -> of.shown.only { it in live && it in of.photos }.picture?.itemId
        is OpenAlbum.Category -> of.thumb
    }?.let(live::get) ?: here.first()
    return RowAlbum(of.key, of.name, here.size, cover, smart = true)
}
