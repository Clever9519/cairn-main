package com.cairnlabs.core.ui

import com.cairnlabs.core.audio.RecorderStatus
import com.cairnlabs.core.files.FileKind
import com.cairnlabs.core.files.FilesChip
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.notes.EditableRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import androidx.compose.ui.unit.dp

/** P21.7: what the restyled Audio, Files and Notes screens say and sort. */
class LibraryScreensTest {

    @Test
    fun theSpeedPillGoesRoundItsFourSpeeds() {
        val seen = generateSequence(1f, ::nextSpeed).take(5).toList()
        assertEquals(listOf(1f, 1.5f, 2f, 0.75f, 1f), seen)
        assertEquals(listOf("1×", "1.5×", "2×", "0.75×"), seen.take(4).map(::speedLabel))
    }

    @Test
    fun theRecorderSaysRecordingOrPausedAndNothingElse() {
        assertEquals("Recording", recorderStatusLine(RecorderStatus.RECORDING))
        assertEquals("Paused", recorderStatusLine(RecorderStatus.PAUSED))
        assertNull(recorderStatusLine(RecorderStatus.IDLE))
        assertNull(recorderStatusLine(RecorderStatus.SAVING), "Saving… has its own line")
    }

    @Test
    fun theFilesChipsKeepTheirWords() {
        assertEquals(listOf("All", "Doc scans", "PDFs", "Other"), FilesChip.entries.map(::filesChipLabel))
    }

    @Test
    fun aFileTileShowsItsKindOrItsShortExtension() {
        assertEquals("PDF", kindTileLabel(FileKind.PDF, "Lease"))
        assertEquals("SCAN", kindTileLabel(FileKind.SCAN, "Receipt.pdf"))
        assertEquals("MD", kindTileLabel(FileKind.TEXT, "notes.md"))
        assertEquals("TXT", kindTileLabel(FileKind.TEXT, "notes"))
        assertEquals("DOCX", kindTileLabel(FileKind.OTHER, "Report.docx"))
        assertEquals("FILE", kindTileLabel(FileKind.OTHER, "archive.backup2026"), "too long for the tile")
        assertEquals("FILE", kindTileLabel(FileKind.OTHER, "trailing."))
        assertEquals("FILE", kindTileLabel(FileKind.OTHER, "odd.a b"))
    }

    @Test
    fun aGroupOfRowsIsRoundAtItsEndsOnly() {
        assertEquals(20.dp to 20.dp, groupCorners(0, 1))
        assertEquals(20.dp to 4.dp, groupCorners(0, 3))
        assertEquals(4.dp to 4.dp, groupCorners(1, 3))
        assertEquals(4.dp to 20.dp, groupCorners(2, 3))
    }

    @Test
    fun aReadersSubtitleSaysWhatTheFileIs() {
        assertEquals("PDF · 3 pages", readerSubtitle(aFile("application/pdf"), pdfPages = 3))
        assertEquals("Doc scan · 1 page", readerSubtitle(aFile("application/pdf", source = ItemV2.SOURCE_SCANNER), pdfPages = 1))
        assertEquals("Text · 4 KB", readerSubtitle(aFile("text/plain", size = 4096)))
    }

    @Test
    fun aFilesDetailsPutTheOwnersWordsOnTheirOwnLines() {
        val facts = fileFacts(listOf("Note" to "Signed copy", "Name" to "Lease.pdf", "Kind" to "PDF"), timer = null)
        assertEquals(listOf("Note", "Name", "Kind"), facts.map { it.label })
        assertEquals(listOf(true, true, false), facts.map { it.stacked })
        val timed = fileFacts(listOf("Kind" to "PDF"), timer = "Deleted for good on 1 Dec 2026, 10:00")
        assertEquals(DetailFact("Auto-delete", "Deleted for good on 1 Dec 2026, 10:00", stacked = true), timed.last())
    }

    @Test
    fun theEmptyFolderAndJournalKeepTheirWords() {
        assertEquals("Nothing in this folder yet", EMPTY_FOLDER_TITLE)
        assertEquals("Add files or scan a document.", EMPTY_FOLDER_BODY)
        assertEquals("No journal entries yet", NO_ENTRIES_TITLE)
        assertEquals("Tap Today to write the first.", NO_ENTRIES_BODY)
    }

