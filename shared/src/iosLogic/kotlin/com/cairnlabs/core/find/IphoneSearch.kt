package com.cairnlabs.core.find

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.gallery.MonthRange
import com.cairnlabs.core.gallery.MonthKey
import com.cairnlabs.core.gallery.GallerySort
import com.cairnlabs.core.ui.iphoneCase
import com.cairnlabs.core.ui.itemCount
import com.cairnlabs.core.notes.JournalDays
import com.cairnlabs.core.ui.filesChipLabel
import com.cairnlabs.core.ui.GalleryWords
import com.cairnlabs.core.gallery.GalleryOrder
import com.cairnlabs.core.files.FilesChip
import com.cairnlabs.core.ui.duration
import com.cairnlabs.core.notes.NotesShow
import com.cairnlabs.core.notes.NotesLibrary
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.files.FileKind
import com.cairnlabs.core.audio.AudioDays
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.files.displayName
import com.cairnlabs.core.files.fileKindOf
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.GalleryArrange
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.smart.photo.MeaningHits
import com.cairnlabs.core.ui.SearchCell
import com.cairnlabs.core.ui.SearchText
import com.cairnlabs.core.ui.formatDate
import com.cairnlabs.core.ui.searchCells
import com.cairnlabs.core.ui.searchFileLine
import com.cairnlabs.core.ui.searchNoteRow
import com.cairnlabs.core.ui.shownRecordingName

/** What the page's filter narrows to, with the tabs' own choices (Photos, Audio, Files, Notes). */
enum class IphoneSearchKind(val label: String) {
    EVERYTHING(GalleryWords.SHOW_ALL),
    PHOTOS(GalleryWords.SHOW_PHOTOS),
    VIDEOS(GalleryWords.SHOW_VIDEOS),
    AUDIO("Audio"),
    FILES("Files"),
    SCANS(filesChipLabel(FilesChip.SCANS)),
    PDFS(filesChipLabel(FilesChip.PDFS)),
    OTHER_FILES(filesChipLabel(FilesChip.OTHER)),
    NOTES("All Notes"),

    /** Notes and Journal entries apart, as the two pages they are on. */
    NOTES_ALONE("Notes"),
    JOURNAL("Journal"),
    CHECKLISTS("Checklists"),
    WITH_ATTACHMENTS("With Attachments"),
    ;

    fun admits(item: ItemV2): Boolean = when (this) {
        EVERYTHING -> true
        PHOTOS -> item.mediaType == ItemV2.MEDIA_PHOTO
        VIDEOS -> item.mediaType == ItemV2.MEDIA_VIDEO
        AUDIO -> item.mediaType == ItemV2.MEDIA_AUDIO
        FILES -> item.mediaType == ItemV2.MEDIA_FILE
        SCANS -> item.mediaType == ItemV2.MEDIA_FILE && fileKindOf(item) == FileKind.SCAN
        PDFS -> item.mediaType == ItemV2.MEDIA_FILE && fileKindOf(item) == FileKind.PDF
        OTHER_FILES -> item.mediaType == ItemV2.MEDIA_FILE && fileKindOf(item).let { it == FileKind.TEXT || it == FileKind.OTHER }
        NOTES -> item.mediaType == ItemV2.MEDIA_NOTE && NotesShow.ALL.admits(item)
        NOTES_ALONE -> item.mediaType == ItemV2.MEDIA_NOTE && item.noteKind != NoteKind.JOURNAL
        JOURNAL -> item.mediaType == ItemV2.MEDIA_NOTE && item.noteKind == NoteKind.JOURNAL
        CHECKLISTS -> item.mediaType == ItemV2.MEDIA_NOTE && NotesShow.CHECKLISTS.admits(item)
        WITH_ATTACHMENTS -> item.mediaType == ItemV2.MEDIA_NOTE && NotesShow.WITH_ATTACHMENTS.admits(item)
    }

    /**
     * A chosen [item] stays chosen when the page narrows to this: one of the same tab does (a photo under Videos), so that
     * the tab's actions fit all that is chosen. A photo under Files does not.
     */
    fun keepsChosen(item: ItemV2): Boolean = when (this) {
        EVERYTHING -> true
        PHOTOS, VIDEOS -> item.mediaType == ItemV2.MEDIA_PHOTO || item.mediaType == ItemV2.MEDIA_VIDEO
        AUDIO -> item.mediaType == ItemV2.MEDIA_AUDIO
        FILES, SCANS, PDFS, OTHER_FILES -> item.mediaType == ItemV2.MEDIA_FILE
        NOTES, NOTES_ALONE, JOURNAL, CHECKLISTS, WITH_ATTACHMENTS -> item.mediaType == ItemV2.MEDIA_NOTE
    }
}

/** The order of what was found, in the tabs' own words. */
enum class IphoneSearchSort(val label: String) {
    NEWEST(GalleryWords.SORT_ADDED_NEWEST),
    OLDEST(GalleryWords.SORT_ADDED_OLDEST),
    NAME("Name, A to Z"),
    LARGEST("Largest First"),
    TAKEN_NEWEST(GalleryWords.SORT_TAKEN_NEWEST),
    TAKEN_OLDEST(GalleryWords.SORT_TAKEN_OLDEST),
    LONGEST("Longest First"),
    ;

