package com.cairnlabs.core.ui

import com.cairnlabs.core.pro.ProRules
import com.cairnlabs.core.pro.ProStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** P31.10: the pill beside the Photos title. */
class ProPillTest {
    @Test
    fun theTrialCountsDown() {
        assertEquals("★ Pro · 7 days", proPillText(ProStatus.Trial(ProRules.TRIAL_MS)))
        assertEquals("★ Pro · 2 days", proPillText(ProStatus.Trial(ProRules.DAY_MS + 1)))
        assertEquals("★ Pro · 1 day", proPillText(ProStatus.Trial(ProRules.DAY_MS)))
        assertEquals("★ Pro · 1 day", proPillText(ProStatus.Trial(1)))
        assertEquals("Pro, 7 days left", proPillDescription(ProStatus.Trial(ProRules.TRIAL_MS)))
    }

    @Test
    fun afterTheTrialItStaysAndWithProItGoes() {
        assertEquals("★ Pro", proPillText(ProStatus.Free))
        assertEquals("★ Pro", proPillText(ProStatus.Pending))
        assertEquals("Pro", proPillDescription(ProStatus.Free))
        assertNull(proPillText(ProStatus.Pro))
    }
}
