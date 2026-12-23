package com.cairnlabs.core.ui

import androidx.compose.ui.unit.dp
import com.cairnlabs.core.scan.ScanView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P21.6: the camera, its settings sheet, the locked camera and the scan editor in the Cairn look. */
class CameraScanLookTest {

    @Test
    fun theScanEditorSaysHowManyPagesAndWhichOneThisIs() {
        assertEquals("Doc scan", captureTitle(0))
        assertEquals("1 page", captureTitle(1))
        assertEquals("3 pages", captureTitle(3))
        assertEquals("Page 1", editTitle(0, 3))
        assertEquals("Page 3", editTitle(2, 3))
        assertEquals("Doc scan", editTitle(-1, 3), "no page shown yet")
        assertEquals("Doc scan", editTitle(0, 0))
        assertEquals("Doc scan", editTitle(3, 3))
    }

    @Test
    fun theSwitchIsEdgesAndLookAsTheSpecNamesThem() {
        assertEquals(listOf("Edges", "Look"), ScanView.entries.map(::scanViewLabel))
    }

    @Test
    fun theSettingsSheetKeepsItsFiveGroupsInOrder() {
        assertEquals(listOf("Photo", "Video", "Front camera", "Framing", "General"), CameraSettingsGroups)
    }

    @Test
    fun theLockedCameraSaysItIsLockedTheWholeTime() {
        assertTrue(LockedCameraText.BADGE.startsWith("Locked"))
        assertTrue("unlock to see" in LockedCameraText.BADGE, "where its captures go")
        // It never names the app: the locked camera opens over the phone's lock screen, perhaps disguised.
        assertTrue("Cairn" !in LockedCameraText.BADGE)
    }

    @Test
    fun theLockedRecorderSaysItIsLockedTheWholeTime() {
        // P32.4: the same line as the locked camera's, for recordings.
        assertEquals("Locked · unlock to hear these in the vault", LockedRecorderText.BADGE)
        assertEquals(LockedCameraText.BADGE.substringBefore(" to "), LockedRecorderText.BADGE.substringBefore(" to "))
        assertTrue("Cairn" !in LockedRecorderText.BADGE)
    }

    @Test
    fun theShutterRowHasTheBoardsSizes() {
        assertEquals(84.dp, ShutterSize)
        assertEquals(52.dp, SideSize)
        assertTrue(SideSize < ShutterSize, "the shutter is the biggest thing in the row")
    }

    @Test
    fun theReviewPageHasOneLineAndTheNextButtonCountsThePages() {
        assertEquals("Check your pages", PAGES_TITLE)
        assertEquals("Tap a page to fix it · hold to reorder", PAGES_SUBTITLE)
        assertEquals("Next · 1 page", pagesNextLabel(1))
        assertEquals("Next · 2 pages", pagesNextLabel(2))
    }
}
