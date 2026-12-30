package com.cairnlabs.core.smart.photo

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.SmartCategory

/**
 * Search by what is in photos, and the Categories album, over [vectors] (§27.2.3). The words typed and a category's
 * phrasings are encoded by [models] with [tokenizer] on this phone, on a worker thread; the background descriptions once
 * for the process. Nothing here is stored. Any thread; one encoding at a time.
 */
class MeaningSearch(
    private val models: () -> ClipModels?,
    private val tokenizer: () -> ClipTokenizer?,
    val vectors: PhotoVectors,
) {
    private val guard = UseGuard()
    private var background: List<FloatArray>? = null
    private val phrases = HashMap<String, FloatArray>()

    private fun encode(texts: List<String>): List<FloatArray>? {
        val t = tokenizer() ?: return null
        val m = models() ?: return null
        val missing = guard.exclusive { texts.filter { it !in phrases } }
        if (missing.isNotEmpty()) {
            val out = m.text(missing.map(t::encode))
            guard.exclusive {
                if (phrases.size > 256) forget(keep = texts)
                missing.zip(out).forEach { (k, v) -> phrases[k] = v }
            }
        }
        return guard.exclusive { texts.map { phrases.getValue(it) } }
    }

    private fun background(): List<FloatArray>? =
        guard.exclusive { background } ?: encode(Meaning.BACKGROUND)?.also { b -> guard.exclusive { background = b } }

    /** Forgets every typed search and category phrasing with its vector (at the lock). Any thread. */
    fun wipe() = guard.exclusive { forget() }

    /** Wipes every vector but [keep]'s and the background's. Under [guard]. */
    private fun forget(keep: List<String> = emptyList()) {
        // The fixed background descriptions stay: they are the same for everyone and cost a model run to make again.
        val stay = Meaning.BACKGROUND.toSet() + keep
        val kept = background.orEmpty()
        for ((k, v) in phrases) if (k !in stay && kept.none { it === v }) v.fill(0f)
        phrases.keys.retainAll(stay)
    }

    /**
     * The photos [words] describe, the best matches and the less likely ones; null when photo search cannot run (no model).
     * When they are the name of one of [categories], what the owner corrected in that one holds here too ([CategoryPhotos]).
     */
    fun search(words: String, categories: List<SmartCategory> = emptyList(), isShown: (ObjectId) -> Boolean = { true }): MeaningMatches? {
        val clean = words.trim().lowercase()
        if (clean.isEmpty()) return MeaningMatches.NONE
        val found = described(clean, isShown) ?: return null
        val named = categories.firstOrNull { it.name.trim().equals(clean, ignoreCase = true) } ?: return found
        return CategoryPhotos.corrected(named, found, isShown)
    }

    private fun described(clean: String, isShown: (ObjectId) -> Boolean): MeaningMatches? {
        if (vectors.isEmpty) return MeaningMatches.NONE
        val scored = scores(clean, isShown) ?: return null
        val people = Meaning.isPeople(clean)
        return Meaning.split(
            scored,
            if (people) Meaning.PEOPLE_BEST else Meaning.BEST,
            if (people) Meaning.PEOPLE_LESS_LIKELY else Meaning.LESS_LIKELY,
        )
    }

    /**
     * Every shown photo with its score for [clean] (trimmed, lower case); null when photo search cannot run. A photo
     * deleted since [vectors] was loaded is left out here, before the best score sets the others' floor.
     */
    private fun scores(clean: String, isShown: (ObjectId) -> Boolean): List<Pair<ObjectId, Float>>? {
        val bg = background() ?: return null
        val q = encode(listOf(Meaning.prompt(clean)))?.single() ?: return null
        val direction = Meaning.direction(q, bg)
        return try {
            vectors.scores(direction).filter { isShown(it.first) }
        } finally {
            direction.fill(0f)
        }
    }

    /**
     * Each of [categories] with its photos, best first; null when photo search cannot run. A photo belongs when it matches
     * any one of the category's phrasings (a dog or a cat is a pet), and only good matches count ([Meaning.CATEGORY]). What
     * the owner corrected comes on top ([CategoryPhotos]); [isShown]: whether a photo may be shown now (§27.3).
     * [keepGoing] is asked before each category; once it says no the answer is null, never a part of the list. What was
     * encoded until then stays, so the next run goes on from there.
     */
    fun categories(
        categories: List<SmartCategory>,
        keepGoing: () -> Boolean = { true },
        isShown: (ObjectId) -> Boolean = { true },
    ): List<Pair<SmartCategory, List<ObjectId>>>? {
        if (!keepGoing()) return null
        background() ?: return null
        return categories.map { c ->
            if (!keepGoing()) return null
            val clean = c.phrasings.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            encode(clean.map(Meaning::prompt)) ?: return null // all phrasings in one model run
            val found = HashMap<ObjectId, Float>()
            for (p in clean) {
                val scored = scores(p, isShown) ?: return null
                val cut = if (Meaning.isPeople(p)) Meaning.PEOPLE_BEST else Meaning.CATEGORY
                for ((id, score) in Meaning.split(scored, cut, null).best) found[id] = maxOf(score, found[id] ?: score)
            }
            c to CategoryPhotos.of(c, found.entries.sortedByDescending { it.value }.map { it.key }, isShown)
        }
    }
}

/** The owner's corrections over what the app finds (§27.8; Owner 2026-12-26): a photo put in is there, one taken out never. */
object CategoryPhotos {
    /** [category]'s photos: those the owner put in, newest first, then [found] in its order without those taken out. */
    fun of(category: SmartCategory, found: List<ObjectId>, isShown: (ObjectId) -> Boolean = { true }): List<ObjectId> {
        if (category.added.isEmpty() && category.removed.isEmpty()) return found
        return (category.added.filter(isShown) + found.filterNot(category.removed.toHashSet()::contains)).distinct()
    }

    /** [found], for a search by [category]'s own name, with its corrections. Those put in count as perfect matches. */
    fun corrected(category: SmartCategory, found: MeaningMatches, isShown: (ObjectId) -> Boolean = { true }): MeaningMatches {
        if (category.added.isEmpty() && category.removed.isEmpty()) return found
        val added = category.added.filter(isShown)
        val apart = (added + category.removed).toHashSet()
        val best = added.map { it to 1f } + found.best.filter { it.first !in apart }
        return MeaningMatches(best, if (best.isEmpty()) emptyList() else found.lessLikely.filter { it.first !in apart })
    }
}

/**
 * The result of a search by meaning, for [com.cairnlabs.core.find.ItemSearch] and the search screen: the [terms] it was for,
 * and the photos found, never kept anywhere.
 *
 * - [best]: the photos to show as "Best matches", best first. Empty: nothing was good enough, so show nothing found by
 *   what is in photos ([lessLikely] is then empty too).
 * - [lessLikely]: weaker ones, best first, for after "Show 9 less likely" (its size is the number). None is in [best], and
 *   none may be shown or counted before the owner asks.
 * - [ids]: the photos of [best] as a set, which is what a search matches today.
 *
 * A category opened from the album has its photos in [best]. A search in notes' text also uses this class; its order says nothing.
 */
class MeaningHits(val terms: List<String>, best: Collection<ObjectId>, val lessLikely: List<ObjectId> = emptyList()) {
    val best: List<ObjectId> = best.toList()
    val ids: Set<ObjectId> = this.best.toSet()
}
