package com.cairnlabs.core.unlock

import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.PowerCutFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** P5.1 decision 1: `<filesDir>/unlock.kind` (spec §1). */
class UnlockKindStoreTest {

    @Test
    fun absentReadsAsNull() {
        assertNull(UnlockKindStore(MemoryFileSystem()).read())
    }

    @Test
    fun eachKindRoundTrips() {
        val fs = MemoryFileSystem()
        val store = UnlockKindStore(fs)
        store.write(UnlockKind.PIN)
        assertEquals(UnlockKind.PIN, store.read())
        store.write(UnlockKind.PATTERN)
        assertEquals(UnlockKind.PATTERN, store.read())
        assertFalse(fs.exists(UnlockKindStore.TMP), "the temp file is renamed away")
        assertEquals(listOf(UnlockKindStore.PATH), fs.allFiles(), "nothing inside vault/, nothing else")
    }

    @Test
    fun theFileIsFiveBytes() {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PATTERN)
        assertEquals(listOf<Byte>(0x56, 0x55, 0x4B, 1, 1), fs.readBytes(UnlockKindStore.PATH).toList())
    }

    @Test
    fun anythingDamagedReadsAsNull() {
        val damaged = listOf(
            byteArrayOf(0x56, 0x55, 0x4B, 1),
            byteArrayOf(0x56, 0x55, 0x4B, 1, 1, 0),
            byteArrayOf(0x57, 0x55, 0x4B, 1, 1),
            byteArrayOf(0x56, 0x55, 0x4B, 2, 1),
            byteArrayOf(0x56, 0x55, 0x4B, 1, 0),
            byteArrayOf(0x56, 0x55, 0x4B, 1, 3),
        )
        for (bytes in damaged) {
            val fs = MemoryFileSystem()
            fs.writeDurably(UnlockKindStore.PATH, bytes)
            assertNull(UnlockKindStore(fs).read(), bytes.toList().toString())
        }
    }

    @Test
    fun deleteRemovesIt() {
        val fs = MemoryFileSystem()
        val store = UnlockKindStore(fs)
        store.write(UnlockKind.PIN)
        store.delete()
        assertNull(store.read())
        assertEquals(emptyList(), fs.allFiles())
    }

    @Test
    fun aWriteSurvivesAPowerCut() {
        val fs = PowerCutFileSystem.startingFrom(MemoryFileSystem())
        UnlockKindStore(fs).write(UnlockKind.PIN)
        assertEquals(UnlockKind.PIN, UnlockKindStore(fs.afterPowerCut()).read())
    }

    @Test
    fun aPowerCutBeforeTheRenameLeavesTheOldKind() {
        val before = MemoryFileSystem()
        UnlockKindStore(before).write(UnlockKind.PATTERN)
        val fs = PowerCutFileSystem.startingFrom(before)
        // The first step of write(PIN), and then the power goes.
        fs.writeDurably(UnlockKindStore.TMP, byteArrayOf(0x56, 0x55, 0x4B, 1, 2))
        assertEquals(UnlockKind.PATTERN, UnlockKindStore(fs.afterPowerCut()).read())
    }
}
