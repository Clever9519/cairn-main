package com.cairnlabs.core.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.cairnlabs.core.smart.speech.TranscriptLine
import com.cairnlabs.core.smart.speech.TranscriptShown
import com.cairnlabs.core.smart.speech.TranscriptText
import com.cairnlabs.core.smart.text.PdfPageText
import com.cairnlabs.core.smart.text.PdfShownText
import com.cairnlabs.core.smart.text.PhotoTextLine
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Text you can read and copy" (docs/SMART_SCREENS_SPEC.md): the photo's marks, the PDF's pages, the recording's page. */
class TextYouCanReadTest {

    private fun near(want: Offset, got: Offset) {
        assertEquals(want.x, got.x, 0.5f)
        assertEquals(want.y, got.y, 0.5f)
    }

    @Test
    fun savedCornersLandOnTheFittedPicture() {
        val view = Size(400f, 800f)
        // A wide picture: full width, 300 high, 250 of black above.
        near(Offset(0f, 250f), textCornerOnScreen(0, 0, view, 4000, 3000, 1f, Offset.Zero))
        near(Offset(400f, 550f), textCornerOnScreen(65535, 65535, view, 4000, 3000, 1f, Offset.Zero))
        // The same picture turned upright (the viewer and the reader both see it after its EXIF turn).
        near(Offset(0f, 133.3f), textCornerOnScreen(0, 0, view, 3000, 4000, 1f, Offset.Zero))
        near(Offset(400f, 666.7f), textCornerOnScreen(65535, 65535, view, 3000, 4000, 1f, Offset.Zero))
        // A tall one has black at the sides.
        near(Offset(100f, 0f), textCornerOnScreen(0, 0, view, 100, 400, 1f, Offset.Zero))
    }

    @Test
    fun marksFollowTheZoom() {
        val view = Size(400f, 800f)
        near(Offset(200f, 400f), textCornerOnScreen(32768, 32768, view, 4000, 3000, 3f, Offset.Zero))
        near(Offset(-400f, -50f), textCornerOnScreen(0, 0, view, 4000, 3000, 3f, Offset.Zero))
        near(Offset(-370f, -90f), textCornerOnScreen(0, 0, view, 4000, 3000, 3f, Offset(30f, -40f)))
    }

    @Test
    fun aTapFindsItsLine() {
        fun box(top: Float) = listOf(Offset(10f, top), Offset(100f, top), Offset(100f, top + 20f), Offset(10f, top + 20f))
        val quads = listOf(box(0f), box(30f))
        assertEquals(0, lineAt(Offset(50f, 5f), quads, 12f))
        assertEquals(1, lineAt(Offset(50f, 45f), quads, 12f))
        assertEquals(1, lineAt(Offset(50f, 58f), quads, 12f), "just under a small line still picks it")
        assertNull(lineAt(Offset(200f, 200f), quads, 12f))
        // A slanted line is tested by its own shape, not the box around it.
        val slant = listOf(listOf(Offset(0f, 0f), Offset(100f, 80f), Offset(100f, 100f), Offset(0f, 20f)))
        assertNull(lineAt(Offset(90f, 5f), slant, 0f))
        assertEquals(0, lineAt(Offset(50f, 50f), slant, 0f))
    }

    @Test
    fun aSidewaysLineIsMarkedAndTappedWhicheverEndItStartsAt() {
        val view = Size(400f, 800f)
        // A tall thin line at the right of a 3000 x 4000 picture, its corners from its own top left: read down, then up.
        val down = intArrayOf(60000, 6000, 60000, 40000, 57000, 40000, 57000, 6000)
        val up = IntArray(8) { down[(it + 4) % 8] }
        for (c in listOf(down, up)) {
            val quad = List(4) { textCornerOnScreen(c[it * 2], c[it * 2 + 1], view, 3000, 4000, 1f, Offset.Zero) }
            assertEquals(0, lineAt(Offset(357f, 250f), listOf(quad), 0f))
            assertNull(lineAt(Offset(300f, 250f), listOf(quad), 12f))
            assertNull(lineAt(Offset(357f, 600f), listOf(quad), 12f))
        }
    }

    @Test
    fun theTextButtonOnlyForAStillPhotoWithText() {
        assertTrue(showsTextButton(chrome = true, photoShown = true, hasText = true, zoomed = false))
        assertFalse(showsTextButton(chrome = false, photoShown = true, hasText = true, zoomed = false), "bars hidden")
        assertFalse(showsTextButton(chrome = true, photoShown = false, hasText = true, zoomed = false), "a video, or not loaded")
        assertFalse(showsTextButton(chrome = true, photoShown = true, hasText = false, zoomed = false), "no text, or reading off")
        assertFalse(showsTextButton(chrome = true, photoShown = true, hasText = true, zoomed = true), "zoomed")
    }

