package com.cairnlabs.core.find

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.ui.VaultTab

/**
 * Search over notes and names (P16.3, decisions 5 and 6). Case-insensitive,
 * every word typed must appear somewhere, accents are not folded. It reads
 * what the manifest holds: the note, a file's or recording's name, a
 * note item's title and its short preview, and, since text search
 * (private gallery 2b), the words read from pictures ([pictureWords]).
 */
object ItemSearch {
    private val spaces = Regex("\\s+")

    /**
     * Words read from the open area's pictures (private gallery text search), set while an area is open and the text model
     * has read something, null otherwise. A search word may match them as well as the note and name.
     */
    @kotlin.concurrent.Volatile
    var pictureWords: com.cairnlabs.core.smart.text.PictureWords? = null

    /**
     * Words other models found in items, searched the same way, for any tab (Owner 2026-12-24: one search over every
     * section): the colours in photos, what was said in recordings (speech to text, §27.2.4), and the names of the people
     * in photos (faces, §27.9).
     */
    @kotlin.concurrent.Volatile
    var otherWords: List<FoundWords> = emptyList()

    /**
     * Photos found by what is in them for the current search (photo search, §27.2.3), set by the host once the words are
     * encoded; a photo among its best matches matches whatever its words and name say, a less likely one does not. Null:
     * none, or not for these terms. Setting it takes the place of any answer still to come ([askMeaning]).
     */
    var meaning: com.cairnlabs.core.smart.photo.MeaningHits?
        get() = meaningFound
        set(value) {
            forgetAsked()
            meaningFound = value
        }

    @kotlin.concurrent.Volatile
    private var meaningFound: com.cairnlabs.core.smart.photo.MeaningHits? = null

    /** The latest search by what is in photos; raised on the main thread (and by the lock). */
    @kotlin.concurrent.Volatile
    private var meaningAsked = 0L

    /** A search by what is in photos begins; the number is for [answerMeaning]. An older one no longer counts. Main thread. */
    fun askMeaning(): Long = ++meaningAsked

    /** The words are no longer searched: the answer still to come is not used. Main thread. */
    fun forgetAsked() {
        meaningAsked++
    }

    /** Whether the answer to [asked] would still be used. Any thread. */
    fun isWanted(asked: Long): Boolean = asked == meaningAsked

    /** [hits] is what search [asked] found; false, and nothing changes, when something took its place meanwhile. Main thread. */
    fun answerMeaning(asked: Long, hits: com.cairnlabs.core.smart.photo.MeaningHits?): Boolean {
        if (!isWanted(asked)) return false
        meaningFound = hits
        return true
    }

    /** Notes whose whole text holds the current search ([NoteTextSearch]), set by the host; null: none, or not for these terms. */
    @kotlin.concurrent.Volatile
    var noteText: com.cairnlabs.core.smart.photo.MeaningHits? = null

    /** Lower-cased words of [query]; empty when it is blank. */
    fun terms(query: String): List<String> =
        query.lowercase().split(spaces).filter { it.isNotEmpty() }

    /**
     * True if every term is in [item]'s note, name, title or preview, or in
     * [label] (a name shown on screen but not stored, such as a recording's
     * automatic name). No terms: true.
     */
    fun matches(item: ItemV2, terms: List<String>, label: String = ""): Boolean {
        if (terms.isEmpty()) return true
        meaning?.let { m -> if (m.terms == terms && item.id in m.ids) return true }
        return worded(item, terms, label)
    }

    /** As [matches], by the words alone: what is in a photo ([meaning]) does not count. */
    fun worded(item: ItemV2, terms: List<String>, label: String = ""): Boolean {
        if (terms.isEmpty()) return true
        noteText?.let { m -> if (m.terms == terms && item.id in m.ids) return true }
        // Joined by a new line, so a word cannot match across two fields.
        val haystack = listOf(item.caption, item.originalName, item.title, item.preview, label).joinToString("\n").lowercase()
        val sources = (listOfNotNull(pictureWords) + otherWords).filter { !it.isEmpty }
        return terms.all { term -> term in haystack || has(sources, item, term) }
    }

    /** True if every term is found by the one source [kind] stands for (words in photos, people's names, colour words). */
    fun foundIn(item: ItemV2, terms: List<String>, kind: SearchKind): Boolean {
        val sources: List<FoundWords> = when (kind) {
            SearchKind.TEXT -> listOfNotNull(pictureWords)
            SearchKind.PEOPLE -> otherWords.filterIsInstance<PeopleFoundWords>()
            SearchKind.COLOURS -> otherWords.filterIsInstance<ColourFoundWords>()
            SearchKind.ALL, SearchKind.THINGS -> emptyList()
        }.filter { !it.isEmpty }
        return terms.isNotEmpty() && terms.all { has(sources, item, it) }
    }

    private fun has(sources: List<FoundWords>, item: ItemV2, term: String): Boolean =
        sources.isNotEmpty() && com.cairnlabs.core.smart.text.TextFold.fold(term.encodeToByteArray()).let { w -> sources.any { it.has(item.id, w) } }

