package com.cairnlabs.core.ui

import com.cairnlabs.core.setup.SetupError
import com.cairnlabs.core.unlock.RepairError
import com.cairnlabs.core.unlock.RepairReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.9: the first-run screens' words, now in one file for both apps (FirstRunWords.kt). Android's say exactly what
 * they said before the move; the iPhone's buttons and short titles take Apple's title case from one function (D13).
 */
class FirstRunWordsTest {

    @Test
    fun theIphoneWritesButtonsInTitleCase() {
        assertEquals("Create My Vault", iphoneCase(WELCOME_LAST))
        assertEquals("I Already Have a Backup", iphoneCase(HAVE_A_BACKUP))
        assertEquals("Keep Them in the App", iphoneCase(SpareKeyText.KEEP))
        assertEquals("Remove From This Phone", iphoneCase(SpareKeyText.REMOVE))
        assertEquals("I've Written Them Down", iphoneCase(RecoveryWordsText.WROTE_DOWN))
        assertEquals("Skip for Now", iphoneCase(SpareKeyText.SKIP_CONFIRM))
        assertEquals("Use This Anyway", iphoneCase(USE_ANYWAY))
        assertEquals("Leave Them Out and Continue", iphoneCase(repairConsentButton(2)))
        assertEquals("Choose a PIN for This Phone", iphoneCase("Choose a PIN for this phone"))
        assertEquals("Turn On Face ID", iphoneCase("Turn on Face ID"))
        assertEquals("Where's Your Backup?", iphoneCase(RESTORE_WHERE.lowercase()))
    }

    @Test
    fun sentencesAndCapitalsAreLeftAlone() {
        assertEquals(WELCOME_1_TITLE, iphoneCase(WELCOME_1_TITLE))
        assertEquals(SpareKeyText.SKIP_TITLE, iphoneCase(SpareKeyText.SKIP_TITLE))
        assertEquals("Forgot PIN?", iphoneCase("Forgot PIN?"))
        assertEquals(".vault", iphoneCase(".vault"))
    }

    /** The words named in P33.9 are the ones Android's screens had inline. */
    @Test
    fun androidsWordsAreUnchanged() {
        assertEquals("Use your recovery words", KEY_GONE_TITLE)
        assertTrue(KEY_GONE_BODY.startsWith("This phone's secure key for the vault is gone"))
        assertEquals("Reset with your recovery words", repairTitle(RepairReason.FORGOT))
        assertEquals("Repair with your recovery words", repairTitle(RepairReason.ROLLBACK))
        assertEquals("Re-sealing your key", repairWorkingTitle(RepairReason.FORGOT))
        assertEquals("1 item cannot be opened", repairConsentTitle(1))
        assertEquals("Leave it out and continue", repairConsentButton(1))
        assertEquals("The phone's secure hardware is busy. Try again in a moment.", setupFailedText(SetupError.KEYSTORE_BUSY))
        assertEquals("Something went wrong. Nothing was changed, and trying again is safe.", repairFailedText(RepairError.FAILED, false))
        assertTrue(repairFailedText(RepairError.UNREPAIRABLE, true).startsWith("These words do not open the vault"))
        assertEquals("Create my vault", valuePrimaryLabel(2))
        assertEquals("Next", valuePrimaryLabel(0))
        assertEquals("Works in flight mode · No internet needed", VALUE_PAGES[2].proof)
        assertEquals("3 of 10 items, each one checked.", restoringCount(3, 10))
        assertEquals("Making your key", CREATING_TASKS.first())
    }

    @Test
    fun theIphoneNamesItsOwnParts() {
        assertTrue(IphoneFirstRunWords.CREATING_TASKS.any { "Secure Enclave" in it })
        assertTrue("Face ID & Passcode" in IphoneFirstRunWords.NO_PASSCODE_BODY)
        assertTrue("Airplane Mode" in IphoneFirstRunWords.WELCOME_3_PROOF)
        assertTrue("iCloud" in IphoneFirstRunWords.WELCOME_3_BODY)
        assertEquals("Forgot PIN?", IphoneFirstRunWords.forgot(pattern = false))
        assertEquals("Use Pattern", IphoneFirstRunWords.useOther(pattern = false))
        for (line in IphoneFirstRunWords.CREATING_TASKS + IphoneFirstRunWords.NO_PASSCODE_BODY) {
            assertFalse("fingerprint" in line.lowercase(), line)
        }
    }
}
