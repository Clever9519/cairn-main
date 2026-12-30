package com.cairnlabs.core.ui

import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P21.5: the state behind the Photos tab, selecting, the viewer, its Details sheet and the editor's ✕. */
class PhotosViewerTest {

    private fun id(n: Int) = ObjectId.of(ByteArray(16) { n.toByte() })

    private fun item(type: Long = ItemV2.MEDIA_PHOTO, caption: String = "", favourite: Boolean = false, changed: Boolean = false) = ItemV2(
        id = id(1), thumbId = id(2), mediaType = type, mimeType = if (type == ItemV2.MEDIA_VIDEO) "video/mp4" else "image/jpeg",
        plaintextSize = 2_048, createdAt = 100, addedAt = 200, width = 4000, height = 3000,
        durationMs = if (type == ItemV2.MEDIA_PHOTO) 0 else 42_000,
        albumIds = emptyList(), modifiedOnImport = changed, caption = caption, favourite = favourite,
    )

    // ---- Photos and selecting ----------------------------------------------------------

    @Test
    fun theTitleIsPhotosAnAlbumsNameOrTheCount() {
        assertEquals("Photos", galleryTitle(selected = 0, albumName = null))
        assertEquals("Goa trip", galleryTitle(selected = 0, albumName = "Goa trip"))
        assertEquals("3 selected", galleryTitle(selected = 3, albumName = null))
        assertEquals("1 selected", galleryTitle(selected = 1, albumName = "Goa trip"))
    }

    @Test
    fun theSelectButtonSaysNoneOnlyOnceEverythingShownIsSelected() {
        assertEquals("All", selectAllLabel(selected = 0, shown = 5))
        assertEquals("All", selectAllLabel(selected = 4, shown = 5))
        assertEquals("None", selectAllLabel(selected = 5, shown = 5))
        assertEquals("All", selectAllLabel(selected = 0, shown = 0))
    }

    @Test
    fun aMonthIsSelectedOrCleared() {
        assertEquals("Select month", sectionSelectLabel(month = true, all = false))
        assertEquals("Clear", sectionSelectLabel(month = true, all = true))
    }

    @Test
    fun theCameraAndImportFloatOverTheGridAndInsideAnAlbum() {
        // Inside an album too since P23.6: what they add lands in it.
        assertTrue(floatingButtonsShown(selecting = false, emptyVault = false))
        assertFalse(floatingButtonsShown(selecting = true, emptyVault = false))
        // The empty vault has its own two buttons: one gradient on the screen.
        assertFalse(floatingButtonsShown(selecting = false, emptyVault = true))
    }

    /** P21.11 F3: on a tab the Undo bar sat over the floating Camera and Import buttons. */
    @Test
    fun theUndoBarSitsClearAboveATabsFloatingButtons() {
        val buttonsTop = TABS_HEIGHT + FLOATING_GAP + BUTTON_HEIGHT
        val tab = undoSpot(cameraOrScan = false, overViewer = false)
        assertFalse(tab.top)
        assertTrue(tab.gap >= buttonsTop + 8.dp)
    }

    /** P36.3: never over a button: above an open photo's actions, and at the top in the camera and scan flow. */
    @Test
    fun theUndoBarClearsThePhotosActionsAndSitsAtTheTopOfAScan() {
        assertEquals(UndoSpot(top = false, gap = VIEWER_BAR_HEIGHT + 12.dp), undoSpot(cameraOrScan = false, overViewer = true))
        for (overViewer in listOf(false, true)) {
            val scan = undoSpot(cameraOrScan = true, overViewer = overViewer)
            assertTrue(scan.top, "a scan's buttons are at the bottom")
            assertTrue(scan.gap >= 64.dp, "under the top bar's buttons")
        }
    }

    /** P21.18 F12: an empty page's own buttons are where the bar sits, so the page waits for the bar to go. */
    /** P21.19 F14: rows that selecting took away show again when it ends at the top, and a place further down stays. */
    @Test
    fun aSelectionThatEndsAtTheTopGoesBackToTheTop() {
        assertTrue(selectionEndsAtTop(wasSelecting = true, selecting = false) { 0 })
        assertFalse(selectionEndsAtTop(wasSelecting = true, selecting = false) { 4 })
        assertFalse(selectionEndsAtTop(wasSelecting = false, selecting = true) { 0 })
        assertFalse(selectionEndsAtTop(wasSelecting = false, selecting = false) { error("not asked while nothing ended") })
    }

    @Test
    fun theEmptyPageWaitsForTheUndoBar() {
        assertTrue(showsEmptyPage(nothingThere = true, undoShown = false))
        assertFalse(showsEmptyPage(nothingThere = true, undoShown = true))
        assertFalse(showsEmptyPage(nothingThere = false, undoShown = false))
        assertFalse(showsEmptyPage(nothingThere = false, undoShown = true))
    }

