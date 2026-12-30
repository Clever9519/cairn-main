package com.cairnlabs.core.recovery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P19.2: the recovery words file's text (Phase 19 plan G4). The drawing itself is Android's and checked on a phone. */
class RecoveryWordsPageTest {

    private val everything = listOf(RecoveryWordsPage.FILE_NAME, RecoveryWordsPage.TITLE, RecoveryWordsPage.madeOn(2026, 11, 25)) +
        RecoveryWordsPage.NOTES

    @Test
    fun theFileAndThePageNameNoAppAndNoVault() {
        for (text in everything) {
            val lower = text.lowercase()
            for (giveaway in listOf("vault", "private vault", "cairn", "cairnlabs", "notes", "tools")) {
                assertFalse(giveaway in lower, "\"$text\" names \"$giveaway\": the file must not give the app away (P15.4)")
            }
        }
        assertEquals("Recovery words.pdf", RecoveryWordsPage.FILE_NAME)
        assertEquals("application/pdf", RecoveryWordsPage.MIME_TYPE)
    }

    @Test
    fun theNotesSayWhatTheWordsDoAndToKeepThePageApartFromTheBackups() {
        assertEquals(3, RecoveryWordsPage.NOTES.size)
        assertTrue(RecoveryWordsPage.NOTES[0].contains("forgotten pattern or PIN") && RecoveryWordsPage.NOTES[0].contains("backup"))
        assertTrue(RecoveryWordsPage.NOTES[1].contains("Anyone who has this page"))
        assertTrue(RecoveryWordsPage.NOTES[2].contains("somewhere other than where your backups are"))
    }

    @Test
    fun theDateAndTheNumbers() {
        assertEquals("Made on 25 November 2026.", RecoveryWordsPage.madeOn(2026, 11, 25))
        assertEquals("Made on 1 January 2027.", RecoveryWordsPage.madeOn(2027, 1, 1))
        assertEquals(listOf("1.", "6.", "7.", "12."), listOf(0, 5, 6, 11).map(RecoveryWordsPage::number))
    }
}
