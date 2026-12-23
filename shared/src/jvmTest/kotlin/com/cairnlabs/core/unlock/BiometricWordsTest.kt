package com.cairnlabs.core.unlock

import com.cairnlabs.core.protection.FingerprintDecoyNote
import com.cairnlabs.core.protection.LockdownModel
import com.cairnlabs.core.ui.FINGERPRINT_BACK_TITLE
import com.cairnlabs.core.ui.LOCKDOWN_ACTION_LABEL
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** P33.6: Android keeps its exact words; the iPhone says Face ID (or Touch ID) everywhere the screens name it. */
class BiometricWordsTest {

    @AfterTest
    fun backToAndroid() {
        BiometricWords.now = BiometricWords.Words.FINGERPRINT
    }

    @Test
    fun androidWordsAreUnchanged() {
        assertEquals(
            "Fingerprint unlock was turned off because the phone's fingerprints or screen lock changed.",
            FINGERPRINT_CHANGED,
        )
        assertEquals("Turn fingerprint unlock back on?", FINGERPRINT_BACK_TITLE)
        assertEquals("Lock and turn off fingerprint unlock", LOCKDOWN_ACTION_LABEL)
        assertEquals("Your fingerprint opens this vault, not its decoy.", FingerprintDecoyNote.SETTINGS)
        assertEquals(
            "After the phone restarts, the fingerprint is not offered until you have entered your pattern or PIN once.",
            LockdownModel.PIN_AFTER_RESTART_DETAIL,
        )
    }

    @Test
    fun iphoneSaysFaceId() {
        BiometricWords.now = BiometricWords.Words.iphone("Face ID", "the iPhone's Face ID or passcode")
        assertEquals("Face ID was turned off because the iPhone's Face ID or passcode changed.", FINGERPRINT_CHANGED)
        assertEquals("Turn Face ID back on?", FINGERPRINT_BACK_TITLE)
        assertEquals("Lock and turn off Face ID", LOCKDOWN_ACTION_LABEL)
        assertEquals("Face ID opens this vault, not its decoy.", FingerprintDecoyNote.SETTINGS)
        for (text in listOf(FINGERPRINT_CHANGED, FINGERPRINT_BACK_TITLE, LOCKDOWN_ACTION_LABEL, FingerprintDecoyNote.SETTINGS,
            FingerprintDecoyNote.DECOY_PAGE, LockdownModel.PIN_AFTER_RESTART_DETAIL, LockdownModel.LOCKDOWN_HELP)) {
            assertFalse("ingerprint" in text, text)
        }
    }
}
