package com.cairnlabs.core.ui

import com.cairnlabs.core.storage.StorageReport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P26.7: delete without a dialog (M1), the details labels (M10) and a Storage page that adds up (M11). */
class Phase26ViewerTest {

    @Test
    fun onlyAFiveItemDeleteAsksFirst() {
        assertEquals(5, DELETE_CONFIRM_FROM)
        for (n in 1..4) assertFalse(needsDeleteConfirm(n), "$n items go at once, with the Undo bar")
        for (n in listOf(5, 12)) assertTrue(needsDeleteConfirm(n), "$n items ask")
        assertEquals("Delete 12 items?", moveTitle(12))
    }

    @Test
    fun aTypeIsNamedForAPerson() {
        assertEquals("JPEG photo", typeLabel("image/jpeg"))
        assertEquals("MP4 video", typeLabel("video/mp4"))
        assertEquals("application/x-odd", typeLabel("application/x-odd"), "an unknown type is shown as it is")
    }

    @Test
    fun theRowsOfStorageAddUpToTheTotal() {
        val report = StorageReport(
            photos = 3, photoBytes = 1_700_000, videos = 0, videoBytes = 0, others = 0, otherBytes = 0,
            thumbnailBytes = 64_000, onDisk = 3_300_000, free = 0,
        )
        val parts = storageParts(report)
        assertEquals(report.onDisk, parts.sumOf { it.bytes })
        assertEquals("Encryption and index", parts.last().kind.label)
        assertFalse(storageBar(parts).any { it.first == StorageKind.OVERHEAD }, "not on the bar")
        // Nothing left over: no row.
        val exact = report.copy(onDisk = 1_764_000)
        assertTrue(storageParts(exact).none { it.kind == StorageKind.OVERHEAD })
    }

    @Test
    fun theKeyboardHintSaysItOnce() {
        assertEquals("Your keyboard app sees what you type. Cairn asks it not to learn it.", KEYBOARD_HINT)
    }
}
