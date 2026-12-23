package com.cairnlabs.core.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P17.2 (review I1, M7): the locked camera's recordings in flight, by file, back to none on every path. */
class LockedRecordingsTest {

    @Test
    fun aFileIsInUseFromBeforeItExistsUntilItIsSealedOrDropped() {
        val r = LockedRecordings()
        assertTrue(r.inUse().isEmpty(), "a new process has none: its launch sweep takes all")
        r.opening("locked/a.mp4")
        r.opening("locked/b.mp4")
        assertEquals(setOf("locked/a.mp4", "locked/b.mp4"), r.inUse())
        assertFalse(r.done("locked/a.mp4"), "sealed, but another is still in flight: no sweep yet")
        assertEquals(setOf("locked/b.mp4"), r.inUse())
        assertTrue(r.done("locked/b.mp4"), "the last one: time to sweep the folder")
        assertTrue(r.inUse().isEmpty())
    }

    @Test
    fun everyPathEndsWithNoneInUse() {
        val r = LockedRecordings()
        // Started, then nothing usable written: the engine deletes the file and drops it.
        r.opening("locked/empty.mp4")
        assertTrue(r.done("locked/empty.mp4"))
        // Started, finished, and the seal failed (no inbox.pub): the saver deleted the file.
        r.opening("locked/failed.mp4")
        assertTrue(r.done("locked/failed.mp4"))
        // Could not start at all.
        r.opening("locked/never.mp4")
        assertTrue(r.done("locked/never.mp4"))
        assertTrue(r.inUse().isEmpty())
        assertTrue(r.done("locked/unknown.mp4"), "done twice or for an unknown file changes nothing")
    }
}
