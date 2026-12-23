package com.cairnlabs.core.ui

import com.cairnlabs.core.history.HistoryEvent
import com.cairnlabs.core.history.HistoryKind
import com.cairnlabs.core.protection.CameraWhileLocked
import com.cairnlabs.core.protection.Disguise
import com.cairnlabs.core.protection.DuressSetupFlow
import com.cairnlabs.core.recovery.WordsStep
import com.cairnlabs.core.setup.SetupStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P21.8b: what the restyled Recovery words, Unlock and lock, and Privacy and disguise pages show and say. */
class WordsLockPrivacyTest {

    private val words = List(12) { "word$it" }

    @Test
    fun hiddenWordsAreNotPutOnScreenAtAll() {
        val hidden = wordCells(words, revealed = false)
        assertEquals(12, hidden.size, "the 12 numbered cells stay")
        assertTrue(hidden.all { it == null }, "no word is drawn before Show")
        assertEquals(words, wordCells(words, revealed = true))
    }

    @Test
    fun writtenDownWaitsForTheWordsToBeShownAndForAFileToFinish() {
        assertFalse(wroteDownEnabled(revealed = false, busy = false))
        assertTrue(wroteDownEnabled(revealed = true, busy = false))
        assertFalse(wroteDownEnabled(revealed = true, busy = true))
        assertFalse(wroteDownEnabled(revealed = false, busy = true))
    }

    @Test
    fun onlyTheStepsThatShowTheWordsGoWithoutArriving() {
        for (step in WordsStep.entries) {
            assertEquals(step == WordsStep.SHOW || step == WordsStep.SAVING_FILE, wordsOnScreen(step), step.name)
        }
        for (step in SetupStep.entries) {
            val words = step == SetupStep.SHOW_PHRASE || step == SetupStep.SAVING_FILE || step == SetupStep.CONFIRM_SKIP
            assertEquals(words, setupWordsOnScreen(step), step.name)
        }
    }

    @Test
    fun theWordsConfirmsKeepTheirWords() {
        assertEquals("Remove the words from this phone?", RecoveryWordsText.REMOVE_1_TITLE)
        assertEquals("This can't be undone", RecoveryWordsText.REMOVE_2_TITLE)
        assertEquals("Remove for good", RecoveryWordsText.REMOVE_2_CONFIRM)
        assertEquals("Show the words", RecoveryWordsText.SHOW)
        assertTrue("isn't safe" in RecoveryWordsText.KEEP_NOTE)
    }

    @Test
    fun duressWaitsForTheTickAndKeepsItsHelpWordForWord() {
        assertFalse(duressCanBegin(understood = false))
        assertTrue(duressCanBegin(understood = true))
        val details = duressPoints().map { it.detail }
        assertEquals(listOf(DuressSetupFlow.Help.WHAT, DuressSetupFlow.Help.AFTER, DuressSetupFlow.Help.CANT_REACH), details)
        assertTrue("can't be undone" in DURESS_UNDERSTAND)
        assertTrue("erases this vault" in DURESS_UNDERSTAND)
    }

    @Test
    fun theDecoyExplainerSaysItsFacts() {
        val points = decoyPoints()
        assertTrue(points.any { it.detail == DECOY_INBOX_NOTE }, "open the real vault after the decoy")
        assertTrue(points.any { "own 12 words" in it.title && "leave it out" in it.detail }, "its own words; not in this vault's backups")
        assertTrue(points.any { "deleted for good" in it.detail })
        // No promise the app does not keep: nothing says backups cover a decoy.
        assertFalse(points.any { "backs up" in it.detail })
    }

    @Test
    fun deletingTheDecoySaysWhetherTheDuressPinGoesWithIt() {
        assertTrue(", and the duress PIN with it" in decoyDeleteText(duressOn = true))
        assertFalse("duress" in decoyDeleteText(duressOn = false))
        assertTrue("Nothing in this vault changes." in decoyDeleteText(duressOn = false))
    }

