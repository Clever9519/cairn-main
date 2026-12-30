package com.cairnlabs.core.ui

import com.cairnlabs.core.SmartPause
import com.cairnlabs.core.format.v2.SmartPlace
import com.cairnlabs.core.smart.ModelDownload
import com.cairnlabs.core.smart.ModelDownload.State
import com.cairnlabs.core.smart.SmartProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Smart features page's rows, progress card, sheet and delete question (docs/SMART_SCREENS_SPEC.md). */
class SmartFeaturesPageTest {
    private fun read(done: Int, total: Int, running: Boolean = false, failed: Int = 0, notHere: Int = 0, noModel: Boolean = false, notSaved: Boolean = false) =
        SmartProgress(1L, done, total, running, failed, notHere, noModel, notSaved)

    private fun row(
        progress: SmartProgress? = null,
        on: Boolean = true,
        download: ModelDownload? = null,
        saved: Int = 0,
        kind: SmartRowKind = SmartRowKind.TEXT,
    ) = SmartRow(kind, on, progress, download, saved)

    private fun model(state: State, done: Long = 0L) = ModelDownload(state, done, 87_000_000L)

    private fun line(row: SmartRow, pause: SmartPause? = null, reading: Boolean = false) = rowState(row, pause, reading).line

    @Test
    fun offSaysTheDownloadOrWhatIsKept() {
        assertEquals("Off · 16 MB download", line(row(on = false, download = model(State.MISSING))))
        assertEquals("Off · 400 already read", line(row(on = false, saved = 400)))
        assertEquals("Off · 1 already read", line(row(on = false, saved = 1, download = model(State.MISSING))), "saved wins")
        assertEquals("Off", line(row(on = false, download = ModelDownload.READY)))
        assertEquals("Off", line(row(on = false, kind = SmartRowKind.COLOURS)))
    }

    @Test
    fun aModelNotHereShowsItsDownload() {
        fun state(d: ModelDownload) = rowState(row(download = d), null, false)
        assertEquals(RowState("Downloading, 43 of 87 MB", bar = 43f / 87f), state(model(State.DOWNLOADING, 43_000_000L)))
        assertEquals(RowState("Stopped at 43 MB. Try again", Tone.WARN, action = "Try again", tapLine = true), state(model(State.FAILED, 43_000_000L)))
        assertEquals(RowState("Stopped. Try again", Tone.WARN, action = "Try again", tapLine = true), state(model(State.FAILED)))
        assertEquals(RowState("Waiting to download"), state(model(State.QUEUED)))
        assertEquals(RowState("Not downloaded yet", Tone.WARN, action = "Download 87 MB"), state(model(State.MISSING)))
        assertEquals(RowState("Download stopped at 43 MB", Tone.WARN, action = "Download 44 MB"), state(model(State.MISSING, 43_000_000L)))
    }

    @Test
    fun readingPausedReadyAndWhatCouldNotBeRead() {
        assertEquals("Reading, 88 left", line(row(read(312, 400, running = true))))
        assertEquals("Reading, 1 left", line(row(read(399, 400)), reading = true))
        assertEquals("312 of 400 ready. The rest are read while Cairn is open.", line(row(read(312, 400))))
        assertEquals("Paused while your phone cools down", line(row(read(312, 400)), SmartPause.HOT))
        assertEquals("Paused while the battery is low", line(row(read(312, 400)), SmartPause.BATTERY_LOW))
        assertEquals("receipt, sign, ID card", line(row(read(400, 400)), SmartPause.HOT))
        assertEquals("beach, dog, food", line(row(read(0, 0), kind = SmartRowKind.THINGS)))
        assertEquals("find photos by name", line(row(read(2, 2), kind = SmartRowKind.PEOPLE)))
        assertEquals("blue, red", line(row(read(2, 2), kind = SmartRowKind.COLOURS)))
        assertEquals("Reading, 4,306 left", line(row(read(0, 4_306, running = true))))
        assertEquals("Ready · English", line(row(read(3, 3), kind = SmartRowKind.SPEECH)))
        assertEquals("388 of 400 ready. 8 could not be read, 4 are not on this phone", line(row(read(388, 400, failed = 8, notHere = 4))))
        assertEquals("4 of 5 ready. 1 is not on this phone", line(row(read(4, 5, notHere = 1))))
        assertEquals("4 of 5 ready. 1 could not be read", line(row(read(4, 5, failed = 1))))
        assertEquals("Could not save. Check your phone's free space", line(row(read(1, 5, notSaved = true)), reading = true))
        assertEquals(SmartText.NOT_STARTED, line(row(read(0, 5, noModel = true))))
        assertEquals("On", line(row()))
        assertEquals("Waiting to be read", line(row(), reading = true))
    }

    @Test
    fun theCardShowsOnlyWhileSomethingIsReallyReadOrDownloaded() {
        val rows = listOf(row(read(312, 400)), row(read(3, 3), kind = SmartRowKind.SPEECH))
        assertNull(readingCard(rows, null, reading = false), "nothing runs")
        assertNull(readingCard(rows, SmartPause.HOT, reading = true), "paused")
        assertNull(readingCard(listOf(row(read(1, 5, running = true), on = false)), null, reading = true), "nothing is on")
        assertNull(readingCard(listOf(row(download = model(State.FAILED))), null, reading = false))
        assertEquals(ReadingCard("Reading your photos", "312 of 400", 0.78f), readingCard(rows, null, reading = true))
    }

