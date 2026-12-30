package com.cairnlabs.core.find

import androidx.compose.runtime.State
import com.cairnlabs.core.backup.auto.CloudVault
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.gallery.MonthRange
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.smart.face.PersonShown
import com.cairnlabs.core.smart.photo.MeaningHits
import java.lang.reflect.Modifier
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What Search holds after it closes, what coming back to it keeps, and a hold that goes away (fifth review, 2026-12-29). */
class IphoneSearchCloseTest {
    private lateinit var c: CloudVault
    private var known: List<OpenAlbum.Smart> = emptyList()
    private var best: List<ItemV2> = emptyList()
    private var less: List<ItemV2> = emptyList()

    /** Off: the answers wait here until [answer]. */
    private var atOnce = true
    private val waiting = ArrayList<() -> Unit>()
    private var asked = 0

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        c = CloudVault()
    }

    @AfterTest
    fun tearDown() {
        ItemSearch.meaning = null
        ItemSearch.noteText = null
        if (!c.vault.isLocked) c.vault.lock()
    }

    private fun page() = IphoneSearch(
        vault = c.vault,
        audioLabel = { it.originalName },
        fitting = { terms -> known.filter { of -> terms.all { it in of.name.lowercase() } } },
        toTap = { known },
        features = { mapOf(SearchKind.THINGS to 0) },
        anySmartOn = { true },
        later = { _, block -> block() },
        meaning = { terms, done ->
            asked++
            val reply = {
                ItemSearch.meaning = MeaningHits(terms, best.map { it.id }, less.map { it.id })
                done()
            }
            if (atOnce) reply() else waiting += reply
        },
        noteText = { _, done -> done(null) },
        is24Hour = { true },
    )

    private fun answer() = waiting.toList().also { waiting.clear() }.forEach { it() }

    private val ItemV2.key: String get() = id.toHex()

    private fun album(name: String, items: List<ItemV2>): ObjectId =
        c.vault.createAlbum(name, c.ms).id.also { id -> c.vault.addToAlbum(id, items.map { it.id }) }

    /** The fields of [of] that still hold something of the vault or of what was typed. */
    private fun left(of: Any): List<String> = of.javaClass.declaredFields.filter { !Modifier.isStatic(it.modifiers) }.flatMap { field ->
        field.isAccessible = true
        val held = field.get(of).let { if (it is State<*>) it.value else it }
        when (held) {
            null, is Function<*>, is UnlockedVaultV2, is Boolean, is Number, is Enum<*>, is MonthRange -> emptyList()
            is String -> if (held.isEmpty()) emptyList() else listOf(field.name)
            is Collection<*> -> if (held.isEmpty()) emptyList() else listOf(field.name)
            is Map<*, *> -> if (held.isEmpty()) emptyList() else listOf(field.name)
            is IphoneItemIndex -> left(held).map { "${field.name}.$it" }
            else -> listOf(field.name)
        }
    }

    /** A page with words typed, everything found, a person held to, and some of it chosen, over what was found before it. */
    private fun fullPage(): IphoneSearch {
        val red = List(5) { c.add(caption = "red") }
        ItemSearch.meaning = MeaningHits(listOf("dog"), listOf(red[0].id))
        ItemSearch.noteText = MeaningHits(listOf("dog"), listOf(red[1].id))
        best = red.take(2)
        val nina = OpenAlbum.Person(PersonShown(emptyList(), SmartPerson("Red Nina", emptyList()), red.map { it.id }), key = "person:1")
        known = listOf(nina)
        val page = page()
        page.hold = object : IphoneSearchHold {
            override var open: OpenAlbum.Smart? = nina
            override fun hold(of: OpenAlbum.Smart?) {
                open = of
            }
        }
        page.type("red")
        page.select(true)
        page.selectAll(4)
        page.dragStart(red[0].key)
        assertNotNull(page.item(red[0].key))
        assertTrue(page.chosenKeys(4).isNotEmpty() && page.start.people.isNotEmpty())
        assertTrue(left(page).size > 5, "the test sees what is held")
        return page
    }

    @Test
    fun afterALockTheSearchHoldsNoWordsAndNoItems() {
        val page = fullPage()
        c.vault.lock()
        page.close(locked = true)
        assertEquals(emptyList(), left(page))
        assertNull(ItemSearch.meaning)
    }

    @Test
    fun afterItsPageHasGoneItHoldsNothingEither() {
        val page = fullPage()
        page.close()
        assertEquals(emptyList(), left(page))
        assertEquals(listOf("dog"), ItemSearch.meaning?.terms, "what was found before it stands again")
        assertEquals(listOf("dog"), ItemSearch.noteText?.terms)
    }

    /** What was there before is kept only until the answer still on its way has given way to it. */
    @Test
    fun aLateAnswerIsTheLastThingItWaitsFor() {
        val page = fullPage()
        atOnce = false
        page.type("blue")
        page.type("green")
        page.close()
        answer()
        assertEquals(listOf("dog"), ItemSearch.meaning?.terms)
        assertEquals(listOf("dog"), ItemSearch.noteText?.terms)
        assertEquals(emptyList(), left(page))
        c.vault.lock()

        // And after a lock not even that long.
        c.reopen()
        val other = fullPage()
        other.type("blue")
        other.close(locked = true)
        assertEquals(emptyList(), left(other))
        answer()
        assertNull(ItemSearch.meaning)
    }

    /** The Photos tab may have dropped what was found meanwhile: it is asked again, and nothing the owner did is undone. */
    @Test
    fun comingBackAsksAgainAndKeepsSeeAllTheLessLikelyAndTheChoice() {
        best = List(3) { c.add() }
        less = List(2) { c.add() }
        val page = page()
        page.type("dog")
        page.showLessLikely()
        page.select(true)
        page.toggle(best[1].key)
        page.toggle(less[0].key)
        val drawn = page.everyPhoto(4)
        val chosen = page.chosenKeys(4)
        assertEquals(5, drawn.size)
        assertEquals(2, chosen.size)

        ItemSearch.meaning = null
        atOnce = false
        page.resume()
        assertEquals(2, asked)
        assertEquals(SearchGroup.OBJECTS.key, page.all, "See All stays while it is asked")
        assertTrue(page.pending, "it is being looked for again")
        answer()
        assertFalse(page.pending)
        assertEquals("dog", page.query)
        assertEquals(SearchGroup.OBJECTS.key, page.all)
        assertEquals(drawn, page.everyPhoto(4))
        assertTrue(page.selecting)
        assertEquals(chosen, page.chosenKeys(4))

        page.resume()
        assertEquals(2, asked, "asked only when it was dropped")
    }

    /** An answer to what was asked on coming back never replaces one to newer words. */
    @Test
    fun newWordsStillWinOverWhatWasAskedAgain() {
        best = List(2) { c.add() }
        val page = page()
        page.type("dog")
        ItemSearch.meaning = null
        atOnce = false
        page.resume()
        page.type("cat")
        waiting.removeAt(0).invoke()
        assertTrue(page.pending, "the newer words are not answered yet")
        answer()
        assertFalse(page.pending)
    }

    @Test
    fun choosingEndsWhenTheAlbumItWasInIsGone() {
        val red = List(4) { c.add(caption = "red") }
        val trip = album("Trip", red.take(2))
        val page = page()
        page.type("red")
        page.choosePlace(trip.toHex())
        page.select(true)
        page.selectAll(4)
        page.refresh()
        assertTrue(page.selecting, "while it is there nothing changes")
        assertEquals(2, page.chosenKeys(4).size)

        c.vault.deleteAlbum(trip)
        page.refresh()
        assertFalse(page.selecting)
        assertTrue(page.chosenKeys(4).isEmpty())
        assertNull(page.placeName)
        assertFalse(page.narrowed)
        assertEquals(4, page.everyPhoto(4).size)
        assertEquals("red", page.query, "only the hold goes, not the words")

        // Choosing in the whole vault is nobody's hold.
        page.select(true)
        page.refresh()
        assertTrue(page.selecting)
    }

    @Test
    fun choosingEndsWhenThePersonItWasInIsGone() {
        val red = List(4) { c.add(caption = "red") }
        val nina = OpenAlbum.Person(PersonShown(emptyList(), SmartPerson("Nina", emptyList()), red.take(2).map { it.id }), key = "person:1")
        val hold = object : IphoneSearchHold {
            override var open: OpenAlbum.Smart? = null
            override fun hold(of: OpenAlbum.Smart?) {
                open = of
            }
        }
        val page = page().also { it.hold = hold }
        page.startIn(null, nina)
        page.type("red")
        page.select(true)
        page.selectAll(4)
        hold.open = nina.without(setOf(red[0].id))
        page.refresh()
        assertTrue(page.selecting, "one photo taken out of theirs is not the end of them")
        assertEquals(1, page.chosenKeys(4).size)

        hold.open = null
        page.refresh()
        assertFalse(page.selecting)
        assertTrue(page.chosenKeys(4).isEmpty())
        assertNull(page.placeName)
        assertEquals(4, page.everyPhoto(4).size)

        // Let go of by the owner, it is over: no later reading ends a choice for it.
        page.startIn(null, nina)
        page.type("red")
        page.choosePlace(null)
        page.select(true)
        page.refresh()
        assertTrue(page.selecting)
    }
}
