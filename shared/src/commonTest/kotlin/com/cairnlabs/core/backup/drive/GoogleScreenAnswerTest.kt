package com.cairnlabs.core.backup.drive

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P29.1: a screen Google closed with an error is a failure the page names, never a silent back-out. */
class GoogleScreenAnswerTest {

    @Test
    fun anIntentIsAlwaysRead() {
        assertEquals(GoogleScreenAnswer.READ, googleScreenAnswer(SCREEN_RESULT_OK, hasData = true))
        assertEquals(GoogleScreenAnswer.READ, googleScreenAnswer(SCREEN_RESULT_CANCELED, hasData = true), "Google's error status comes in an intent")
        assertEquals(GoogleScreenAnswer.READ, googleScreenAnswer(1, hasData = true))
    }

    @Test
    fun cancelledWithNoIntentIsABackOut() {
        assertEquals(GoogleScreenAnswer.BACKED_OUT, googleScreenAnswer(SCREEN_RESULT_CANCELED, hasData = false))
    }

    @Test
    fun anyOtherEndWithNoIntentFails() {
        assertEquals(GoogleScreenAnswer.FAILED, googleScreenAnswer(SCREEN_RESULT_OK, hasData = false))
        assertEquals(GoogleScreenAnswer.FAILED, googleScreenAnswer(1, hasData = false))
    }

    @Test
    fun onlyCancelledStatusIsSilent() {
        assertTrue(googleStatusIsBackOut(CANCELED_STATUS))
        assertFalse(googleStatusIsBackOut(8), "internal error, as UNREGISTERED_ON_API_CONSOLE arrives")
        assertFalse(googleStatusIsBackOut(10), "developer error")
        assertFalse(googleStatusIsBackOut(4), "sign-in required")
    }
}
