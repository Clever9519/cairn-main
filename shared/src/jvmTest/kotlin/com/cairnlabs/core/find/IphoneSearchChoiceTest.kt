package com.cairnlabs.core.find

import com.cairnlabs.core.backup.auto.CloudVault
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.gallery.MonthRange
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.smart.face.PersonShown
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What is chosen in Search stays chosen over new words, a filter and See All (Owner, 2026-12-30, number 8), and every
 * action gets all of it; what has gone, and what the kind narrowed to is not of, is let go.
 */
class IphoneSearchChoiceTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val c by lazy { CloudVault() }

    @AfterTest
    fun forget() {
        ItemSearch.meaning = null
        ItemSearch.noteText = null
        c.vault.lock()
    }

    private fun page() = IphoneSearch(
        vault = c.vault,
        audioLabel = { it.originalName },
        fitting = { emptyList() },
        toTap = { emptyList() },
        features = { emptyMap() },
        anySmartOn = { false },
        later = { _, block -> block() },
        meaning = { _, done -> done() },
        noteText = { _, done -> done(null) },
        is24Hour = { true },
    )

    private val ItemV2.key: String get() = id.toHex()

    private fun album(name: String, items: List<ItemV2>): ObjectId =
        c.vault.createAlbum(name, c.ms).id.also { id -> c.vault.addToAlbum(id, items.map { it.id }) }

    private class Hold(override var open: OpenAlbum.Smart? = null) : IphoneSearchHold {
        override fun hold(of: OpenAlbum.Smart?) {
            open = of
        }
    }

    private fun IphoneSearch.choose(vararg items: ItemV2) = items.forEach { toggle(it.key) }

    private fun IphoneSearch.chosen() = chosenKeys(4)

    @Test
    fun photosChosenUnderOtherWordsStayAndAreActedOnToo() {
        val beach = List(2) { c.add(caption = "beach") }
        val dog = c.add(caption = "dog")
        val page = page()
        page.type("beach")
        page.select(true)
        page.choose(beach[0], beach[1])
        page.type("dog")
        assertTrue(page.selecting)
        assertEquals(2, page.chosen().size, "neither is drawn now")
        page.choose(dog)
        assertEquals(listOf(dog.key, beach[0].key, beach[1].key), page.chosen(), "what is drawn first")
        assertTrue(page.isChosen(beach[0].key))
        assertTrue(page.allPictures(page.chosen()) && page.canShare(page.chosen()))
        page.type("")
        assertEquals(3, page.chosen().size, "with no words at all")
        page.type("beach")
        page.choose(beach[1])
        assertEquals(setOf(dog.key, beach[0].key), page.chosen().toSet(), "a tap lets go of one as before")
    }

    @Test
    fun aFilterKeepsWhatIsChosen() {
        val old = c.add(caption = "red")
        c.ms += 70L * 24 * 3600 * 1000
        val new = c.add(caption = "red")
        val trip = album("Trip", listOf(old))
        val page = page()
        page.type("red")
        page.select(true)
        page.choose(old, new)
        fun stays(why: String, change: () -> Unit) {
            change()
            assertEquals(setOf(old.key, new.key), page.chosen().toSet(), why)
        }
        stays("favourites") { page.showFavouritesOnly(true) }
        assertTrue(page.sections(4).isEmpty())
        stays("everything again") { page.showEverything() }
        stays("with a note") { page.showWithNoteOnly(true) }
        stays("on a timer") { page.showOnTimerOnly(true) }
        page.showEverything()
        stays("dates") { page.holdTo(MonthRange(page.months().last(), page.months().last())) }
        stays("the order by the date taken, which ends the dates") { page.chooseSort(IphoneSearchSort.TAKEN_NEWEST.ordinal) }
        stays("an album") { page.choosePlace(trip.toHex()) }
        assertEquals(listOf(old.key), page.everyPhoto(4))
        stays("read again") { page.refresh() }
        stays("out of the album") { page.choosePlace(null) }
        stays("videos") { page.chooseKind(IphoneSearchKind.VIDEOS.ordinal) }
        stays("photos") { page.chooseKind(IphoneSearchKind.PHOTOS.ordinal) }
    }

    @Test
    fun seeAllAndTheWayBackKeepWhatIsChosen() {
        repeat(9) { c.add(caption = "red") }
        repeat(5) { c.add(ItemV2.MEDIA_FILE, name = "red.pdf") }
        val page = page()
        page.type("red")
        page.select(true)
        val first = page.sections(4).first()
        page.toggle(first.photos[0])
        page.seeAll(first.key)
        val last = page.sections(4).single().photos.last()
        page.toggle(last)
        assertTrue(page.leaveAll())
        assertFalse(last in page.sections(4).first().photos, "the first page does not draw it")
        assertEquals(setOf(first.photos[0], last), page.chosen().toSet())
        page.seeEverything()
        assertEquals(2, page.chosen().size)
        // Fewer across after a fold: still all of them.
        assertEquals(2, page.chosenKeys(2).size)
    }

    /** Under a kind of another tab the bar would offer nothing for what is chosen, with nothing on the page to say why. */
    @Test
    fun aKindOfAnotherTabLetsGoOfWhatIsNotOfIt() {
        val photo = c.add(caption = "red")
        val file = c.add(ItemV2.MEDIA_FILE, name = "red.pdf")
        val sound = c.add(ItemV2.MEDIA_AUDIO, name = "red talk")
        val note = c.add(ItemV2.MEDIA_NOTE, caption = "red")
        for ((kind, left) in mapOf(
            IphoneSearchKind.PDFS to file, IphoneSearchKind.SCANS to file, IphoneSearchKind.AUDIO to sound,
            IphoneSearchKind.JOURNAL to note, IphoneSearchKind.VIDEOS to photo,
        )) {
            val page = page()
            page.type("red")
            page.select(true)
            page.selectAll(4)
            assertEquals(4, page.chosen().size)
            assertFalse(page.canShare(page.chosen()), "a note among them")
            page.chooseKind(kind.ordinal)
            assertEquals(listOf(left.key), page.chosen(), kind.name)
            page.chooseKind(IphoneSearchKind.EVERYTHING.ordinal)
            assertEquals(listOf(left.key), page.chosen(), "nothing comes back")
        }
    }

    @Test
    fun whatHasGoneIsNoLongerChosen() {
        val red = List(3) { c.add(caption = "red") }
        val page = page()
        page.type("red")
        page.select(true)
        page.choose(red[0], red[1])
        page.type("else")
        c.vault.moveToRecentlyDeleted(listOf(red[0].id), c.ms)
        assertEquals(listOf(red[1].key), page.chosen(), "before the page has read again")
        page.refresh()
        assertFalse(page.isChosen(red[0].key))
        c.vault.undoDelete(listOf(red[0].id), c.ms)
        assertEquals(listOf(red[1].key), page.chosen(), "one brought back is not chosen by itself")
    }

    /** Taken out of the person the search is held to: gone from the choice, as in their album. What never was theirs stays. */
    @Test
    fun onlyWhatLeftThePersonLeavesTheChoice() {
        val red = List(3) { c.add(caption = "red") }
        val nina = OpenAlbum.Person(PersonShown(emptyList(), SmartPerson("Nina", emptyList()), red.take(2).map { it.id }), key = "person:1")
        val hold = Hold()
        val page = page().also { it.hold = hold }
        page.type("red")
        page.select(true)
        page.choose(red[2])
        hold.open = nina
        page.choose(red[0], red[1])
        assertEquals(setOf(red[0].key, red[1].key), page.inPlace(page.chosen()).toSet(), "This Isn't Nina gets only these")
        hold.open = nina.without(setOf(red[0].id))
        assertEquals(setOf(red[1].key, red[2].key), page.chosen().toSet())
        page.refresh()
        page.choosePlace(null)
        assertEquals(setOf(red[1].key, red[2].key), page.chosen().toSet())
        assertTrue(page.inPlace(page.chosen()).isEmpty())
    }

    /** Before the page was read again: a tap, a month or a drag doesn't bring back what has left the person. */
    @Test
    fun aTapAfterwardsDoesNotBringItBack() {
        val red = List(3) { c.add(caption = "red") }
        val nina = OpenAlbum.Person(PersonShown(emptyList(), SmartPerson("Nina", emptyList()), red.map { it.id }), key = "person:1")
        val acts = listOf<(IphoneSearch) -> Unit>(
            { it.toggle(red[1].key) },
            { it.toggleAll(listOf(red[1].key)) },
            { it.dragStart(red[1].key); it.dragEnd() },
        )
        for (act in acts) {
            val hold = Hold().also { it.open = nina }
            val page = page().also { it.hold = hold }
            page.type("red")
            page.select(true)
            page.choose(red[0])
            hold.open = nina.without(setOf(red[0].id))
            assertTrue(page.chosen().isEmpty())
            act(page)
            assertEquals(listOf(red[1].key), page.chosen())
        }
    }

    @Test
    fun onlyThoseInTheAlbumAreTakenOutOfIt() {
        val red = List(3) { c.add(caption = "red") }
        val trip = album("Trip", red.take(1))
        val page = page()
        page.type("red")
        page.select(true)
        page.selectAll(4)
        assertTrue(page.inPlace(page.chosen()).isEmpty(), "held to nothing")
        page.choosePlace(trip.toHex())
        assertEquals(listOf(red[0].key), page.inPlace(page.chosen()))
        c.vault.removeFromAlbum(trip, listOf(red[0].id))
        assertEquals(setOf(red[1].key, red[2].key), page.chosen().toSet())
    }

    @Test
    fun endingItANewSearchAndALockLetGoOfAll() {
        val red = List(2) { c.add(caption = "red") }
        val trip = album("Trip", red)
        val page = page()
        page.type("red")
        page.select(true)
        page.choose(red[0])
        page.type("else")
        page.select(false)
        page.select(true)
        assertTrue(page.chosen().isEmpty(), "Done")
        page.type("red")
        page.choose(red[0])
        page.type("else")
        page.startIn(trip.toHex(), null)
        assertFalse(page.selecting)
        assertTrue(page.chosen().isEmpty() && !page.isChosen(red[0].key), "a search from an album starts with nothing")
        page.type("red")
        page.select(true)
        page.choose(red[1])
        c.vault.lock()
        assertTrue(page.chosen().isEmpty(), "in the lock itself")
        page.close(locked = true)
        assertFalse(page.isChosen(red[1].key))
        // The next open vault has a page of its own.
        c.reopen()
        assertTrue(page().chosen().isEmpty())
    }

    // ---- What the bar's actions reach (Owner, 2026-12-30) ----

    /** Two on the page, one chosen under other words, one chosen and let go of, one taken out of the person, one never chosen. */
    private class Mixed(val page: IphoneSearch, val chosen: List<ItemV2>, val others: List<ItemV2>)

    private fun mixed(type: Long = ItemV2.MEDIA_PHOTO): Mixed {
        fun made(word: String) = c.add(type, name = "$word.pdf", caption = word)
        val red = List(5) { made("red") }
        val blue = List(2) { made("blue") }
        val hold = Hold()
        val nina = OpenAlbum.Person(PersonShown(emptyList(), SmartPerson("Nina", emptyList()), red.map { it.id }), key = "person:1")
        val page = page().also { it.hold = hold }
        page.type("blue")
        page.select(true)
        page.choose(blue[0])
        hold.open = nina
        page.type("red")
        page.choose(red[0], red[1], red[2], red[3])
        page.choose(red[2])
        hold.open = nina.without(setOf(red[3].id))
        return Mixed(page, listOf(red[0], red[1], blue[0]), listOf(red[2], red[3], red[4], blue[1]))
    }

    private fun ids(items: Collection<ItemV2>) = items.map { it.id }.toSet()

    @Test
    fun deleteReachesExactlyWhatIsChosen() {
        val m = mixed()
        assertEquals("1 of them is not on this page.", m.page.notOnPage(m.page.chosen(), 4))
        c.vault.moveToRecentlyDeleted(itemsUnder(c.vault, m.page.chosen()).map { it.id }, c.ms)
        assertEquals(ids(m.chosen), ids(c.vault.recentlyDeleted))
        assertEquals(ids(m.others), ids(c.vault.items))
    }

    @Test
    fun shareReachesExactlyWhatIsChosen() {
        val m = mixed()
        val shared = itemsUnder(c.vault, m.page.chosen())
        assertEquals(ids(m.chosen), ids(shared))
        assertEquals(m.chosen.size, shared.size, "none twice")
        c.vault.moveToRecentlyDeleted(listOf(m.chosen[2].id), c.ms)
        assertEquals(ids(m.chosen.take(2)), ids(itemsUnder(c.vault, m.page.chosen())))
        assertNull(m.page.notOnPage(m.page.chosen(), 4), "the one elsewhere has gone")
    }

    @Test
    fun moveReachesExactlyWhatIsChosen() {
        val m = mixed(ItemV2.MEDIA_FILE)
        assertTrue(m.page.allFiles(m.page.chosen()))
        val folder = c.vault.createAlbum("Bills", c.ms, forFiles = true).id
        val index = IphoneItemIndex(c.vault)
        c.vault.addToAlbum(folder, m.page.chosen().mapNotNull { index.get(it)?.id })
        assertEquals(ids(m.chosen), ids(c.vault.items.filter { folder in it.albumIds }))
    }

    @Test
    fun theLineIsSaidOnlyWhereSomeAreElsewhere() {
        val red = List(4) { c.add(caption = "red") }
        val page = page()
        page.type("red")
        page.select(true)
        page.selectAll(4)
        assertNull(page.notOnPage(page.chosen(), 4))
        page.toggle(red[0].key)
        page.type("else")
        assertEquals("3 of them are not on this page.", page.notOnPage(page.chosen(), 4))
    }
}