    /** How many of [items] match in each tab, by the tabs' own scopes: photos and videos, audio, files, notes. */
    fun counts(items: List<ItemV2>, terms: List<String>, audioLabel: (ItemV2) -> String): Map<VaultTab, Int> =
        countsByPlace(items, terms, audioLabel) { false }.mapValues { it.value.all }

    /**
     * [counts], with how many of them are on this phone and how many only in the backup (docs/PLAN_CLOUD_3.md, rule 8), in one pass over [items]. [inCloud] is
     * [com.cairnlabs.core.gallery.CloudView.isInCloud]: from memory, so a search asks neither the disk nor Drive.
     */
    fun countsByPlace(items: List<ItemV2>, terms: List<String>, audioLabel: (ItemV2) -> String, inCloud: (ObjectId) -> Boolean): Map<VaultTab, Found> {
        // The Vault tab holds no items (P21.3), so it has no count.
        val counts = VaultTab.entries.filter { it != VaultTab.VAULT }.associateWithTo(LinkedHashMap()) { Found(0, 0) }
        for (item in items) {
            val tab = when (item.mediaType) {
                ItemV2.MEDIA_PHOTO, ItemV2.MEDIA_VIDEO -> VaultTab.PHOTOS
                ItemV2.MEDIA_AUDIO -> VaultTab.AUDIO
                ItemV2.MEDIA_FILE -> VaultTab.FILES
                ItemV2.MEDIA_NOTE -> VaultTab.NOTES
                else -> continue
            }
            val label = if (tab == VaultTab.AUDIO) audioLabel(item) else ""
            if (!matches(item, terms, label)) continue
            val now = counts.getValue(tab)
            counts[tab] = if (inCloud(item.id)) now.copy(inCloud = now.inCloud + 1) else now.copy(here = now.here + 1)
        }
        return counts
    }
}

/** What a search found on one tab: [here] on this phone, [inCloud] only in the backup. */
data class Found(val here: Int, val inCloud: Int) {
    val all: Int get() = here + inCloud
}

/** The search text, one per open vault, shared by the four tabs (decision 5). Main thread. */
class VaultSearch {
    private var typed by mutableStateOf("")

    /** Other words show every group again. */
    var query: String
        get() = typed
        set(value) {
            if (value == typed) return
            typed = value
            // Its photos were on the grid; the page of every group has a field of its own, which goes on with the typing.
            if (SearchGroup.ofPhotos(all)) goesOn = true
            all = null
        }

    /** The new look: the group whose "See all" is open, by its key ([SearchGroup.key]); null: every group. */
    var all by mutableStateOf<String?>(null)

    /** The new look: the tab the search was opened on. A result can lead to another, and leaving the search comes back here. */
    private var from: VaultTab? = null

    /** The search field is open (on whichever tab). Stays open across tabs; closing clears the text. */
    var open by mutableStateOf(false)
        private set

    val terms: List<String> get() = ItemSearch.terms(query)
    val active: Boolean get() = terms.isNotEmpty()

    private var fresh = false
    private var goesOn = false

    /** The words that notes have been searched through for, whatever was found ([ItemSearch.noteText]). */
    var notesAnswered by mutableStateOf<List<String>?>(null)

    /** The new look: told as the search opens and after it closed ([com.cairnlabs.core.gallery.GalleryModel.grouped]). */
    internal var onOpen: () -> Unit = {}
    internal var onClosed: () -> Unit = {}

    fun openSearch() {
        if (!open) onOpen()
        open = true
        fresh = true
    }

    /** A result on another tab is about to open from [tab]. The first one says where the search was opened. */
    fun goingFrom(tab: VaultTab) {
        if (open && from == null) from = tab
    }

    /** Shows a tab, for [leave]. The app's. */
    var backTo: (VaultTab) -> Unit = {}

    /** Back, or its arrow: from one group to all of them, else out of the search, to the tab it was opened on. */
    fun leave() {
        if (all != null) {
            all = null
            return
        }
        val tab = from
        close()
        tab?.let(backTo)
    }

    /**
     * Whether the field, coming on screen, takes the keyboard by itself: once for each search opened, while it has no
     * words (Owner 2026-12-26). Coming back to a search leaves the keyboard away; a tap on the field brings it.
     */
    fun takesKeyboard(): Boolean = (goesOn || fresh && query.isEmpty()).also {
        fresh = false
        goesOn = false
    }

    /** Closes the field and forgets the text, for every tab. */
    fun close() {
        val was = open
        open = false
        fresh = false
        from = null
        all = null
        query = ""
        goesOn = false
        notesAnswered = null
        if (was) onClosed()
    }
}

/**
 * Words a model found in items and keeps in memory while the area is open (the words in pictures; later a recording's
 * transcript), for [ItemSearch]. [has] takes a word folded by [com.cairnlabs.core.smart.text.TextFold.fold]. Any thread.
 */
interface FoundWords {
    val isEmpty: Boolean
    fun has(item: com.cairnlabs.core.format.ObjectId, foldedWord: ByteArray): Boolean
}

/** The source of people's names, told apart for the People chip. */
interface PeopleFoundWords : FoundWords

/** The source of colour words, told apart for the Colours chip. */
interface ColourFoundWords : FoundWords
