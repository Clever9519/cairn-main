package com.cairnlabs.core.ui

import com.cairnlabs.core.pro.ProRules
import kotlin.test.Test
import kotlin.test.assertEquals

/** The trial's words on the Pro sheet: whole days, a started day counting as one. */
class ReadyTextTest {
    @Test
    fun theTrialCountsDays() {
        assertEquals("Pro is on for 7 days", ReadyText.trial(ProRules.TRIAL_MS))
        assertEquals("Pro is on for 1 day", ReadyText.trial(ProRules.DAY_MS))
        assertEquals("Pro is on for 1 day", ReadyText.trial(1))
    }
}
