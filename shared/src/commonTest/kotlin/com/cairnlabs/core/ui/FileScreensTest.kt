package com.cairnlabs.core.ui

import com.cairnlabs.core.files.ExportOutcome
import com.cairnlabs.core.files.FileProblem
import com.cairnlabs.core.files.PdfOpen
import com.cairnlabs.core.share.OpenInAppModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P16.5: the Files screens' words, and how the text reader splits a long file. */
class FileScreensTest {

    @Test
    fun theTextReaderSaysWhenItShowsOnlyTheStart() {
        assertEquals("Showing the first 1 MB.", TEXT_TRUNCATED)
    }

    @Test
    fun theEmptyTabSaysHowToAdd() {
        assertEquals("No files yet", NO_FILES_TITLE)
        assertEquals("Add documents from your phone with +.", NO_FILES_BODY)
    }

    @Test
    fun aRowsMenuOffersShareFirstAndSharesThatFile() {
        val item = aFile()
        var shared: List<com.cairnlabs.core.format.v2.ItemV2>? = null
        val menu = FileActionsState().menu(item, onExport = {}, onFavourite = {}, onShare = { shared = it })
        assertEquals(listOf("Share", "Rename", "Add to favourites", "Add note", "Details", "Export", "Delete"), menu.map { it.first })
        menu.first { it.first == "Share" }.second!!.invoke()
        assertEquals(listOf(item), shared)
    }

    @Test
    fun aRowsMenuOffersMoveToFolderAfterTheNoteAndMovesThatFile() {
        val item = aFile()
        var moved: com.cairnlabs.core.format.v2.ItemV2? = null
        val menu = FileActionsState().menu(item, onExport = {}, onFavourite = {}, onMoveToFolder = { moved = it })
        assertEquals(listOf("Rename", "Add to favourites", "Add note", "Move to folder", "Details", "Export", "Delete"), menu.map { it.first })
        menu.first { it.first == "Move to folder" }.second!!.invoke()
        assertEquals(item, moved)
        val inside = FileActionsState().menu(item, onExport = {}, onFavourite = {}, onMoveToFolder = {}, inFolder = true)
        assertEquals("Add to folder", inside.first { it.first.endsWith("to folder") }.first)
    }

    @Test
    fun aReadersMenuHasNoShareBecauseItsBarHasTheButton() {
        val menu = FileActionsState().menu(aFile(), onExport = {}, onFavourite = {})
        assertEquals(listOf("Rename", "Add to favourites", "Add note", "Details", "Export", "Delete"), menu.map { it.first })
    }

    @Test
    fun aRowsMenuFollowsTheStarAndTheNote() {
        var starred: com.cairnlabs.core.format.v2.ItemV2? = null
        val actions = FileActionsState()
        val plain = aFile()
        val menu = actions.menu(plain, onExport = {}, onFavourite = { starred = it })
        menu.first { it.first == "Add to favourites" }.second!!.invoke()
        assertEquals(plain, starred)
        menu.first { it.first == "Add note" }.second!!.invoke()
        assertEquals(plain, actions.noting)
    }

    @Test
    fun thePageCounter() {
        assertEquals("2 / 5", pageCounter(2, 5))
    }

    @Test
    fun longTextIsSplitIntoBlocksAtLineEndsWithNothingLost() {
        val text = (1..2000).joinToString("\n") { "line $it" }
        val blocks = textBlocks(text, max = 1000)
        assertEquals(text, blocks.joinToString(""))
        assertTrue(blocks.all { it.length <= 1000 })
        assertTrue(blocks.dropLast(1).all { it.endsWith("\n") }, "a block ends at a line end when one is near")
    }

    @Test
    fun oneHugeLineIsStillSplit() {
        val text = "x".repeat(2500)
        val blocks = textBlocks(text, max = 1000)
        assertEquals(listOf(1000, 1000, 500), blocks.map { it.length })
        assertEquals(listOf(""), textBlocks(""), "an empty file shows as one empty block")
    }

    @Test
    fun aSurrogatePairIsNeverCut() {
        val text = "a".repeat(999) + "😀" + "b"
        val blocks = textBlocks(text, max = 1000)
        assertEquals(text, blocks.joinToString(""))
        assertTrue(blocks.none { it.last().isHighSurrogate() })
    }

    @Test
    fun aPdfOpenedElsewhereSaysWhy() {
        assertNull(elsewhereReason(null))
        assertEquals("This PDF is too large to read inside the vault.", elsewhereReason(PdfOpen.TooLarge))
        assertEquals("This phone cannot read PDFs inside the vault.", elsewhereReason(PdfOpen.Unsupported))
        assertEquals("The vault cannot read this PDF. It may be damaged or protected by a password.", elsewhereReason(PdfOpen.CannotRead))
    }

    @Test
    fun openInAnotherAppProblems() {
        assertEquals("Another app is still open.", openInAppProblem(failure = OpenInAppModel.STILL_OPEN, noApp = false))
        assertEquals("The file could not be opened.", openInAppProblem(failure = OpenInAppModel.NOT_OPENED, noApp = false))
        assertEquals("The file could not be opened.", openInAppProblem(failure = "it could not be copied", noApp = false))
        assertEquals("No app on this phone opens this kind of file.", openInAppProblem(failure = null, noApp = true))
        assertNull(openInAppProblem(failure = null, noApp = false))
    }

    @Test
    fun exportSaysHowItEnded() {
        assertNull(exportNotice(ExportOutcome.CANCELLED), "a cancelled picker says nothing")
        assertTrue("not encrypted" in assertNotNull(exportNotice(ExportOutcome.SAVED)), "the copy outside is plainly unprotected")
        assertNotNull(exportNotice(ExportOutcome.FAILED))
        assertTrue("locked" in assertNotNull(exportNotice(ExportOutcome.LOCKED)))
    }

    @Test
    fun problemsAreSaid() {
        assertEquals("The file could not be opened.", fileProblemText(FileProblem.NOT_OPENED))
        assertEquals("The file could not be renamed. Try again.", fileProblemText(FileProblem.NOT_RENAMED))
    }

    @Test
    fun addingSaysHowMany() {
        assertEquals("Adding 1 file…", addingText(1))
        assertEquals("Adding 3 files…", addingText(3))
    }

    private fun aFile() = com.cairnlabs.core.format.v2.ItemV2(
        id = com.cairnlabs.core.format.ObjectId.of(ByteArray(16) { 7 }), thumbId = com.cairnlabs.core.format.ObjectId.of(ByteArray(16) { 0x7f }),
        mediaType = com.cairnlabs.core.format.v2.ItemV2.MEDIA_FILE, mimeType = "application/pdf",
        plaintextSize = 10, createdAt = 0, addedAt = 0, width = 0, height = 0, durationMs = 0,
        albumIds = emptyList(), modifiedOnImport = false, originalName = "Lease.pdf",
    )
}