    @Test
    fun openingElsewhereStillWarnsWhatItCosts() {
        assertEquals("Open in another app?", OPEN_ELSEWHERE.title)
        assertTrue("may keep a copy" in OPEN_ELSEWHERE.body)
        assertTrue("locks after 60 s" in OPEN_ELSEWHERE.body)
    }

    @Test
    fun aChecklistCardReadsItsRowsFromThePreview() {
        assertEquals(
            listOf(PreviewRow("Passport", true), PreviewRow("Sunscreen", false), PreviewRow("", false)),
            previewRows("☑ Passport\n☐ Sunscreen\n☐"),
        )
        assertEquals(listOf(PreviewRow("plain line", null)), previewRows("plain line\n\n"))
        assertEquals(6, previewRows(List(20) { "☐ item $it" }.joinToString("\n")).size)
        assertTrue(previewRows("").isEmpty())
    }

    @Test
    fun theEditorSaysSavedOnlyWhenEverythingIsSaved() {
        assertEquals("Saving…", editorStatus(saving = true, loading = false, changed = true, kept = true))
        assertEquals("Saves when you close it", editorStatus(saving = false, loading = false, changed = true, kept = true))
        assertEquals("Saved", editorStatus(saving = false, loading = false, changed = false, kept = true))
        assertEquals("", editorStatus(saving = false, loading = false, changed = false, kept = false), "an untouched new note")
        assertEquals("", editorStatus(saving = false, loading = true, changed = false, kept = true))
    }

    @Test
    fun turningAChecklistIntoANoteSaysTheTicksGo() {
        assertEquals("Turn it into a note?", TICKS_LOST.title)
        assertTrue("keeps no ticks" in TICKS_LOST.body)
    }

    @Test
    fun aTickedItemStaysWhereItIsUntilItIsLetGo() {
        val rows = listOf(EditableRow(1, "a", false), EditableRow(2, "b", true), EditableRow(3, "c", false))
        val (todo, done) = checklistSections(rows, emptyMap())
        assertEquals(listOf(1L, 3L), todo.map { it.key })
        assertEquals(listOf(2L), done.map { it.key })

        // "a" has just been ticked, "b" just unticked: both stay put while held.
        rows[0].done = true
        rows[1].done = false
        val held = mapOf(1L to false, 2L to true)
        assertEquals(listOf(1L, 3L), checklistSections(rows, held).first.map { it.key })
        assertEquals(listOf(2L), checklistSections(rows, held).second.map { it.key })

        // Let go: each moves, and the note's own order is untouched.
        assertEquals(listOf(2L, 3L), checklistSections(rows, emptyMap()).first.map { it.key })
        assertEquals(listOf(1L), checklistSections(rows, emptyMap()).second.map { it.key })
        assertEquals(listOf(1L, 2L, 3L), rows.map { it.key })
        assertEquals("Done · 2", doneHeading(2))
        assertEquals(480L, TICK_HOLD_MS)
    }

    @Test
    fun theAttachSheetOffersEveryWayOnceWithItsOwnWords() {
        assertEquals(NoteAddSource.entries.toList(), ATTACH_OPTIONS.map { it.source })
        assertEquals(ATTACH_OPTIONS.size, ATTACH_OPTIONS.map { it.label }.toSet().size)
        assertNotEquals(ATTACH_OPTIONS[0].description, ATTACH_OPTIONS[1].description)
        assertTrue("does not delete" in ATTACH_NOTE)
        assertEquals("Add", attachCountLabel(0))
        assertEquals("Add 3", attachCountLabel(3))
    }

    private fun aFile(mime: String, source: Long = ItemV2.SOURCE_IMPORT, size: Long = 10) = ItemV2(
        id = ObjectId.of(ByteArray(16) { 7 }), thumbId = ObjectId.of(ByteArray(16) { 0x7f }),
        mediaType = ItemV2.MEDIA_FILE, mimeType = mime,
        plaintextSize = size, createdAt = 0, addedAt = 0, width = 0, height = 0, durationMs = 0,
        albumIds = emptyList(), modifiedOnImport = false, originalName = "Lease.pdf", source = source,
    )
}
