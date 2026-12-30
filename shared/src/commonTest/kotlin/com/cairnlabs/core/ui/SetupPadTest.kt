package com.cairnlabs.core.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P24.3: setup's pad (plan F2 screens 5–6, F3.5). */
class SetupPadTest {

    @Test
    fun theRepeatIsComparedOnlyAtTheFirstsLengthOrMore() {
        for (typed in 0 until 8) assertFalse(repeatAutoSubmits(typed, 8), "$typed of 8")
        assertTrue(repeatAutoSubmits(8, 8))
        assertTrue(repeatAutoSubmits(9, 8), "two keys in one frame still compare (and fail)")
        assertFalse(repeatAutoSubmits(8, null), "every other flow has its button")
    }

    @Test
    fun everyFlowSaysItsOwnThing() {
        assertEquals("Choose a PIN", setupEntryTitle(SecretPurpose.SETUP, confirming = false, pattern = false))
        assertEquals("Choose a pattern", setupEntryTitle(SecretPurpose.SETUP, confirming = false, pattern = true))
        assertEquals("Choose a new PIN", setupEntryTitle(SecretPurpose.CHANGE, false, false))
        assertEquals("Choose a new PIN", setupEntryTitle(SecretPurpose.REPAIR, false, false))
        assertEquals("Choose a PIN for this phone", setupEntryTitle(SecretPurpose.RESTORE, false, false))
        assertEquals("Choose the decoy's PIN", setupEntryTitle(SecretPurpose.DECOY, false, false))
        assertEquals("Choose the duress pattern", setupEntryTitle(SecretPurpose.DURESS, false, true))
        assertEquals("NEW PIN", secretEyebrow(SecretPurpose.CHANGE, pattern = false))
        assertEquals("THIS PHONE", secretEyebrow(SecretPurpose.RESTORE, pattern = true))
        assertEquals("DECOY VAULT", secretEyebrow(SecretPurpose.DECOY, pattern = false))
        assertEquals("DURESS PATTERN", secretEyebrow(SecretPurpose.DURESS, pattern = true))
        assertEquals(null, secretEyebrow(SecretPurpose.SETUP, pattern = false))
        assertEquals("Your recovery words can reset it if you forget.", setupEntryBody(SecretPurpose.CHANGE, false, false))
        assertEquals("Only you know it. We can't see it. If you forget it, your recovery words (next step) get you back in.", setupEntryBody(SecretPurpose.SETUP, false, false))
        assertEquals("PIN matched", PIN_MATCHED)
    }

    @Test
    fun theRepeatPageSaysTheSameEverywhereAndNoBodyCallsItTheOnlyWayIn() {
        for (p in SecretPurpose.entries) {
            for (pattern in listOf(false, true)) {
                assertEquals("Once more", setupEntryTitle(p, true, pattern))
                assertEquals("So a typo can't lock you out.", setupEntryBody(p, true, pattern))
                val body = setupEntryBody(p, false, pattern)
                assertFalse("only way in" in body, "$p $body")
                assertFalse("reset it, so" in body, "$p $body")
            }
        }
        assertTrue(setupEntryBody(SecretPurpose.SETUP, false, true).startsWith("Connect at least ${com.cairnlabs.core.unlock.PatternRules.MIN_DOTS} dots."))
    }

    @Test
    fun setupsBarIsThreeSteps() {
        assertEquals("1 of 3", setupStepPlace(com.cairnlabs.core.setup.SetupStep.ENTER)!!.label)
        assertEquals("2 of 3", setupStepPlace(com.cairnlabs.core.setup.SetupStep.CONFIRM)!!.label)
        assertEquals("3 of 3", setupStepPlace(com.cairnlabs.core.setup.SetupStep.SHOW_PHRASE)!!.label)
        assertEquals(null, setupStepPlace(com.cairnlabs.core.setup.SetupStep.WELCOME))
    }
}