    @Test
    fun historyIsGroupedByDayNewestFirst() {
        val day = 86_400_000L
        val now = 20_000 * day + 15 * 3_600_000L // a day at 15:00, UTC
        val events = listOf(
            HistoryEvent(HistoryKind.UNLOCK, now - 3_600_000L),
            HistoryEvent(HistoryKind.WRONG_GUESS, now - 4 * 3_600_000L),
            HistoryEvent(HistoryKind.UNLOCK, now - day),
            HistoryEvent(HistoryKind.WRONG_GUESS, now - 5 * day),
        )
        val days = historyDays(events, now) { 0 }
        assertEquals(listOf("Today", "Yesterday"), days.take(2).map { it.label })
        assertEquals(3, days.size)
        assertEquals(events, days.flatMap { it.events }, "the order is kept")
        assertEquals(2, days[0].events.size)
        // A time zone moves the day line: 20:00 the night before in UTC is 01:30 today at +05:30.
        val late = listOf(HistoryEvent(HistoryKind.UNLOCK, 20_000 * day - 4 * 3_600_000L))
        assertEquals("Yesterday", historyDays(late, now) { 0 }.single().label)
        assertEquals("Today", historyDays(late, now) { 19_800_000 }.single().label)
    }

    @Test
    fun onlyAWrongTryWithAPhotoSaysSo() {
        assertEquals(HISTORY_PHOTO_DETAIL, historyRowDetail(HistoryKind.WRONG_GUESS, hasPhoto = true))
        assertNull(historyRowDetail(HistoryKind.WRONG_GUESS, hasPhoto = false))
        assertNull(historyRowDetail(HistoryKind.UNLOCK, hasPhoto = false))
    }

    @Test
    fun photoAfterWrongTriesOffersOffAndEveryStoredCount() {
        assertEquals(listOf(0, 1, 2, 3, 5, 10), intruderChoices())
        assertEquals(listOf("Off", "Every try", "After 2", "After 3", "After 5", "After 10"), intruderChoices().map(::intruderChipLabel))
    }

    @Test
    fun lockAfterAndTheEraseSayWhatTheyDo() {
        assertEquals("5 min", idleLabel(5))
        assertTrue("when you leave the app" in LOCK_AFTER_SHEET_BODY)
        val erase = autoWipeConfirmText(20)
        assertTrue("20 times in a row" in erase)
        assertTrue("only a backup can" in erase)
        assertEquals("Quick lockdown", LOCKDOWN_TIP_TITLE)
    }

    @Test
    fun theDisguiseButtonNamesWhatATapSwitchesTo() {
        val label = { d: Disguise -> d.fallbackLabel }
        // P26.4 (M4): one label; the button is off until another card is picked.
        assertEquals("Use this icon", disguiseApplyLabel(Disguise.DEFAULT, Disguise.DEFAULT, label))
        assertEquals("Use this icon", disguiseApplyLabel(Disguise.NOTES, Disguise.DEFAULT, label))
        assertEquals("Change to Tools?", disguiseConfirmTitle("Tools"))
        assertEquals(listOf("Cairn", "Notes", "Tools", "Files"), Disguise.entries.map { it.fallbackLabel })
    }

    @Test
    fun theDisguisesThemselvesNeverSayCairnOrVault() {
        for (d in Disguise.entries.filter { it != Disguise.DEFAULT }) {
            for (text in listOf(d.fallbackLabel, d.description)) {
                assertFalse("cairn" in text.lowercase() || "vault" in text.lowercase(), text)
            }
        }
        assertEquals("Capture", CameraWhileLocked.LABEL, "the locked camera's tile and shortcut stay neutral")
    }

    @Test
    fun everyCameraPointHasAnIcon() {
        assertEquals(CameraWhileLocked.SHEET_POINTS.size, cameraPointIcons().size)
    }
}