    /** By the date taken; the others go by the date added, for "Dates". */
    val byTaken: Boolean get() = this == TAKEN_NEWEST || this == TAKEN_OLDEST
}

/**
 * The order of the notes found: the Notes tab's own three, its words and its default. An edit is a new item, so `addedAt`
 * is when a note was last edited. The same rules as `IosNotesTab.cards`.
 */
enum class IphoneNoteSort(val label: String) {
    LAST_EDITED("Last Edited First"),
    OLDEST("Oldest First"),
    NAME("Name, A to Z"),
    ;

    fun order(): Comparator<ItemV2> {
        val edited = compareByDescending<ItemV2> { it.addedAt }.thenByDescending { it.id.toHex() }
        return when (this) {
            LAST_EDITED -> edited
            // The tab's: by the day a note was made, and by its title alone.
            OLDEST -> compareBy<ItemV2> { it.createdAt }.then(edited)
            NAME -> compareBy<ItemV2> { it.title.lowercase() }.then(edited)
        }
    }
}

/** An album or a folder that a search can be held to, or the person or category it is held to now ([smart]). */
class IphoneSearchPlace(val key: String, val name: String, val folder: Boolean, val smart: Boolean = false)

/**
 * The person or category that a search is held to. It is the album open in the gallery of Search's own viewer, so that who
 * is worked out again, a correction, the feature going off and the lock reach it as they reach an album in Photos.
 */
interface IphoneSearchHold {
    val open: OpenAlbum.Smart?

    /** Null lets go. */
    fun hold(of: OpenAlbum.Smart?)
}

/** A month, or a size, in See All of photos: [photos] are its keys. Its header is the Photos grid's. */
class IphoneSearchMonth(val key: String, val title: String, val countText: String, val photos: List<String>)

/** What a found photo or video shows on its tile and says to VoiceOver. */
class IphoneSearchMark(val label: String, val durationText: String?, val isVideo: Boolean, val favourite: Boolean, val hasTimer: Boolean)

/** A note, a file or a recording found: [kind] is "note", "file" or "audio", and says where a tap goes. */
class IphoneSearchRow(val key: String, val kind: String, val title: String, val line: String?, val favourite: Boolean = false, val hasTimer: Boolean = false)

/**
 * One group of the results. [kind]: "person", "category", "photos", "notes", "files" or "audio". [count] is how many the
 * group holds; [photos] and [rows] are the ones shown, fewer while [seeAll] offers the rest. [lessLikely] more wait behind a
 * button under this group.
 */
class IphoneSearchSection(
    val key: String,
    val kind: String,
    val title: String,
    val count: Int,
    val seeAll: Boolean,
    val photos: List<String>,
    val rows: List<IphoneSearchRow>,
    val lessLikely: String?,
    /** Some of the notes found are Journal entries: the group offers the calendar narrowed to them. */
    val journal: Boolean = false,
    /** See All of this person or category is their album in Photos, with its actions. Not under a limit, which it has not. */
    val album: Boolean = false,
    /** In See All: [photos] cut into months, or sizes, when they stand in such an order; else empty. */
    val months: List<IphoneSearchMonth> = emptyList(),
)

/** A person or a category to tap before anything is typed. [cover]: the photo that stands for a category. */
class IphoneSearchChip(val key: String, val name: String, val cover: String?)

/** What stands on the page before anything is typed. [introTitle] is set while every Smart feature is off. */
class IphoneSearchStart(
    val introTitle: String?,
    val introBody: String?,
    val people: List<IphoneSearchChip>,
    val categories: List<IphoneSearchChip>,
    val colours: List<String>,
    val notReadLine: String?,
)

/**
 * The one search page over photos, notes, files and audio (Android ui/SearchPage.kt and VaultApp's GallerySearch), for the
 * iPhone, on the shared [searchCells], [PhotoSearchResults] and [OtherResults]. It holds the words and what they found of
 * one open area; [close], the page going or a lock, drops them, and an answer still on its way is not used. Main thread.
 */
