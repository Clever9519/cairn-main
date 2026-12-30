package com.cairnlabs.core.ui

import com.cairnlabs.core.intruder.IntruderPhoto
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ListRowTest {
    /** Owner's phone, 2026-12-23: "Photo after wrong tries" stood a few letters a line between its label and its value. */
    @Test
    fun aLongValueGoesUnderATitleThatHasALabel() {
        for (after in listOf(1, 3, 5)) assertTrue(valueUnderTitle("Trial", IntruderPhoto.choiceLabel(after)))
        assertFalse(valueUnderTitle("Trial", "Off"))
        assertFalse(valueUnderTitle(null, "After every wrong try"))
        assertFalse(valueUnderTitle("Pro", null))
    }
}
