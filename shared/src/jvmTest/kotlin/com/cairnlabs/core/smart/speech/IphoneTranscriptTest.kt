package com.cairnlabs.core.smart.speech

import com.cairnlabs.core.ui.SPEECH_NONE_TITLE
import com.cairnlabs.core.ui.SPEECH_OFF_ACTION
import com.cairnlabs.core.ui.SPEECH_WRITING_TITLE
import com.cairnlabs.core.ui.TRANSCRIPT_COPY_FAILED
import com.cairnlabs.core.ui.TRANSCRIPT_FAILED
import com.cairnlabs.core.ui.TRANSCRIPT_LOADING
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The iPhone's spoken words beside the player: every state, the line being said, a tap, copying, and the lock. */
class IphoneTranscriptTest {
    private var answer: ((TranscriptShown?) -> Unit)? = null
    private var speech = true
    private var vaultOpen = true
    private var copied = ""
    private var said: String? = "Text copied."

    private val page = IphoneTranscript(
        load = { answer = it },
        copy = { text, done ->
            copied = text
            done(said)
        },
        speechOn = { speech },
        vaultOpen = { vaultOpen },
    )

    private val lines = listOf(TranscriptLine(1_000, 2_000, "one"), TranscriptLine(65_000, 66_000, "two"))

    private fun got(shown: TranscriptShown?) {
        page.reload()
        answer!!.invoke(shown)
    }

    @Test
    fun everyStateWithoutLines() {
        assertEquals(TRANSCRIPT_LOADING, page.card?.text)
        got(TranscriptShown(emptyList(), read = false))
        assertEquals(SPEECH_WRITING_TITLE, page.card?.title)
        assertTrue(page.waiting)
        speech = false
        assertEquals(SPEECH_OFF_ACTION, page.card?.action)
        assertFalse(page.waiting)
        got(TranscriptShown(emptyList(), read = true))
        assertEquals(SPEECH_NONE_TITLE, page.card?.title)
        got(null)
        assertEquals(TRANSCRIPT_FAILED, page.card?.text)
    }

    @Test
    fun linesWithTimesTheOneBeingSaidAndATap() {
        got(TranscriptShown(lines, read = true))
        assertNull(page.card)
        assertEquals(listOf("0:01", "1:05"), page.lines.map { it.time })
        assertEquals(-1, page.current(500))
        assertEquals(0, page.current(64_999))
        assertEquals(1, page.current(70_000))
        page.scrolledByHand()
        assertFalse(page.follows)
        assertEquals(65_000, page.playFrom(1))
        assertTrue(page.follows)
        assertEquals(-1, page.playFrom(7))
    }

    @Test
    fun copyOneOrAll() {
        got(TranscriptShown(lines, read = true))
        page.copyLine(1)
        assertEquals("two", copied)
        assertEquals("Text copied.", page.notice)
        page.copyAll()
        assertEquals("one\ntwo", copied)
        said = com.cairnlabs.core.COPY_PDF_TEXT_FAILED
        page.copyAll()
        assertEquals(TRANSCRIPT_COPY_FAILED, page.notice)
    }

    @Test
    fun aLockDropsTheWordsAndALateAnswerIsNotTaken() {
        got(TranscriptShown(lines, read = true))
        page.reload()
        vaultOpen = false
        page.close()
        answer!!.invoke(TranscriptShown(lines, read = true))
        assertTrue(page.lines.isEmpty())
        page.copyAll()
        assertEquals("", copied)
    }
}
