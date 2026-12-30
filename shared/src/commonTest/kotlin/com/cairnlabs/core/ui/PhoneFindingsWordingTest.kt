package com.cairnlabs.core.ui

import androidx.compose.ui.unit.dp
import com.cairnlabs.core.protection.DecoyStatus
import com.cairnlabs.core.protection.DuressSetupFlow
import com.cairnlabs.core.protection.DuressStatus
import com.cairnlabs.core.protection.ProtectionModel
import com.cairnlabs.core.protection.duressWording
import com.cairnlabs.core.unlock.UnlockKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P21.11 F5: words the S25 checks found stale or wrong. */
class PhoneFindingsWordingTest {

    /** P21.18 F10: "The 1 page of this scan are held" was said of a one-page scan. */
    @Test
    fun theDiscardQuestionReadsRightForOnePageAndForMore() {
        assertEquals("Discard 1 page?", discardScanTitle(1))
        assertEquals("Discard 3 pages?", discardScanTitle(3))
        assertEquals(
            "It hasn't been saved. Nothing goes to the gallery either way.",
            discardScanText(1),
        )
        assertEquals(
            "They haven't been saved. Nothing goes to the gallery either way.",
            discardScanText(3),
        )
    }

    @Test
    // P25.1: the line sits on the Unlock and lock page itself, under the switch it names, so it says "above".
    fun theShuffleKeypadHelpPointsAtTheSwitchAbove() {
        val help = ProtectionModel.INVISIBLE_PATTERN_HELP
        assertTrue("above" in help && VaultGroup.LOCK.title !in help, help)
        assertFalse("Unlocking" in help, help)
    }

    @Test
    fun theDecoysSkipQuestionNamesItsSettings() {
        val text = decoySkipWordsText("pattern")
        assertTrue("in the decoy's settings, under ${menuTitle(VaultGroup.BACKUP)}." in text, text)
        assertFalse("Vault tab" in text, text)
        assertTrue("forgotten decoy pattern" in text && "Your main vault is not affected." in text, text)
    }

    @Test
    fun aPatternVaultSaysDuressPattern() {
        val kind = UnlockKind.PATTERN
        assertEquals("Duress pattern", ProtectionModel(DecoyStatus.ON, DuressStatus.OFF, kind).duressTitle)
        val said = duressPoints(kind).map { it.detail } + decoyDeleteText(duressOn = true, kind = kind) +
            duressWording(DuressSetupFlow.Help.TITLE, kind)
        for (line in said) assertFalse("duress PIN" in line, line)
        assertTrue("Entered again, the duress pattern only opens the decoy." in duressPoints(kind)[1].detail)
        assertTrue(", and the duress pattern with it" in decoyDeleteText(duressOn = true, kind = kind))
        assertEquals("A duress pattern", duressWording(DuressSetupFlow.Help.TITLE, kind))
    }

    @Test
    fun aPinVaultAndAnUnknownKindReadAsBefore() {
        for (kind in listOf(UnlockKind.PIN, null)) {
            assertEquals("Duress PIN", ProtectionModel(DecoyStatus.ON, DuressStatus.OFF, kind).duressTitle)
            assertEquals(
                listOf(DuressSetupFlow.Help.WHAT, DuressSetupFlow.Help.AFTER, DuressSetupFlow.Help.CANT_REACH),
                duressPoints(kind).map { it.detail },
            )
        }
    }
    // ---- F24, F26: the fresh-install findings ----------------------------------------------

    @Test
    fun theSkipQuestionSaysWhereTheWordsCanBeSavedLater() {
        val text = RecoveryWordsText.SKIP_BODY
        assertTrue("Settings › ${menuTitle(VaultGroup.BACKUP)}." in text, text)
        assertFalse("Vault tab" in text, text)
    }

    @Test
    fun restoreAndEraseSayRecoveryWords() {
        val said = com.cairnlabs.core.backup.RestoreError.entries.map { restoreErrorText(it, 0, 0) } +
            autoWipeConfirmText(20) + RecoveryWordsText.body("PIN")
        for (line in said) assertFalse("phrase" in line.lowercase(), line)
    }

    @Test
    fun theButtonsStayAtTheBottomOnAnUprightPhoneAtOrdinaryTextSizes() {
        assertTrue(pinsActions(1f, 750.dp))
        assertTrue(pinsActions(1.15f, 750.dp))
        assertFalse(pinsActions(1.3f, 750.dp), "large text: the buttons scroll with the page")
        assertFalse(pinsActions(1f, 360.dp), "on its side")
    }
}
