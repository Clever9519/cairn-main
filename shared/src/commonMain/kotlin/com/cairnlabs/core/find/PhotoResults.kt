package com.cairnlabs.core.find

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.OpenAlbum

/** The chips under the search field on Photos ("Search in Photos"): what a search looks in. */
enum class SearchKind(val label: String, val only: String = "") {
    ALL("All"),
    TEXT("Text", "text"),
    THINGS("Things", "things"),
    PEOPLE("People", "people"),
    COLOURS("Colours", "colours"),
}

/** One run of results under one header; [key] is the same for the same kind of run. [person]: the run is this person's. */
class ResultRun(val key: String, val title: String, val items: List<ItemV2>, val person: OpenAlbum.Person? = null)

/**
 * [runs] in the order shown (none empty), and how many less likely photos wait behind the button. [all]: every group, also while
 * [runs] is the one whose "See all" is open.
 */
class PhotoResults(val runs: List<ResultRun>, val lessHidden: Int, val all: List<ResultRun> = runs)

/** What the Photos tab shows for a search: which chips, which photos in which run, and the words around them. */
object PhotoSearchResults {
    const val BEST = "Best matches"
    const val LESS = "Less likely"
    const val SEARCH_EVERYTHING = "Search everything"
    const val SCROLL = "Scroll through results"

    /** The chips for the kinds that are on; none when fewer than two can match. */
    fun chips(on: Set<SearchKind>): List<SearchKind> {
        val kinds = SearchKind.entries.filter { it != SearchKind.ALL && it in on }
        return if (kinds.size < 2) emptyList() else listOf(SearchKind.ALL) + kinds
    }

    /**
     * The runs for [terms] under [kind], out of [pool] (already in scope, filtered and in the grid's order). [words] is what
     * was typed, for the headers.
     */
    fun of(pool: List<ItemV2>, terms: List<String>, words: String, kind: SearchKind, showLess: Boolean): PhotoResults {
        val meaning = ItemSearch.meaning?.takeIf { it.terms == terms }
        val byId = pool.associateBy { it.id }
        val runs = ArrayList<ResultRun>()
        fun run(key: String, title: String, items: List<ItemV2>) {
            if (items.isNotEmpty()) runs += ResultRun(key, title, items)
        }
        val literal = when (kind) {
            SearchKind.ALL -> pool.filter { ItemSearch.worded(it, terms) }
            SearchKind.THINGS -> emptyList()
            else -> pool.filter { ItemSearch.foundIn(it, terms, kind) }
        }
        run("words", if (kind == SearchKind.COLOURS) colourTitle(words) else "With “$words” in them", literal)
        if (meaning == null || (kind != SearchKind.ALL && kind != SearchKind.THINGS) || meaning.best.isEmpty()) return PhotoResults(runs, 0)
        val shown = literal.mapTo(HashSet()) { it.id }
        val best = meaning.best.mapNotNull { id -> byId[id]?.takeIf { shown.add(id) } }
        val less = meaning.lessLikely.mapNotNull { id -> byId[id]?.takeIf { shown.add(id) } }
        run("best", BEST, best)
        if (showLess) run("less", LESS, less)
        return PhotoResults(runs, if (showLess) 0 else less.size)
    }

    /**
     * The new look's groups for [terms] (Owner 2026-12-27), empty ones left out: each of [people] who fits, then
     * [SearchGroup]'s photo groups in its order. A photo is in the first group it fits only. [only]: that group alone, by its
     * key; with [showLess] the less likely ones stand before the objects.
     */
    fun grouped(pool: List<ItemV2>, terms: List<String>, words: String, people: List<OpenAlbum.Person>, only: String?, showLess: Boolean): PhotoResults {
        val meaning = ItemSearch.meaning?.takeIf { it.terms == terms }
        val byId = pool.associateBy { it.id }
        val used = HashSet<ObjectId>()
        val runs = ArrayList<ResultRun>()
        fun take(items: List<ItemV2>): List<ItemV2> = items.filter { used.add(it.id) }
        fun run(key: String, title: String, items: List<ItemV2>, person: OpenAlbum.Person? = null) {
            if (items.isNotEmpty()) runs += ResultRun(key, title, items, person)
        }
        for (p in people) run(p.key, p.name, take(pool.filter { it.id in p.photos }), p)
        run(SearchGroup.TEXT.key, SearchGroup.TEXT.title, take(pool.filter { ItemSearch.foundIn(it, terms, SearchKind.TEXT) }))
        val coloured = take(pool.filter { ItemSearch.foundIn(it, terms, SearchKind.COLOURS) })
        val best = take(meaning?.best.orEmpty().mapNotNull { byId[it] })
        val named = take(pool.filter { ItemSearch.worded(it, terms) })
        // As before: without a best match the less likely ones are not offered.
        val less = if (best.isEmpty()) emptyList() else take(meaning?.lessLikely.orEmpty().mapNotNull { byId[it] })
        run(SearchGroup.OBJECTS.key, SearchGroup.OBJECTS.title, best)
        run(SearchGroup.COLOURS.key, colourTitle(words), coloured)
        run(SearchGroup.NAME.key, SearchGroup.NAME.title, named)
        val lessNow = showLess && only == SearchGroup.OBJECTS.key && less.isNotEmpty()
        val shown = if (only == null) runs else listOfNotNull(if (lessNow) ResultRun(LESS_KEY, LESS, less) else null) + runs.filter { it.key == only }
        return PhotoResults(shown, if (lessNow) 0 else less.size, runs)
    }

    /** The key of the run of less likely photos. */
    const val LESS_KEY = "less"

    private fun colourTitle(words: String) = "Photos with “$words”"

    /** Photos still to read for [kind]; [left] holds each feature that is on. For All, the largest number left. */
    fun unread(kind: SearchKind, left: Map<SearchKind, Int>): Int = if (kind == SearchKind.ALL) left.values.maxOrNull() ?: 0 else left[kind] ?: 0

    fun lessButton(n: Int) = "Show $n less likely"

    fun noneTitle(words: String) = "No photos with “$words” in them"

    fun noneBody(kind: SearchKind) = "You searched only ${kind.only}."

    fun soFar(n: Int) = if (n == 1) "1 photo so far" else "$n photos so far"

    fun notRead(n: Int) = if (n == 1) "1 photo not read yet" else "$n photos not read yet"
}
