package com.cairnlabs.core.session

import com.cairnlabs.core.smart.text.PhotoTextLine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The "Text" view of a photo on iPhone. */
class PhotoTextPageTest {
    private var said: String? = com.cairnlabs.core.COPY_TEXT_DONE
    private val copied = mutableListOf<String>()
    private var lock: (() -> Unit)? = null
    private var released = false

    private fun page(lines: List<PhotoTextLine>?) = IosPhotoText(
        load = { it(lines) },
        copy = { text, done ->
            copied += text
            done(said)
        },
        addLockListener = { listener ->
            lock = listener
            ({ released = true })
        },
    )

    private val two = listOf(
        PhotoTextLine("Total 12.50", intArrayOf(0, 0, 65535, 0, 65535, 13107, 0, 13107)),
        PhotoTextLine("Thank you", IntArray(8)),
    )

    @Test
    fun linesCopyOneByOneOrAll() {
        val page = page(two)
        assertEquals(listOf("Total 12.50", "Thank you"), page.lines.map { it.text })
        assertEquals(listOf(0.0, 0.0, 1.0, 0.0, 1.0, 0.2, 0.0, 0.2), page.lines[0].corners)
        page.tapLine(1)
        assertEquals(1, page.copied)
        assertEquals("Text copied.", page.notice)
        page.tapAll()
        assertEquals(listOf("Thank you", "Total 12.50\nThank you"), copied)
        said = com.cairnlabs.core.COPY_PDF_TEXT_FAILED
        page.tapLine(0)
        assertEquals("No text could be copied from this photo.", page.notice)
    }

    @Test
    fun noWordsSaysSo() {
        assertTrue(page(null).failed)
        assertTrue(page(emptyList()).failed)
    }

    @Test
    fun aLockLetsGoOfTheWords() {
        val page = page(two)
        lock?.invoke()
        assertTrue(released)
        assertTrue(page.lines.isEmpty())
        assertFalse(page.loading)
        page.tapLine(0)
        page.tapAll()
        assertTrue(copied.isEmpty())
        assertNull(page.notice)
    }
}