    @Test
    fun theScreenIsKeptOnOnlyWithTheSwitchThePageAndReading() {
        val card = ReadingCard("Reading your photos", null, null)
        assertTrue(keepsScreenOn(showing = true, switchOn = true, card = card))
        assertFalse(keepsScreenOn(showing = false, switchOn = true, card = card), "leaving the page")
        assertFalse(keepsScreenOn(showing = true, switchOn = false, card = card), "the switch is off each time the page opens")
        assertFalse(keepsScreenOn(showing = true, switchOn = true, card = null), "nothing is read, or it is paused")
    }

    @Test
    fun recordingsAreNeverAddedToPhotos() {
        val photos = row(read(312, 400))
        val speech = row(read(2, 9), kind = SmartRowKind.SPEECH)
        assertEquals("312 of 400", readingCard(listOf(photos, speech), null, true)?.count)
        val left = readingCard(listOf(row(read(400, 400)), speech), null, true)
        assertEquals("Reading your recordings" to "2 of 9", left?.title to left?.count)
        assertEquals("Reading your recordings", readingCard(listOf(row(kind = SmartRowKind.SPEECH)), null, true)?.title)
        val coming = readingCard(listOf(row(download = model(State.DOWNLOADING, 43_000_000L))), null, false)
        assertNotNull(coming)
        assertEquals("Downloading models" to "43 of 87 MB", coming.title to coming.count)
    }

    @Test
    fun theSheetSaysReadyLanguageAndDownload() {
        assertEquals(
            listOf("Ready" to "312 of 400", "Language" to "English", "Download" to "16 MB, on this phone"),
            sheetRows(row(read(312, 400), download = ModelDownload.READY, saved = 312)),
        )
        assertEquals(listOf("Saved" to "400", "Download" to "None needed"), sheetRows(row(on = false, saved = 400, kind = SmartRowKind.COLOURS)))
    }

    @Test
    fun deletingAsksFirstAndPeoplesNamesGoToo() {
        assertEquals("Delete what was found?", DELETE_QUESTION)
        assertEquals("Text in photos and PDFs turns off. Turning it on reads everything again. Your photos and recordings stay.", deleteText(SmartRowKind.TEXT))
        assertEquals("People turns off. Turning it on reads everything again. Your photos and recordings stay. Names are deleted too.", deleteText(SmartRowKind.PEOPLE))
    }

    @Test
    fun theSentencesOfEachSheet() {
        assertEquals(
            listOf(
                "Finds photos, PDFs and scans by their words.",
                "Finds photos by what is in them, and sorts them into Categories.",
                "Groups photos by person, to find by name.",
                "Turns recordings into text you can search.",
                "Finds photos by their main colours.",
            ),
            pageOrder(SmartRowKind.entries.map { row(kind = it) }).map { it.kind.about },
        )
        assertEquals(
            listOf("Text in photos and PDFs", "Objects in photos", "People", "Speech to text", "Colours"),
            pageOrder(SmartRowKind.entries.map { row(kind = it) }).map { it.kind.title },
        )
        assertEquals("When off, search ignores it. What was read is kept.", OFF_KEEPS)
    }

    @Test
    fun theCardOnTopSaysPausedOrAllReadAndOnlyReadingHasTheSwitch() {
        val part = listOf(row(read(4_241, 4_306)))
        assertEquals(TopCard(ReadingCard("Reading your photos", "4,241 of 4,306", 4_241f / 4_306f), keepOn = true), topCard(part, null, true))
        assertEquals("Paused, battery is low", topCard(part, SmartPause.BATTERY_LOW, false)?.card?.title)
        assertEquals("Paused, phone is hot" to false, topCard(part, SmartPause.HOT, false)?.let { it.card.title to it.keepOn })
        val done = listOf(row(read(4_306, 4_306)))
        assertEquals(TopCard(ReadingCard("All your photos are ready", "4,306 of 4,306", 1f), keepOn = false), topCard(done, null, false))
        assertNull(topCard(part, null, false), "not running, not all read")
        assertNull(topCard(listOf(row(read(4, 5, failed = 1))), null, false))
        assertNull(topCard(listOf(row(read(4, 4), on = false)), null, false), "nothing is on")
        assertNull(topCard(listOf(row(read(3, 3), kind = SmartRowKind.SPEECH)), null, false), "no photo was read")
    }

    @Test
    fun whereTheyShowInFewWords() {
        assertEquals("Photos and search", whereLine(SmartPlace.entries.toSet()))
        assertEquals("Photos only", whereLine(setOf(SmartPlace.PEOPLE_IN_PHOTOS)))
        assertEquals("Search only", whereLine(setOf(SmartPlace.CATEGORIES_IN_SEARCH)))
        assertEquals("Hidden", whereLine(emptySet()))
    }

    @Test
    fun countsReadInTheSingularAndPlural() {
        assertEquals("1 person" to "12 people", peopleCount(1) to peopleCount(12))
        assertEquals("1 group" to "6 groups", groupCount(1) to groupCount(6))
        assertEquals("1 category" to "6 categories", categoriesCount(1) to categoriesCount(6))
    }
}
