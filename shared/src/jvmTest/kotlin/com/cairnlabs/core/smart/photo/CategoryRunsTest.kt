package com.cairnlabs.core.smart.photo

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.SmartCategory
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** When the categories are worked out again, which answer may be shown, and that a search goes first (review fixes 2026-12-26). */
class CategoryRunsTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun id(i: Int) = ObjectId.of(ByteArray(16).also { it[0] = i.toByte() })
    private fun ids(range: IntRange) = range.mapTo(HashSet(), ::id)

    private val vault = Any()
    private val dogs = listOf(SmartCategory("Dogs", "dog"))
    private val runs = CategoryRuns()
    private fun areNew(reading: Boolean = false, of: Any = vault, list: List<SmartCategory> = dogs) = runs.areNew(of, list, reading)
    private fun shown(of: Any = vault, list: List<SmartCategory> = dogs) = assertTrue(runs.mayShow(runs.begin(of, list), list))

    @Test
    fun onlyAChangeAsksForThemAgain() {
        runs.vectorsLoaded(ids(1..3))
        assertTrue(areNew(), "never worked out")
        shown()
        assertFalse(areNew())
        runs.vectorsLoaded(ids(1..3))
        assertFalse(areNew(), "the same photos read again")
        runs.vectorsLoaded(ids(2..4))
        assertTrue(areNew(), "as many, but others")
        shown()
        assertTrue(areNew(list = listOf(SmartCategory("Dogs", "dog", removed = listOf(id(2))))), "corrected")
        assertTrue(areNew(of = Any()), "another vault")
    }

    @Test
    fun whileReadingOnlyEveryFiftyPhotos() {
        runs.vectorsLoaded(ids(1..10))
        shown()
        runs.vectorsLoaded(ids(1..59))
        assertFalse(areNew(reading = true))
        assertTrue(areNew(reading = false), "reading ended")
        runs.vectorsLoaded(ids(1..60))
        assertTrue(areNew(reading = true))
    }

    /** Deleted, a category corrected, restored: the vectors held are the same three all along. */
    @Test
    fun aRestoredPhotoIsLookedForThoughTheVectorsAreTheSame() {
        runs.vectorsLoaded(ids(1..3))
        shown()
        val early = runs.begin(vault, dogs) // while it was deleted
        runs.forget()
        runs.vectorsLoaded(ids(1..3))
        assertTrue(areNew() && areNew(reading = true))
        assertFalse(runs.mayShow(early, dogs), "from before the restore")
        assertTrue(areNew(), "and it does not count as shown")
        shown()
        assertFalse(areNew())
    }

    /** Unlocked again, or the feature on again: worked out before the vectors were loaded, then the same ones come. */
    @Test
    fun whatWasWorkedOutFromNoVectorsNeverCountsAsUpToDate() {
        runs.vectorsLoaded(ids(1..3))
        shown()
        runs.vectorsWiped()
        assertTrue(areNew(), "wiped")
        shown()
        assertFalse(areNew(), "still none")
        runs.vectorsLoaded(ids(1..3))
        assertTrue(areNew() && areNew(reading = true))
    }

    /** The results are deleted, or the vault locked, while a run goes on: it stops, and its answer is not shown. */
    @Test
    fun aRunFromBeforeAWipeIsNotShown() {
        runs.vectorsLoaded(ids(1..3))
        val run = runs.begin(vault, dogs)
        assertTrue(runs.goesOn(run, locked = false))
        runs.vectorsWiped()
        runs.vectorsLoaded(ids(1..3))
        assertFalse(runs.mayShow(run, dogs))
        assertFalse(runs.goesOn(run, locked = false))
        assertTrue(run.stopped && areNew())
        // A load meanwhile, as in every commit of the reading, stops nothing; the change is seen after it.
        val next = runs.begin(vault, dogs)
        runs.vectorsLoaded(ids(1..4))
        assertTrue(runs.goesOn(next, locked = false) && runs.mayShow(next, dogs))
        assertTrue(areNew())
        assertFalse(runs.mayShow(runs.begin(vault, dogs), listOf(SmartCategory("Dogs", "puppy"))), "the list changed")
    }

    @Test
    fun aRunStopsAtALockAndForASearchAndIsThenNeverShown() {
        val locked = runs.begin(vault, dogs)
        assertFalse(runs.goesOn(locked, locked = true))
        assertFalse(runs.mayShow(locked, dogs))
        val run = runs.begin(vault, dogs)
        runs.searchAsked()
        runs.searchAsked()
        assertTrue(runs.searchWaiting)
        runs.searchBegins()
        assertFalse(runs.goesOn(run, locked = false), "one still waits")
        runs.searchBegins()
        assertFalse(runs.searchWaiting)
        assertFalse(runs.mayShow(run, dogs), "stopped, whatever comes after")
        assertTrue(runs.goesOn(runs.begin(vault, dogs), locked = false) && areNew())
    }

    // ---- With the search itself -----------------------------------------------------

    private val tokenizer by lazy {
        val repo = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
        ClipTokenizer(GZIPInputStream(File(repo, "testvectors/smart-models/clip_bpe.txt.gz").inputStream()).bufferedReader().readLines().drop(1))
    }

    /** Counts how often the text model runs, and says so to [onText]. */
    private inner class Encoder(var onText: (Int) -> Unit = {}) : ClipModels {
        var calls = 0
        override fun image(pixels: FloatArray) = error("no reading here")
        override fun text(tokens: List<IntArray>): List<FloatArray> {
            onText(++calls)
            return tokens.map { t -> PhotoVector.normalise(FloatArray(ClipModels.DIM) { i -> ((t[1] * 31 + i * 7) % 13 - 6).toFloat() }) }
        }
    }

    private val words = listOf("dog", "flower", "beach", "car", "tree")
    private val five = words.map { SmartCategory(it, it) }
    private fun vectors() = PhotoVectors().apply {
        load((1..3).associate { n -> id(n) to PhotoVector.encode(PhotoVector.normalise(FloatArray(ClipModels.DIM) { i -> ((n * 5 + i) % 7 - 3).toFloat() })) })
    }

    @Test
    fun categoriesStopBetweenTwoAndGoOnFromThere() {
        val encoder = Encoder()
        val search = MeaningSearch({ encoder }, { tokenizer }, vectors())
        assertNull(search.categories(five, keepGoing = { false }))
        assertEquals(0, encoder.calls, "nothing is begun")
        assertNull(search.categories(five, keepGoing = { encoder.calls < 3 }))
        assertEquals(3, encoder.calls, "the background and two categories")
        val all = assertNotNull(search.categories(five))
        assertEquals(1 + words.size, encoder.calls, "none twice")
        assertEquals(words, all.map { it.first.name })
    }

    /** The host's one thread, step by step: a search asked for during a run is next, then the run goes on and ends. */
    @Test
    fun aSearchTypedDuringARunIsAnsweredNextAndTheRunEndsAfterIt() {
        val queue = ArrayDeque<() -> Unit>()
        val encoder = Encoder()
        val search = MeaningSearch({ encoder }, { tokenizer }, vectors())
        val log = ArrayList<String>()
        runs.vectorsLoaded(ids(1..3))
        fun ask() {
            queue.addLast {
                val run = runs.begin(vault, five)
                val found = search.categories(run.list, keepGoing = { runs.goesOn(run, locked = false) })
                if (found == null) {
                    assertTrue(run.stopped && !runs.mayShow(run, five) && areNew(list = five))
                    log += "stopped"
                    ask()
                } else {
                    assertEquals(five.size, found.size)
                    if (runs.mayShow(run, five)) log += "shown"
                }
            }
        }
        fun type(text: String) {
            runs.searchAsked()
            queue.addLast {
                runs.searchBegins()
                assertNotNull(search.search(text))
                log += text
            }
        }
        encoder.onText = { if (it == 2) type("boat") else if (it == 4) { type("red car"); type("blue car") } }
        ask()
        var steps = 0
        while (queue.isNotEmpty()) {
            assertTrue(++steps < 20, "no endless asking")
            queue.removeFirst()()
        }
        assertEquals(listOf("stopped", "boat", "stopped", "red car", "blue car", "shown"), log)
        assertEquals(1 + words.size + 3, encoder.calls, "each phrase once, whatever came between")
        assertFalse(areNew(list = five))
    }
}
