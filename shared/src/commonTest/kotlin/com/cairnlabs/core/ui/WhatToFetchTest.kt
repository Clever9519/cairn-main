package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.WhatChoice
import com.cairnlabs.core.backup.WhatState
import com.cairnlabs.core.gallery.MonthKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** docs/PLAN_CLOUD_3.md, 3.13: the line above the button for each state, and the dates of "Pick dates". */
class WhatToFetchTest {
    @Test
    fun theLineAboveTheButton() {
        for (choice in WhatChoice.entries) {
            assertNull(whatLine(choice, WhatState.FITS))
            assertEquals("This is too much for this phone. Pick less.", whatLine(choice, WhatState.DOES_NOT_FIT))
        }
        assertEquals("Nothing from these dates. Only notes and previews come.", whatLine(WhatChoice.NEWEST, WhatState.NOTHING_IN_THESE_DATES))
        assertEquals("Only notes and previews come.", whatLine(WhatChoice.NEWEST, WhatState.NO_KIND))
        // "Nothing for now" has no kind ticked, and shows its two sizes.
        assertNull(whatLine(WhatChoice.NOTHING, WhatState.NO_KIND))
    }

    @Test
    fun monthsBecomeTimes() {
        assertEquals(0L, monthStartMs(MonthKey(1970, 1)))
        assertEquals(1_767_225_600_000L, monthStartMs(MonthKey(2026, 1)))
        for (month in listOf(MonthKey(2024, 2), MonthKey(2024, 3), MonthKey(2026, 12))) {
            val both = pickedDates(month, month)
            assertEquals(month, MonthKey.of(both.from, 0))
            assertEquals(month, MonthKey.of(both.to, 0))
            assertEquals(false, MonthKey.of(both.from - 1, 0) == month)
            assertEquals(false, MonthKey.of(both.to + 1, 0) == month)
        }
    }

    @Test
    fun anOpenEndAndTheWrongWayRound() {
        assertEquals(Long.MIN_VALUE, pickedDates(null, MonthKey(2026, 1)).from)
        assertEquals(Long.MAX_VALUE, pickedDates(MonthKey(2026, 1), null).to)
        assertEquals(pickedDates(MonthKey(2025, 3), MonthKey(2026, 1)), pickedDates(MonthKey(2026, 1), MonthKey(2025, 3)))
    }

    @Test
    fun words() {
        val gb = 1024L * 1024 * 1024
        assertEquals("Everything · 38 GB", WhatText.everything(38 * gb))
        assertEquals("Doesn't fit. This phone has room for 11 GB.", WhatText.noFit(11 * gb))
        assertEquals("64 GB stays free", WhatText.staysFree(64 * gb))
    }
}