    @Test
    fun copyAllAndCopyThisPage() {
        val photo = listOf(PhotoTextLine("TRAIN TICKET", IntArray(8)), PhotoTextLine("Fare 145.00", IntArray(8)))
        assertEquals("TRAIN TICKET\nFare 145.00", photoCopyAll(photo).text)
        val pages = listOf(PdfPageText(0, listOf("one", "two")), PdfPageText(2, listOf("three")))
        assertEquals("one\ntwo", PdfShownText.all(listOf(pages[0])).text)
        assertEquals("one\ntwo\n\nthree", PdfShownText.all(pages).text)
        val said = listOf(TranscriptLine(0, 1000, "hello"), TranscriptLine(1000, 2000, "there"))
        assertEquals("hello\nthere" to false, TranscriptText.all(said))
    }

    @Test
    fun everyPageIsListedAndTheOneMostOnScreenIsThisPage() {
        val blocks = pdfTextBlocks(listOf(PdfPageText(1, List(250) { "l$it" })), pageCount = 3)
        assertEquals(listOf(0, 1, 2), blocks.filter { it.label }.map { it.page })
        assertNull(blocks[1].lines, "a page with no text says so")
        assertEquals(3, blocks.count { it.page == 1 && it.lines != null }, "a long page is cut into parts")
        assertEquals(1, pageInFront(listOf(0 to 40, 0 to 10, 1 to 30, 1 to 400)))
        assertEquals(0, pageInFront(listOf(0 to 100, 1 to 100)))
        assertNull(pageInFront(emptyList()))
        assertEquals("Page 1 of 6", pdfPageLabel(0, 6))
    }

    @Test
    fun theTextViewKeepsItsTextForNextTimeAndAsksAgainUntilItIsRead() {
        val state = PdfTextState()
        var loads = 0
        fun show(unread: Boolean) = state.show { done -> loads++; done(listOf(PdfPageText(0, listOf("a"))), unread) }
        show(unread = true)
        state.close()
        show(unread = false)
        state.close()
        show(unread = false)
        assertEquals(2, loads)
        assertTrue(state.open && state.pages?.size == 1)
    }

    @Test
    fun followingStopsAtAScrollByHandUntilTheNextTapOrPlay() {
        val follow = TranscriptFollow()
        assertTrue(follow.following)
        follow.scrolledByHand()
        assertFalse(follow.following)
        follow.asked()
        assertTrue(follow.following)
    }

    @Test
    fun theCurrentPhraseIsKeptInView() {
        assertNull(followTarget(3, 2..5, 40, 40, 400), "on screen already")
        assertEquals(7, followTarget(8, 2..5, 40, 40, 400), "one before it stays above")
        assertEquals(8, followTarget(8, 2..5, 0, 0, 400), "not laid out yet")
        assertEquals(8, followTarget(8, 2..5, 300, 300, 400), "no room for both")
        assertEquals(0, followTarget(0, IntRange.EMPTY, 0, 900, 400), "a very long phrase goes to the top")
    }

    @Test
    fun whatStandsOnARecordingsPage() {
        val none = TranscriptShown(emptyList(), read = false)
        val silent = TranscriptShown(emptyList(), read = true)
        val said = TranscriptShown(listOf(TranscriptLine(0, 1, "a")), read = true)
        assertEquals(RecordingText.LOADING, recordingText(null, failed = false, speechOn = true))
        assertEquals(RecordingText.FAILED, recordingText(null, failed = true, speechOn = true))
        assertEquals(RecordingText.OFF, recordingText(none, failed = false, speechOn = false))
        assertEquals(RecordingText.WRITING, recordingText(none, failed = false, speechOn = true))
        assertEquals(RecordingText.NO_SPEECH, recordingText(silent, failed = false, speechOn = true))
        assertEquals(RecordingText.LINES, recordingText(said, failed = false, speechOn = false), "what was read is kept")
        assertEquals("See what was said", SPEECH_OFF_TITLE)
        assertEquals("Turn on Speech to text to read along and copy.", SPEECH_OFF_TEXT)
        assertEquals("Speech to text understands English only.", SPEECH_NONE_TEXT)
    }

    @Test
    fun aLengthInWords() {
        assertEquals("45 s", lengthInWords(45_000))
        assertEquals("3 min 20 s", lengthInWords(200_000))
        assertEquals("3 min", lengthInWords(180_000))
        assertEquals("1 h 2 min", lengthInWords(3_720_000))
    }

    private val main = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
        .resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    @Test
    fun aRecordingsPageKeepsEveryAction() {
        val audio = main.resolve("ui/AudioScreens.kt").readText()
        val menu = audio.substringAfter("val menu = listOf(").substringBefore("RecordingPage(")
        for (entry in listOf("\"Details\"", "\"Rename\"", "to favourites", "noteMenuLabel(item)", "\"Share\"", "\"Delete\"", "timerEntries(listOf(item))")) {
            assertTrue(entry in menu, entry)
        }
        val page = main.resolve("ui/RecordingPage.kt").readText()
        assertTrue("onLongClick = onCopy" in page && "CustomAccessibilityAction(PHRASE_COPY)" in page)
        assertTrue("stateDescription = PHRASE_CURRENT" in page && "liveRegion" !in page)
        assertFalse("rememberSaveable" in page)
    }

    @Test
    fun theViewersMenuNoLongerHasCopyText() {
        assertFalse("\"Copy text\"" in main.resolve("ui/ViewerScreen.kt").readText())
    }
}