    @Test
    fun anImportIsGreenOnlyWhenEverythingChosenWentIn() {
        assertEquals(Tone.OK, importTone(added = 4, failed = 0, locationNotRemoved = 0, notMedia = 0, cancelled = false))
        assertEquals(Tone.WARN, importTone(added = 4, failed = 1, locationNotRemoved = 0, notMedia = 0, cancelled = false))
        assertEquals(Tone.WARN, importTone(added = 0, failed = 0, locationNotRemoved = 2, notMedia = 0, cancelled = false))
        assertEquals(Tone.INFO, importTone(added = 2, failed = 0, locationNotRemoved = 0, notMedia = 1, cancelled = false))
        assertEquals(Tone.INFO, importTone(added = 2, failed = 0, locationNotRemoved = 0, notMedia = 0, cancelled = true))
        assertEquals(Tone.INFO, importTone(added = 0, failed = 0, locationNotRemoved = 0, notMedia = 0, cancelled = false))
    }

    // ---- The viewer --------------------------------------------------------------------

    @Test
    fun aPhotoHasShareFavouriteEditDeleteAndMore() {
        assertEquals(
            listOf(ViewerAction.SHARE, ViewerAction.FAVOURITE, ViewerAction.EDIT, ViewerAction.DELETE, ViewerAction.MORE),
            viewerActions(readOnly = false, video = false, canShare = true, canEdit = true),
        )
    }

    @Test
    fun aVideoHasNoEditAndNoShareIsLeftOut() {
        assertFalse(ViewerAction.EDIT in viewerActions(readOnly = false, video = true, canShare = true, canEdit = true))
        assertEquals(
            listOf(ViewerAction.FAVOURITE, ViewerAction.DELETE, ViewerAction.MORE),
            viewerActions(readOnly = false, video = false, canShare = false, canEdit = false),
        )
    }

    @Test
    fun recentlyDeletedOffersOnlyRestoreAndDeleteNow() {
        for (video in listOf(false, true)) {
            assertEquals(
                listOf(ViewerAction.RESTORE, ViewerAction.DELETE_NOW),
                viewerActions(readOnly = true, video = video, canShare = true, canEdit = true),
            )
        }
    }

    @Test
    fun onlyTheItemBeingMovedShrinksAndOnlyWhileTheMoveRuns() {
        assertTrue(movingAway(id(1), leaving = id(1), busy = true))
        assertFalse(movingAway(id(2), leaving = id(1), busy = true))
        assertFalse(movingAway(id(1), leaving = id(1), busy = false), "a delete that failed brings it back")
        assertFalse(movingAway(id(1), leaving = null, busy = true))
    }

    @Test
    fun theStarPopsWhenThisItemBecomesAFavouriteAndNotOnPaging() {
        assertTrue(favouritePops(id(1) to false, id(1) to true))
        assertFalse(favouritePops(id(1) to true, id(1) to false), "taking it off")
        assertFalse(favouritePops(id(1) to false, id(2) to true), "paging to a favourite")
        assertFalse(favouritePops(null, id(1) to true), "the bars coming back")
        assertFalse(favouritePops(id(1) to false, null))
    }

    // ---- Details -----------------------------------------------------------------------

    private fun facts(item: ItemV2, name: String? = null, timer: String? = null) =
        detailFacts(item, name, timer, date = { "day $it" }).map { it.label to it.value }

    @Test
    fun aPhotosDetailsAreTheAppsOwnFacts() {
        assertEquals(
            listOf(
                "Taken" to "day 100",
                "Added to the vault" to "day 200",
                "Dimensions" to "4000 × 3000",
                "Size" to "2 KB",
                "Type" to "JPEG photo",
            ),
            facts(item()),
        )
        // P26.7 (M10): the Location row only when the location was removed; no "Source" row (the vault does not record it).
        assertEquals("Location" to "Removed on import", facts(item(changed = true)).last())
        assertTrue(facts(item()).none { it.first == "Source" || it.first == "Location" })
    }

    @Test
    fun aVideosDetailsHaveItsLengthItsNoteAndItsTimer() {
        val rows = detailFacts(item(ItemV2.MEDIA_VIDEO, caption = "beach"), timer = "Deleted for good on Friday", date = { "day $it" })
        assertEquals(listOf("Note", "Auto-delete", "Taken", "Added to the vault", "Dimensions", "Length", "Size", "Type"), rows.map { it.label })
        assertEquals("0:42", rows.single { it.label == "Length" }.value)
        assertEquals(listOf("Note"), rows.filter { it.stacked }.map { it.label }, "the owner's text gets its own line")
    }

    @Test
    fun aRecordingsDetailsSayItsNameAndWhetherItIsAFavourite() {
        val rows = facts(item(ItemV2.MEDIA_AUDIO, favourite = true).copy(width = 0, height = 0), name = "Doctor visit")
        assertEquals(listOf("Name", "Favourite", "Recorded", "Added to the vault", "Length", "Size"), rows.map { it.first })
        assertEquals("Favourite" to "Yes", rows[1])
        assertEquals("Size" to "2 KB", rows.last())
    }

    // ---- The editor --------------------------------------------------------------------

    @Test
    fun closingTheEditorAsksOnlyWithUnsavedChanges() {
        assertEquals(EditClose.CLOSE, editCloseStep(busy = false, unsaved = false, sharing = false))
        assertEquals(EditClose.ASK, editCloseStep(busy = false, unsaved = true, sharing = false))
        assertEquals(EditClose.STAY, editCloseStep(busy = true, unsaved = true, sharing = false), "a save is running")
        assertEquals(EditClose.CLOSE, editCloseStep(busy = false, unsaved = true, sharing = true), "a crop for sharing is never kept")
    }
}
