package com.cairnlabs.core.ui

import com.cairnlabs.core.pro.ProRules

/**
 * What opens once the vault is: the first camera (P31.9), a refused locked shortcut (P23.3 SCAN, P23.4 RECORD), or the
 * first camera's scan, whose Open was tapped before the pages in between (P36.10 OPEN_SCAN); or Photos largest first, from Storage (LARGEST); or
 * the open tab's search, from the rail beside a page (SEARCH).
 */
enum class FirstAction { CAMERA, IMPORT, SCAN, NOTE, RECORD, OPEN_SCAN, LARGEST, SEARCH }

/** The trial's words, from the Ready screen (removed); the Pro sheet still says them. */
internal object ReadyText {
    /** "Pro is on for 7 days", counting a started day as a day. */
    fun trial(msLeft: Long): String {
        val days = ((msLeft + ProRules.DAY_MS - 1) / ProRules.DAY_MS).coerceAtLeast(1)
        return "Pro is on for " + (if (days == 1L) "1 day" else "$days days")
    }
}
