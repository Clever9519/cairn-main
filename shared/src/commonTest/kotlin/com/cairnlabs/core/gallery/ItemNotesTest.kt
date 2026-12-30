package com.cairnlabs.core.gallery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** P16.3a: the rule for an item's note. */
class ItemNotesTest {

    @Test fun trimsEnds() = assertEquals("at the pier", ItemNotes.clean("  at the pier \n"))

    @Test
    fun blankIsEmpty() {
        assertEquals("", ItemNotes.clean("   \n\t \n"))
        assertEquals("", ItemNotes.clean(""))
    }

    @Test fun keepsInnerNewLines() = assertEquals("a\n\nb", ItemNotes.clean("a\r\n\r\nb"))

    @Test fun dropsControlCharacters() = assertEquals("ab", ItemNotes.clean("a\u0000\u0007b"))

    @Test fun capsAtMax() = assertEquals(2_000, ItemNotes.clean("x".repeat(10_000)).length)

    @Test
    fun capDoesNotSplitAnEmoji() {
        val s = "x".repeat(1_999) + "😀" + "y"
        val out = ItemNotes.clean(s)
        assertEquals("x".repeat(1_999), out) // the emoji would end at 2,001: left out whole
        assertFalse(out.last().isHighSurrogate())
    }
}
