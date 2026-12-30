package com.cairnlabs.core.ui

import com.cairnlabs.core.format.ObjectId
import kotlin.test.Test
import kotlin.test.assertEquals

/** The attachments under a note: the header's words, the row that peeks out, and which one is new. */
class NoteAttachmentListTest {
    private fun id(n: Int) = ObjectId.of(ByteArray(16) { n.toByte() })

    @Test
    fun theCountOfAttachments() {
        assertEquals("1 attachment", attachmentCountLabel(1))
        assertEquals("8 attachments", attachmentCountLabel(8))
        assertEquals(3, ATTACH_ALL_SHOWN)
    }

    @Test
    fun theLastVisibleRowIsCutHalfWay() {
        assertEquals(154, peekHeight(row = 60, gap = 2, budget = 200, count = 8))
        assertEquals(194, peekHeight(row = 76, gap = 2, budget = 200, count = 8))
        // Short of room: smaller, never less than one row and a half.
        assertEquals(92, peekHeight(row = 60, gap = 2, budget = 100, count = 8))
        assertEquals(92, peekHeight(row = 60, gap = 2, budget = 40, count = 8))
        // Room for all four: the fourth still peeks.
        assertEquals(216, peekHeight(row = 60, gap = 2, budget = 900, count = 4))
        assertEquals(200, peekHeight(row = 0, gap = 2, budget = 200, count = 8))
    }

    @Test
    fun theNewAttachmentIsFound() {
        assertEquals(2, firstAdded(listOf(id(1), id(2)), listOf(id(1), id(2), id(3))))
        assertEquals(-1, firstAdded(listOf(id(1), id(2)), listOf(id(2))))
    }
}
