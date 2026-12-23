package com.cairnlabs.core.files

import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OriginalsChoiceTest {
    private val fs = MemoryFileSystem()
    private val choice = OriginalsChoice(fs)

    @Test
    fun asksUntilToldNotTo() {
        assertTrue(choice.offers())
        choice.write(offers = false)
        assertFalse(OriginalsChoice(fs).offers())
        choice.write(offers = true)
        assertTrue(OriginalsChoice(fs).offers())
        assertFalse(fs.exists(OriginalsChoice.PATH))
    }

    @Test
    fun aDamagedFileAsks() {
        for (bytes in listOf(byteArrayOf(), byteArrayOf(0x48, 0x4F, 0x41, 1), byteArrayOf(0x48, 0x4F, 0x41, 1, 1), ByteArray(40))) {
            fs.writeDurably(OriginalsChoice.PATH, bytes)
            assertTrue(choice.offers())
        }
    }

    @Test
    fun onlyTheSameUnchangedFileMayBeDeleted() {
        val mark = FileMark(size = 10, modifiedMs = 5)
        assertTrue(mayDelete(mark, FileMark(10, 5)))
        assertFalse(mayDelete(mark, FileMark(11, 5)))
        assertFalse(mayDelete(mark, FileMark(10, 6)))
        assertFalse(mayDelete(mark, null))
        assertFalse(mayDelete(null, mark))
        assertFalse(mayDelete(null, null))
        assertEquals(mark, mark.copy())
    }
}
