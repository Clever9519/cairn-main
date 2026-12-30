package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Screen 7 of docs/ios/SCREENS_TO_REVIEW.md, Notes and Files: what must hold whatever they look like. */
class IosWideTabsSourceTest {
    private val root = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private fun swift(path: String) = root.resolve("iosApp/Cairn/$path").readText().replace("\r\n", "\n")
    private fun kotlin(path: String) = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/$path").readText().replace("\r\n", "\n")
    private fun count(text: String, part: String) = text.split(part).size - 1

    private val wide = "private var wide: Bool { widthClass == .regular && room >= 700 }"

    /** A fold must not close the note or what it asks: one editor, one owner, in a stack that stands on both layouts. */
    @Test
    fun oneNoteEditorAboveTheLayoutSwitch() {
        val notes = swift("Notes/NotesScreen.swift")
        assertTrue(wide in notes, "size class and the room there is")
        assertEquals(1, count(notes, "@State private var editor: SessionBox<IosNoteEditor>?"))
        assertEquals(1, count(notes, "NoteEditorScreen("))
        val body = notes.substringAfter("var body: some View {").substringBefore("private var list: some View {")
        assertEquals(1, count(body, "NoteEditorScreen("))
        assertEquals(2, count(body, "NavigationStack {"), "the list's column, and the note's stack")
        assertEquals(1, count(body.substringBefore("// The note's own stack"), "if wide {"))
        assertTrue("if wide {" !in body.substringAfter(".navigationDestination("), "nothing switches round the note's page")
        assertEquals(1, count(body, ".navigationDestination("), "one destination chooses between Recently Deleted and the note")
        assertTrue(Regex("""ZStack \{\s+if wide \{""").containsMatchIn(body) && "Group {" !in body, "it sits on a view that a fold doesn't switch")
        assertEquals(2, count(body, ".frame(maxWidth: .infinity)"), "even halves")
        assertTrue(Regex("""NoteEditorScreen\(gallery: gallery, box: shown\) \{ closeEditor\(\) }\s+\.environment\(\\\.noteBeside, wide\)""").containsMatchIn(body))
    }

    @Test
    fun aNoteBesideTheListHasNoWayBackAndLeavesBySavingFirst() {
        val editor = swift("Notes/NoteEditorScreen.swift")
        assertTrue(Regex("""if !beside \{\s+ToolbarItem\(placement: \.topBarLeading\) \{\s+Button\(T\.SAVE_AND_CLOSE""").containsMatchIn(editor))
        val notes = swift("Notes/NotesScreen.swift")
        assertTrue("open.session.saveAndSwitch {" in notes)
        assertEquals(1, count(notes, "show(made)\n        }\n    }\n\n    private func start"), "another note opens only after this one")
        assertEquals(2, count(notes, "leave {\n            guard let made = tab."))
        assertTrue("askDelete(card.key)" in notes && "leave { delete = [open.key ?? key] }" in notes)
        assertTrue("model.closeFully({ vault.isLocked }, then)" in kotlin("session/IosNotesTab.kt"), "what is typed during the save is saved too")
    }

    /** A fold, or full screen, must not close the file or lose the place in it. */
    @Test
    fun oneReaderSessionWithItsPlaceAboveTheLayoutSwitch() {
        val files = swift("Files/FilesScreen.swift")
        assertTrue(wide in files, "size class and the room there is")
        assertEquals(1, count(files, "@State private var places = ReaderPlaces()"))
        assertTrue("private var covered: Bool { tab.readerKey != nil && (!wide || full) }" in files, "full screen or beside, never both")
        assertEquals(2, count(files, "ReaderScreen("))
        assertEquals(2, count(files, "let kept = places.of(tab.readerKey)"), "another file never gets the last one's place")
        assertEquals(2, count(files, ".id(ObjectIdentifier(kept))"))
        assertTrue("} else if !covered {" in files)
        assertTrue("set: { if !\$0 && places.covers { tab.closeReader() } }" in files, "a cover that only gives way to the column closes nothing")
        val body = files.substringAfter("private var columns: some View {").substringBefore("private var asking")
        assertEquals(1, count(body, "NavigationStack {"), "the list stands on both layouts")
        assertTrue("if wide {" !in body.substringBefore("NavigationStack {"))
        assertEquals(2, count(body, ".frame(maxWidth: .infinity)"), "even halves")
        val open = kotlin("session/IosFilesTab.kt").substringAfter("private fun openOne(").substringBefore("\n    }")
        assertTrue("closeReader()" in open && open.indexOf("closeReader()") < open.indexOf("tab.open(item)"), "the file open now goes first")
        assertEquals(1, count(kotlin("session/IosFilesTab.kt"), "tab.open(item)"))
        assertTrue("show.open?.let(::openOne)" in kotlin("session/IosFilesTab.kt"))
    }

    @Test
    fun aFileBesideTheListHasNoCloseAndTheTabAsksItsQuestions() {
        val reader = swift("Files/ReaderScreen.swift")
        assertTrue(Regex("""if !beside \{\s+ToolbarItem\(placement: \.cancellationAction\) \{\s+Button\(T\.CLOSE""").containsMatchIn(reader))
        assertTrue("active: !beside, share: share" in reader)
        assertTrue(".sheet(item: beside ? Binding<KeyTarget?>.constant(nil) : details)" in reader)
        assertTrue("NamePromptAlert(prompt: beside ? .constant(nil) : prompt)" in reader)
        val files = swift("Files/FilesScreen.swift")
        assertTrue("actions: tab.actions, watch: box.watch, active: !covered" in files)
        assertEquals(5, count(files, "set: { if \$0 != nil || places.covers == toCover {"), "a reader no longer in charge takes no question away")
    }

    /** A lock must end a PDF's search, and no file stays open behind another tab. */
    @Test
    fun leavingTheFilesTabClosesTheReader() {
        val files = swift("Files/FilesScreen.swift")
        val leaving = files.substringAfter(".onDisappear {").substringBefore("private var columns")
        assertTrue("places.forget()" in leaving && "tab.leaveReader()" in leaving)
        // Also a file still being opened: it may not turn up behind the other tab.
        val leave = kotlin("session/IosFilesTab.kt").substringAfter("fun leaveReader() {").substringBefore("\n    }")
        assertTrue("tab.leave()" in leave && "closeReader()" in leave)
        assertTrue("state.control.stop()" in files.substringAfter("func forget() {").substringBefore("\n    }"))
    }

    /** A note typed in a file's Details is not lost with the sheet at a fold. */
    @Test
    fun whatIsTypedInDetailsOutlivesTheSheet() {
        val flows = swift("Tabs/ItemFlows.swift")
        assertTrue("note = typed?.text ?? start" in flows && "typed?.text = now" in flows)
        assertTrue("let typed = TypedName()" in flows.substringAfter("struct KeyTarget").substringBefore("\n}"))
        assertTrue("typed: target.typed" in swift("Files/FilesScreen.swift") && "typed: \$0.typed" in swift("Files/ReaderScreen.swift"))
    }
}