class IphoneSearch(
    private val vault: UnlockedVaultV2,
    private val audioLabel: (ItemV2) -> String,
    /** The named people and categories that the words are the name of. */
    private val fitting: (List<String>) -> List<OpenAlbum.Smart>,
    /** The named people and categories offered before anything is typed. */
    private val toTap: () -> List<OpenAlbum.Smart>,
    /** Each Smart feature that is on, with how many photos it has still to read. */
    private val features: () -> Map<SearchKind, Int>,
    private val anySmartOn: () -> Boolean,
    private val later: (Long, () -> Unit) -> Unit,
    /** Photos found by what is in them; answers once, on the main thread, whether or not anything was found. */
    private val meaning: (List<String>, () -> Unit) -> Unit,
    private val noteText: (List<String>, (MeaningHits?) -> Unit) -> Unit,
    private val is24Hour: () -> Boolean,
    /** The phone's time zone at a moment, for the months of "Dates". */
    private val offsetMs: (Long) -> Int = { 0 },
) {
    private var closed = false

    /** What the Photos tab's search had found before the page opened: put back when the page goes, never after a lock. */
    private var earlierMeaning = ItemSearch.meaning
    private var earlierNoteText = ItemSearch.noteText

    /** How many questions about what is in photos have no answer yet. */
    private var meaningsOut = 0
    private val live: Boolean get() = !closed && !vault.isLocked

    var query by mutableStateOf("")
        private set

    /** The group whose "See all" is open, by its key; null: every group. */
    var all by mutableStateOf<String?>(null)
        private set

    private var lessShown by mutableStateOf(false)

    var kind by mutableStateOf(IphoneSearchKind.EVERYTHING)
        private set
    var favouritesOnly by mutableStateOf(false)
        private set
    var withNoteOnly by mutableStateOf(false)
        private set
    var onTimerOnly by mutableStateOf(false)
        private set

    /** "Dates": the months the results are held to. */
    var range by mutableStateOf(MonthRange())
        private set
    var sort by mutableStateOf(IphoneSearchSort.NEWEST)
        private set

    /** The notes found have the Notes tab's order, apart from [sort]. */
    var noteSort by mutableStateOf(IphoneNoteSort.LAST_EDITED)
        private set

    private var chosenPlace by mutableStateOf<String?>(null)

    /** What holds the search to a person or a category; null where it cannot be. */
    var hold: IphoneSearchHold? = null
    private val held: OpenAlbum.Smart? get() = if (live) hold?.open else null

    /** The search was held to an album, a person or a category, which may have gone since ([refresh]). */
    private var isHeld = false

    /** The album, folder, person or category the search is held to, by its key; null: the whole vault, also once it is gone. */
    val place: String?
        get() = held?.key ?: chosenPlace?.takeIf { key -> live && vault.manifest.albums.any { it.id.toHex() == key } }

    /** Its name, for the page's title; null: the whole vault. */
    val placeName: String? get() = place?.let { key -> places.firstOrNull { it.key == key }?.name }

    /** Search opens from an album: from the start, and held to the own one under [album], or to the person or category [smart]. */
    fun startIn(album: String?, smart: OpenAlbum.Smart?) {
        if (!live) return
        select(false)
        type("")
        all = null
        lessShown = false
        showEverything()
        if (smart != null) hold?.hold(smart) else chosenPlace = album
        isHeld = smart != null || album != null
    }

    fun chooseKind(index: Int) {
        val next = IphoneSearchKind.entries.getOrNull(index) ?: return
        kind = next
        if (chosen.isNotEmpty()) choose(kept().filterTo(LinkedHashSet()) { key -> item(key)?.let(next::keepsChosen) == true })
    }

    fun showFavouritesOnly(on: Boolean) {
        favouritesOnly = on
    }

    fun showWithNoteOnly(on: Boolean) {
        withNoteOnly = on
    }

    fun showOnTimerOnly(on: Boolean) {
        onTimerOnly = on
    }

    fun holdTo(months: MonthRange) {
        range = months.inOrder()
    }

    fun chooseSort(index: Int) {
        val next = IphoneSearchSort.entries.getOrNull(index) ?: return
        // The range is in months of the order's date; it would mean something else under the other (as `GalleryModel.setSort`).
        if (next.byTaken != sort.byTaken && !range.any) holdTo(MonthRange())
        sort = next
    }

    fun chooseNoteSort(index: Int) {
        noteSort = IphoneNoteSort.entries.getOrNull(index) ?: return
    }

    fun choosePlace(key: String?) {
        // First, against the place it leaves.
        val stay = kept()
        val now = held
        if (now == null || key != now.key) {
            if (now != null) hold?.hold(null)
            chosenPlace = key
            isHeld = key != null
        }
        if (chosen.isNotEmpty()) choose(stay.toSet())
    }

    /** "Show Everything": every filter off. */
    fun showEverything() {
        val stay = kept()
        kind = IphoneSearchKind.EVERYTHING
        favouritesOnly = false
        withNoteOnly = false
        onTimerOnly = false
        range = MonthRange()
        endHold()
        if (chosen.isNotEmpty()) choose(stay.toSet())
    }

    private fun endHold() {
        if (held != null) hold?.hold(null)
        chosenPlace = null
        isHeld = false
    }

    /** Something other than the kind narrows the results. */
    private val narrowedBesidesKind: Boolean get() = favouritesOnly || withNoteOnly || onTimerOnly || !range.any || place != null

    /** Something narrows the results. */
    val narrowed: Boolean get() = kind != IphoneSearchKind.EVERYTHING || narrowedBesidesKind

    /**
     * The Journal's calendar can be narrowed by the words and to the entries with attachments, as on the Notes tab, and by
     * nothing else: it is offered only while it shows what the results do.
     */
    private val calendarFits: Boolean
        get() = !narrowedBesidesKind &&
            (kind == IphoneSearchKind.EVERYTHING || kind == IphoneSearchKind.NOTES || kind == IphoneSearchKind.JOURNAL || kind == IphoneSearchKind.WITH_ATTACHMENTS)

    /** The calendar shows only the entries with attachments. */
    val journalWithAttachments: Boolean get() = kind == IphoneSearchKind.WITH_ATTACHMENTS

    /** "Dates" goes by the date the order goes by, as the grid's. */
    private fun monthOf(item: ItemV2): MonthKey {
        val at = if (sort.byTaken) GalleryOrder.dateOf(item) else item.addedAt
        return MonthKey.of(at, offsetMs(at))
    }

    /** The person or category the search is held to, the albums, then the folders. */
    val places: List<IphoneSearchPlace>
        get() {
            version
            if (!live) return emptyList()
            val here = listOfNotNull(held?.let { IphoneSearchPlace(it.key, it.name, folder = false, smart = true) })
            return here + vault.manifest.albums.sortedBy { it.forFiles }.map { IphoneSearchPlace(it.id.toHex(), it.name, it.forFiles) }
        }

    private fun admits(item: ItemV2, months: MonthRange = range): Boolean =
        kind.admits(item) && (!favouritesOnly || item.favourite) && (!withNoteOnly || item.caption.isNotBlank()) &&
            (!onTimerOnly || item.hasTimer) && (months.any || months.admits(monthOf(item))) &&
            isInPlace(item)

    private fun isInPlace(item: ItemV2): Boolean {
        held?.let { return item.id in it.photos }
        return place?.let { key -> item.albumIds.any { it.toHex() == key } } ?: true
    }

    private fun order(): Comparator<ItemV2> {
        val newest = compareByDescending<ItemV2> { it.addedAt }.thenByDescending { it.id.toHex() }
        return when (sort) {
            IphoneSearchSort.NEWEST -> newest
            IphoneSearchSort.OLDEST -> newest.reversed()
            IphoneSearchSort.LARGEST -> compareByDescending<ItemV2> { it.plaintextSize }.then(newest)
            IphoneSearchSort.NAME -> compareBy<ItemV2> { nameOf(it).lowercase() }.then(newest)
            IphoneSearchSort.TAKEN_NEWEST -> compareByDescending<ItemV2> { GalleryOrder.dateOf(it) }.then(newest)
            IphoneSearchSort.TAKEN_OLDEST -> compareBy<ItemV2> { GalleryOrder.dateOf(it) }.then(newest.reversed())
            IphoneSearchSort.LONGEST -> compareByDescending<ItemV2> { it.durationMs }.then(newest)
        }
    }

    private fun nameOf(item: ItemV2): String = when (item.mediaType) {
        ItemV2.MEDIA_NOTE -> NotesLibrary.nameOf(item)
        ItemV2.MEDIA_AUDIO -> audioLabel(item)
        ItemV2.MEDIA_FILE -> displayName(item.originalName)
        else -> item.originalName
    }

    // ---- Select ----

    /** Choosing is on: a tap chooses. */
    var selecting by mutableStateOf(false)
        private set

    /** Ids of the open vault. They stay over new words, a filter and See All, also while the page does not draw them. */
    private var chosen by mutableStateOf<Set<String>>(emptySet())

    /** Those of [chosen] that were in [place] when they were chosen: one that has left it since is no longer chosen. */
    private var chosenInPlace: Set<String> = emptySet()

    private fun choose(keys: Set<String>) {
        chosen = keys
        chosenInPlace = inPlace(keys).toSet()
    }

    /** What is chosen and still there: not what was deleted, nor what was taken out of the album or person since. */
    private fun kept(): List<String> {
        if (chosen.isEmpty()) return emptyList()
        val still = inPlace(chosenInPlace).toSet()
        return chosen.filter { item(it) != null && (it !in chosenInPlace || it in still) }
    }

    /** Those of [keys] in the album, folder, person or category the search is held to; none while nothing holds it. */
    fun inPlace(keys: Collection<String>): List<String> {
        val those = held?.photos
        val album = if (those == null) place else null
        if (keys.isEmpty() || (those == null && album == null)) return emptyList()
        return keys.filter { key ->
            val item = item(key)
            item != null && (if (those != null) item.id in those else item.albumIds.any { it.toHex() == album })
        }
    }

    fun select(on: Boolean) {
        selecting = on
        choose(emptySet())
    }

    /** From what is still chosen, here and below: what has left the album or person does not come back with the next tap. */
    fun toggle(key: String) = kept().toSet().let { now -> choose(if (key in now) now - key else now + key) }

    fun isChosen(key: String): Boolean = key in chosen

    /**
     * All that is chosen, for the count and for every action: first what the page draws, in its order, then what was chosen
     * under other words, another filter or another group.
     */
    fun chosenKeys(columns: Int): List<String> {
        val rest = LinkedHashSet(kept())
        if (rest.isEmpty()) return emptyList()
        return cached(columns).drawn.filter { rest.remove(it) } + rest
    }

    /** "3 of them are not on this page.", for the questions before Delete and Share; null when the page draws all of [keys]. */
    fun notOnPage(keys: List<String>, columns: Int): String? {
        val drawn = cached(columns).drawn.toHashSet()
        return when (val n = keys.count { it !in drawn }) {
            0 -> null
            1 -> "1 of them is not on this page."
            else -> "$n of them are not on this page."
        }
    }

    /** The page draws the item under [key]. A recording that plays in its row stops once it does not. */
    fun draws(key: String, columns: Int): Boolean = key in cached(columns).drawn

    /** Every one of [keys] is a photo or a video, so they can go into an album. */
    fun allPictures(keys: List<String>): Boolean =
        keys.isNotEmpty() && items(keys).all { it.mediaType == ItemV2.MEDIA_PHOTO || it.mediaType == ItemV2.MEDIA_VIDEO }

    /** Every one of [keys] is chosen: a month's header says "Clear" then. */
    fun allChosen(keys: List<String>): Boolean = keys.isNotEmpty() && keys.all { it in chosen }

    /** A month's Select, and its Clear once all of it is chosen. */
    fun toggleAll(keys: List<String>) {
        val now = kept().toSet()
        choose(if (now.containsAll(keys)) now - keys.toSet() else now + keys)
    }

    private var dragFrom: String? = null
    private var dragOn = true
    private var beforeDrag: Set<String> = emptySet()

    /** A drag to select starts on [key]: every tile up to the finger is chosen, or cleared, as this first one turns. */
    fun dragStart(key: String) {
        if (!selecting) return
        dragFrom = key
        beforeDrag = kept().toSet()
        dragOn = key !in beforeDrag
        choose(if (dragOn) beforeDrag + key else beforeDrag - key)
    }

    fun dragTo(key: String, columns: Int) {
        val from = dragFrom ?: return
        val drawn = cached(columns).drawn
        val a = drawn.indexOf(from)
        val b = drawn.indexOf(key)
        if (a < 0 || b < 0) return
        val span = drawn.subList(minOf(a, b), maxOf(a, b) + 1).toSet()
        // What the finger has left again is as it was.
        choose(if (dragOn) beforeDrag + span else beforeDrag - span)
    }

    fun dragEnd() {
        dragFrom = null
        beforeDrag = emptySet()
    }

    /** The months that hold something here, oldest first, for "Dates". */
    fun months(): List<MonthKey> = if (!live) emptyList() else vault.items.map(::monthOf).distinct().sorted()

    /** How many would be found with [months], for the sheet's button. */
    fun countWith(months: MonthRange): Int {
        val words = terms
        if (words.isEmpty() || !live) return 0
        return vault.items.count { item ->
            admits(item, months) && ItemSearch.matches(item, words, if (item.mediaType == ItemV2.MEDIA_AUDIO) audioLabel(item) else "")
        }
    }

    /** The page is back: what was found by what is in photos may have been dropped meanwhile, so it is asked again. */
    fun resume() {
        refresh()
        val words = terms
        if (words.isEmpty() || !live || SearchKind.THINGS !in features() || ItemSearch.meaning?.terms == words) return
        meaningDone = null
        ask()
    }

    /** Offered while nothing is chosen. */
    fun selectAll(columns: Int) = choose(cached(columns).drawn.toSet())

    /** Every one of [keys] is a kind that can be shared and made a favourite: not a note. */
    fun canShare(keys: List<String>): Boolean = keys.isNotEmpty() && items(keys).none { it.mediaType == ItemV2.MEDIA_NOTE }

    /** Every one of [keys] is a file, so they can go into a folder. */
    fun allFiles(keys: List<String>): Boolean = keys.isNotEmpty() && items(keys).all { it.mediaType == ItemV2.MEDIA_FILE }

    private val index = IphoneItemIndex(vault)

    /** How often the items were indexed by key. */
    internal val indexed: Int get() = index.built

    /** The item under [key]; null once it is gone or the vault locked. */
    internal fun item(key: String): ItemV2? = if (live) index.get(key) else null

    private fun items(keys: List<String>): List<ItemV2> = keys.mapNotNull(::item)

    /** The tile of photo or video [key]; null once it is gone. */
    fun mark(key: String): IphoneSearchMark? {
        val item = item(key) ?: return null
        val video = item.mediaType == ItemV2.MEDIA_VIDEO
        val label = (if (video) "Video" else "Photo") + ", " + formatDate(item.createdAt) +
            (if (item.favourite) ", favourite" else "") + (if (item.hasTimer) ", auto-delete set" else "")
        return IphoneSearchMark(label, if (video && item.durationMs > 0) duration(item.durationMs) else null, video, item.favourite, item.hasTimer)
    }

    /** Goes up as an answer arrives: what it wrote into [ItemSearch] is not watched by itself. */
    private var version by mutableIntStateOf(0)
    private var asked = 0
    private var meaningDone: List<String>? = null
    private var notesDone: List<String>? = null

    /** The people and categories drawn last, for a tap on one. */
    private val smart = HashMap<String, OpenAlbum.Smart>()

    private val terms: List<String> get() = ItemSearch.terms(query)
    val active: Boolean get() = terms.isNotEmpty()

    fun type(text: String) {
        if (!live || text == query) return
        query = text
        all = null
        lessShown = false
        ask()
    }

    /** Looks for the words in what is in photos and in whole notes, once they have settled. */
    private fun ask() {
        val mine = ++asked
        val words = terms
        if (words.isEmpty()) return
        later(SETTLE_MS) {
            if (mine != asked || !live) return@later
            meaningsOut++
            meaning(words) {
                meaningsOut--
                // Its answer is written by the host: one that comes after the page has gone gives way to the earlier one.
                if (closed) {
                    ItemSearch.meaning = if (vault.isLocked) null else earlierMeaning
                    if (meaningsOut == 0) earlierMeaning = null
                }
                if (mine == asked && live) {
                    meaningDone = words
                    version++
                }
            }
            noteText(words) { hits ->
                if (mine == asked && live) {
                    if (hits != null) ItemSearch.noteText = hits
                    notesDone = words
                    version++
                }
            }
        }
    }

    /** What is in photos, or in notes, is still being looked through. */
    val pending: Boolean
        get() {
            version
            val words = terms
            if (words.isEmpty() || !live) return false
            return notesDone != words || (SearchKind.THINGS in features() && meaningDone != words)
        }

    fun seeAll(key: String) {
        all = key
        lessShown = false
    }

    /** All of everything found on one page, so that it can be chosen in one round. */
    fun seeEverything() = seeAll(EVERYTHING)

    /** "See All · 40 results", where some of what was found is not on the page and no one group's See All has it; else null. */
    fun everythingLine(columns: Int): String? {
        if (!active || pending || all != null) return null
        val now = cached(columns)
        if (now.sections.size < 2 || now.everything <= now.drawn.toHashSet().size) return null
        return iphoneCase(SearchText.SEE_ALL) + " · " + SearchText.results(now.everything)
    }

    /** "Show 3 less likely". */
    fun showLessLikely() {
        all = SearchGroup.OBJECTS.key
        lessShown = true
    }

    /** Back from one group to all of them; false when every group was on screen already. */
    fun leaveAll(): Boolean {
        if (all == null) return false
        all = null
        lessShown = false
        return true
    }

    /** The photos and videos the filter leaves, in the chosen order. */
    private fun pool(): List<ItemV2> = GalleryArrange.scope(vault.items.filter { admits(it) }, null).sortedWith(order())

    private class Result(
        val sections: List<IphoneSearchSection>,
        val found: Int,
        val notRead: Int,
        val photos: List<String> = emptyList(),
        /** How many different ones See All of everything holds. */
        val everything: Int = 0,
    ) {
        /** Every photo, note, file and recording the page draws: all that can be chosen. */
        val drawn: List<String> = sections.flatMap { section -> section.photos + section.rows.map { it.key } }
    }

    private fun result(columns: Int): Result {
        version
        val words = terms
        if (words.isEmpty() || !live) return Result(emptyList(), 0, 0)
        val items = vault.items.filter { admits(it) }
        val order = order()
        val pool = pool()
        val named = fitting(words)
        val only = all
        val typed = query.trim().split(Regex("\\s+")).joinToString(" ")
        val grouped = PhotoSearchResults.grouped(pool, words, typed, named.filterIsInstance<OpenAlbum.Person>(), only.takeIf { it != EVERYTHING }, lessShown)
        // Best matches come by how well they fit; a chosen order holds for them too.
        val runs = if (sort == IphoneSearchSort.NEWEST) grouped.runs else grouped.runs.map { ResultRun(it.key, it.title, it.items.sortedWith(order), it.person) }
        val photos = PhotoResults(runs, grouped.lessHidden, grouped.all)
        val asAlbum = !narrowed
        val whole = named.associate { of -> keyOf(of) to pool.filter { it.id in of.photos } }
        // Under a limit that leaves none of its photos a category is not found: there is nothing behind its See All.
        val categories = named.filterIsInstance<OpenAlbum.Category>().filter { asAlbum || whole.getValue(keyOf(it)).isNotEmpty() }
        val others = OtherResults.of(items, words, audioLabel).mapValues { (group, found) ->
            found.sortedWith(if (group == SearchGroup.NOTES) noteSort.order() else order)
        }
        val on = features()
        val notRead = PhotoSearchResults.unread(SearchKind.ALL, on)
        smart.clear()
        for (of in named) smart[keyOf(of)] = of
        val here = pool.mapTo(HashSet()) { it.id }
        named.firstOrNull { keyOf(it) == only }?.let { of ->
            // All of theirs that the limits leave, also a photo that stands under someone else on the first page.
            val theirs = whole.getValue(keyOf(of))
            if (theirs.isEmpty()) return Result(emptyList(), 0, 0)
            val keys = theirs.map { it.id.toHex() }
            val kind = if (of is OpenAlbum.Person) "person" else "category"
            return Result(listOf(IphoneSearchSection(keyOf(of), kind, of.name, keys.size, false, keys, emptyList(), null, months = monthsOf(theirs))), keys.size, 0, keys)
        }
        if (only != null && SearchGroup.ofPhotos(only)) {
            // One group of photos, all of it.
            val out = photos.runs.map { run ->
                IphoneSearchSection(run.key, "photos", run.title, run.items.size, false, run.items.map { it.id.toHex() }, emptyList(), null, months = monthsOf(run))
            }
            return Result(out, out.sumOf { it.count }, 0, out.flatMap { it.photos })
        }
        if (only == EVERYTHING) return everything(named, whole, photos.runs, others)
        val cells = searchCells(only, photos.runs, categories, { of -> of.photos.count { it in here } }, others, photos.lessHidden, notRead, pending, columns)
        val sections = ArrayList<IphoneSearchSection>()
        var head: SearchCell.Head? = null
        var shown = ArrayList<String>()
        var rows = ArrayList<IphoneSearchRow>()
        var less: String? = null
        fun close() {
            val h = head ?: return
            val kind = when {
                h.person != null -> "person"
                h.category != null -> "category"
                h.group == SearchGroup.NOTES.key -> "notes"
                h.group == SearchGroup.FILES.key -> "files"
                h.group == SearchGroup.AUDIO.key -> "audio"
                else -> "photos"
            }
            val journal = kind == "notes" && calendarFits && others[SearchGroup.NOTES].orEmpty().any { it.noteKind == NoteKind.JOURNAL }
            val smart = kind == "person" || kind == "category"
            // A photo of two people stands under the first; the second's See All has it, so it counts there too.
            val count = whole[h.group]?.size ?: h.count
            sections += IphoneSearchSection(h.group, kind, h.title, count, h.seeAll, shown, rows, less, journal, album = smart && asAlbum)
            head = null
            shown = ArrayList()
            rows = ArrayList()
            less = null
        }
        for (cell in cells) {
            when (cell) {
                is SearchCell.Head -> {
                    close()
                    head = cell
                }
                is SearchCell.Photo -> shown += cell.item.id.toHex()
                is SearchCell.Other -> rows += row(cell.group, cell.item)
                is SearchCell.Less -> less = PhotoSearchResults.lessButton(cell.count)
                else -> {}
            }
        }
        close()
        val found = photos.runs.sumOf { it.items.size } + categories.size + others.values.sumOf { it.size }
        val all = photos.runs.flatMap { run -> run.items.map { it.id.toHex() } }
        val each = HashSet<String>(all)
        whole.values.forEach { those -> those.mapTo(each) { it.id.toHex() } }
        return Result(sections, found, if (only == null && !pending) notRead else 0, all, each.size + others.values.sumOf { it.size })
    }

    /** Every group whole, in the first page's order; a photo stands once, and under each title is as many as it says. */
    private fun everything(named: List<OpenAlbum.Smart>, whole: Map<String, List<ItemV2>>, runs: List<ResultRun>, others: Map<SearchGroup, List<ItemV2>>): Result {
        val used = HashSet<String>()
        val sections = ArrayList<IphoneSearchSection>()
        fun photos(key: String, kind: String, title: String, items: List<ItemV2>) {
            val keys = items.map { it.id.toHex() }.filter(used::add)
            if (keys.isNotEmpty()) sections += IphoneSearchSection(key, kind, title, keys.size, false, keys, emptyList(), null)
        }
        fun these(of: OpenAlbum.Smart, kind: String) = photos(keyOf(of), kind, of.name, whole.getValue(keyOf(of)))
        named.filterIsInstance<OpenAlbum.Person>().forEach { these(it, "person") }
        named.filterIsInstance<OpenAlbum.Category>().forEach { these(it, "category") }
        for (run in runs) if (run.person == null) photos(run.key, "photos", run.title, run.items)
        for (group in SearchGroup.entries) {
            val items = others[group]?.takeIf { it.isNotEmpty() } ?: continue
            val kind = if (group == SearchGroup.NOTES) "notes" else if (group == SearchGroup.FILES) "files" else "audio"
            sections += IphoneSearchSection(group.key, kind, group.title, items.size, false, emptyList(), items.map { row(group, it) }, null)
        }
        return Result(sections, sections.sumOf { it.count }, 0, sections.flatMap { it.photos })
    }

    /** The grid's own headers for [items], which stand in [sort]'s order. None by name or by length, which have no months. */
    private fun monthsOf(items: List<ItemV2>): List<IphoneSearchMonth> {
        val by = when (sort) {
            IphoneSearchSort.NEWEST -> GallerySort.ADDED_NEWEST
            IphoneSearchSort.OLDEST -> GallerySort.ADDED_OLDEST
            IphoneSearchSort.TAKEN_NEWEST -> GallerySort.TAKEN_NEWEST
            IphoneSearchSort.TAKEN_OLDEST -> GallerySort.TAKEN_OLDEST
            IphoneSearchSort.LARGEST -> GallerySort.LARGEST
            IphoneSearchSort.NAME, IphoneSearchSort.LONGEST -> return emptyList()
        }
        return GalleryArrange.sections(items, by, offsetMs).map { group ->
            val keys = items.subList(group.start, group.start + group.count).map { it.id.toHex() }
            IphoneSearchMonth(group.section.gridKey, group.section.label, itemCount(group.count), keys)
        }
    }

    /** What was found by what is in a photo stands by how well it fits, until an order is chosen: no months then. */
    private fun monthsOf(run: ResultRun): List<IphoneSearchMonth> =
        if (sort == IphoneSearchSort.NEWEST && (run.key == SearchGroup.OBJECTS.key || run.key == PhotoSearchResults.LESS_KEY)) emptyList() else monthsOf(run.items)

    private var madeFor: List<Any?>? = null
    private var made: Result? = null

    private fun cached(columns: Int): Result {
        val now = listOf(query, all, lessShown, version, columns, kind, favouritesOnly, withNoteOnly, onTimerOnly, range, sort, noteSort, place, held, if (live) vault.manifest.generation else -1L, features())
        made?.takeIf { now == madeFor }?.let { return it }
        return result(columns).also {
            made = it
            madeFor = now
        }
    }

    /** The groups in their order, [columns] photos across. */
    fun sections(columns: Int): List<IphoneSearchSection> = cached(columns).sections

    /** Every photo found, in the groups' order, also those a group does not draw: what the viewer pages through. */
    fun everyPhoto(columns: Int): List<String> = cached(columns).photos

    /**
     * Whether the results stand in a list, whose rows swipe: only a page with no photo on it. A page with photos is a
     * scrolling lazy grid: in one list row the grid would make every tile at once, and a hold would take the whole row.
     */
    fun usesList(columns: Int): Boolean = cached(columns).sections.all { it.photos.isEmpty() }

    /** "Nothing matches" and what to try, once nothing is being looked for; else null. */
    fun nothingTitle(columns: Int): String? = if (active && !pending && live && cached(columns).found == 0) SearchText.results(0) else null

    val nothingBody: String get() = if (features().isEmpty()) SearchText.NOTHING_OFF else SearchText.NOTHING_ON

    /** "12 results", for VoiceOver once the words have settled; null meanwhile. */
    fun announcement(columns: Int): String? = if (!active || pending || all != null) null else SearchText.results(cached(columns).found)

    /** "3 photos not read yet", under the groups; null when every photo was read. */
    fun notReadLine(columns: Int): String? = cached(columns).notRead.takeIf { it > 0 }?.let(PhotoSearchResults::notRead)

    val start: IphoneSearchStart
        get() {
            val none = IphoneSearchStart(null, null, emptyList(), emptyList(), emptyList(), null)
            if (!live) return none
            val on = features()
            val notRead = PhotoSearchResults.unread(SearchKind.ALL, on).takeIf { it > 0 }?.let(PhotoSearchResults::notRead)
            if (on.isEmpty() && !anySmartOn()) {
                return IphoneSearchStart(SearchText.INTRO_TITLE, SearchText.INTRO_BODY, emptyList(), emptyList(), emptyList(), notRead)
            }
            val tap = toTap()
            val here = pool().mapTo(LinkedHashSet()) { it.id }
            smart.clear()
            val people = tap.filterIsInstance<OpenAlbum.Person>().map { p ->
                smart[p.key] = p
                IphoneSearchChip(p.key, p.name, null)
            }
            val categories = tap.filterIsInstance<OpenAlbum.Category>().map { c ->
                smart["category-${c.key}"] = c
                val cover = c.thumb?.takeIf { it in here } ?: c.photos.firstOrNull { it in here }
                IphoneSearchChip("category-${c.key}", c.name, cover?.toHex())
            }
            return IphoneSearchStart(null, null, people, categories, if (SearchKind.COLOURS in on) SearchText.COLOURS else emptyList(), notRead)
        }

    /**
     * Something was opened from the page and closed again, or the vault changed: what it found is read again, and what has
     * gone is no longer chosen. Where the album, person or category it was held to has gone, choosing ends: the results are
     * the whole vault's now.
     */
    fun refresh() {
        made = null
        version++
        if (live && isHeld && place == null) {
            endHold()
            select(false)
        } else if (chosen.isNotEmpty()) {
            choose(kept().toSet())
        }
    }

    /**
     * The person or category under [key] (a chip's or a section's), for where a tap goes. Also one not drawn yet: a page of
     * theirs can be up before the page under it has drawn again.
     */
    fun smartOf(key: String): OpenAlbum.Smart? {
        if (!live) return null
        smart[key]?.let { return it }
        val words = terms
        val all = toTap() + if (words.isEmpty()) emptyList() else fitting(words)
        return all.firstOrNull { keyOf(it) == key }?.also { smart[key] = it }
    }

    private fun keyOf(of: OpenAlbum.Smart): String = if (of is OpenAlbum.Person) of.key else "category-${of.key}"

    private fun row(group: SearchGroup, item: ItemV2): IphoneSearchRow {
        val (kind, words) = when (group) {
            SearchGroup.NOTES -> "note" to searchNoteRow(item).let { (title, line) ->
                // A journal entry is found by its day in the Journal: the row says it.
                if (item.noteKind != NoteKind.JOURNAL) title to line
                else title to listOfNotNull(JournalDays.longLabel(item.journalDay), line).joinToString(" · ")
            }
            SearchGroup.AUDIO -> "audio" to (
                shownRecordingName(audioLabel(item), item.originalName, is24Hour()) to
                    AudioDays.duration(item.durationMs) + " · " + formatDate(item.createdAt)
                )
            else -> "file" to (displayName(item.originalName) to searchFileLine(item, fileKindOf(item), formatDate(item.addedAt)))
        }
        return IphoneSearchRow(item.id.toHex(), kind, words.first, words.second, item.favourite, item.hasTimer)
    }

    /** Reads everything the page draws, for its watch. */
    fun watched(): Any? {
        query; all; lessShown; version; kind; favouritesOnly; withNoteOnly; onTimerOnly; range; sort; noteSort; place; held; selecting; chosen
        return null
    }

    /** The page is gone, or the vault locked ([locked]): the words and what they found are let go. */
    fun close(locked: Boolean = vault.isLocked) {
        if (closed) return
        closed = true
        asked++
        ItemSearch.meaning = if (locked) null else earlierMeaning
        ItemSearch.noteText = if (locked) null else earlierNoteText
        earlierNoteText = null
        // An answer still on its way is to give way to it, except after a lock.
        if (locked || meaningsOut == 0) earlierMeaning = null
        query = ""
        all = null
        chosenPlace = null
        isHeld = false
        hold = null
        dragEnd()
        selecting = false
        chosen = emptySet()
        chosenInPlace = emptySet()
        made = null
        madeFor = null
        meaningDone = null
        notesDone = null
        smart.clear()
        index.clear()
    }

    private companion object {
        /** As Android's and `IosSmartSearch`: the words settle before photos are searched by what is in them. */
        const val SETTLE_MS = 350L

        /** [all] while everything found is on one page. No group has it. */
        const val EVERYTHING = "everything"
    }
}
