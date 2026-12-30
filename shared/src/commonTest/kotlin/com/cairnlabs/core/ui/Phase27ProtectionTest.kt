package com.cairnlabs.core.ui

import com.cairnlabs.core.protection.DuressSetupFlow
import com.cairnlabs.core.unlock.UnlockKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P27.4: the duress intro, the success pages and the decoy's done page. */
class Phase27ProtectionTest {

    @Test
    fun theIntroIsThreeShortLinesAndItsHeadlineSaysErases() {
        assertEquals("A duress PIN erases this vault", DURESS_INTRO_TITLE)
        assertEquals(
            listOf("Opens the decoy, as usual", "Erases this vault at once", "Backups made before stay"),
            DURESS_INTRO_POINTS.map { it.second },
        )
    }

    @Test
    fun theRowsTextsStayExactlyAsTheyWereAndOnlyTheSheetDropsAfterwards() {
        // THREAT_MODEL T5: the rows (ProtectionModel, the points) read the same in every area.
        for (kind in listOf(null, UnlockKind.PIN, UnlockKind.PATTERN)) {
            val rows = duressPoints(kind).map { it.detail }
            assertTrue(rows[1].startsWith("Afterwards, "), "the row keeps its text")
            val sheet = duressSheetPoints(kind).map { it.detail }
            assertFalse(sheet[1].startsWith("Afterwards"), sheet[1])
            assertEquals(rows[0], sheet[0])
            assertEquals(rows[2], sheet[2])
        }
        assertEquals(
            "This vault's pattern or PIN, its 12 words, and the fingerprint if it opens this vault, open nothing. Entered again, the duress PIN only opens the decoy.",
            withoutAfterwards(DuressSetupFlow.Help.AFTER),
        )
    }

    @Test
    fun aResetNoticeGetsTheTickAndTheDoneButtonsSayWhatTheyDo() {
        assertTrue(isNewSecretNotice("Your new PIN is set."))
        assertTrue(isNewSecretNotice("Your new pattern is set. Its index was rebuilt from the photo files."))
        assertFalse(isNewSecretNotice("The vault was repaired."))
        assertEquals("Open the decoy now", OPEN_DECOY_NOW)
        assertEquals("Decoy and duress are Pro, included in your trial.", DECOY_TRIAL_NOTE)
    }
}
