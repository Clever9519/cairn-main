package com.cairnlabs.core.settings

import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** Build 21: `<filesDir>/grid`, the Photos grid's size, kept across launches. */
class GridSizeStoreTest {

    @Test
    fun absentReadsAsNull() = assertNull(GridSizeStore(MemoryFileSystem()).read())

    @Test
    fun everyStepRoundTripsInFourBytes() {
        val fs = MemoryFileSystem()
        val store = GridSizeStore(fs)
        for (step in 0..GridSizeStore.LAST) {
            store.write(step)
            assertEquals(step, store.read())
            assertEquals(GridSizeStore.SIZE, fs.readBytes(GridSizeStore.PATH).size)
            assertFalse(fs.exists(GridSizeStore.TMP))
        }
    }

    @Test
    fun damagedOrOutOfRangeReadsAsNull() {
        val fs = MemoryFileSystem()
        val store = GridSizeStore(fs)
        fs.writeDurably(GridSizeStore.PATH, byteArrayOf(0x56, 0x47, 0x53, 9))
        assertNull(store.read())
        fs.writeDurably(GridSizeStore.PATH, byteArrayOf(1, 2, 3, 0))
        assertNull(store.read())
        fs.writeDurably(GridSizeStore.PATH, byteArrayOf(0x56, 0x47, 0x53))
        assertNull(store.read())
    }

    @Test
    fun deleteForgetsIt() {
        val fs = MemoryFileSystem()
        val store = GridSizeStore(fs)
        store.write(1)
        store.delete()
        assertNull(store.read())
        assertFalse(fs.exists(GridSizeStore.PATH))
    }
}
