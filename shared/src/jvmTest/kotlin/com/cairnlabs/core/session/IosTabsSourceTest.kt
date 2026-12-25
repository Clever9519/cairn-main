package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.12: the iPhone's SwiftUI Audio, Files and Notes tabs, read as text (Swift cannot be compiled on a PC).
 * - Every Kotlin name they call exists, with the same argument labels, so a rename breaks here and not on the Mac.
 * - Originals are deleted only by the owner's tap; closing the question any other way keeps them.
 * - Nothing is logged, copied or kept outside memory; private fields; a PDF opens no link and gives out no text.
 */
class IosTabsSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val bridges = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/session")

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private val swift: Map<String, String> by lazy {
        listOf("Tabs", "Audio", "Files", "Notes")
            .flatMap { root.resolve("iosApp/Cairn/$it").listFiles { f -> f.name.endsWith(".swift") }!!.toList() }
            .associate { it.name to code(it) }
    }

    private fun kotlinClass(file: String, name: String): String =
        code(bridges.resolve("$file.kt")).substringAfter("class $name internal constructor").substringBefore("\n}\n")

    /** Every `receiver.member` and `receiver.member(label: …)` in [text] is in the Kotlin class [body]. */
    private fun assertCalls(where: String, text: String, receiver: String, body: String) {
        for (m in Regex("(?<![\\w.])${Regex.escape(receiver)}\\.(\\w+)(\\((\\w+):|\\()?").findAll(text.replace(Regex("systemImage: \"[^\"]*\""), ""))) {
            val member = m.groupValues[1]
            val label = m.groupValues[3]
            // Overloads (setFavourite(key:on:) and setFavourite(keys:on:)) are separate Swift names: any one may match.
            val labels = Regex("\\bfun $member\\((\\w*)").findAll(body).map { it.groupValues[1] }.toList()
            val property = Regex("\\bva[lr] $member\\b").containsMatchIn(body)
            assertTrue(labels.isNotEmpty() || property, "$where: $receiver.$member is not in Kotlin")
            if (label.isNotEmpty()) assertTrue(label in labels, "$where: $receiver.$member's first label $label is not one of $labels")
        }
    }

    /** What a lock lost goes through `AppNav.sayLate`, which holds it for its own vault: a decoy never shows it. */
    @Test
    fun noIphoneCodeWritesTheNoticeItself() {
        val dir = root.resolve("shared/src/iosMain/kotlin")
        val writes = dir.walkTopDown().filter { it.name.endsWith(".kt") }
            .flatMap { f -> Regex("""nav\.notice = (?!null)""").findAll(f.readText()).map { f.name } }.toList()
        assertEquals(emptyList(), writes)
    }

    @Test
    fun everyKotlinNameTheScreensUseExists() {
        val audio = kotlinClass("IosAudioTab", "IosAudioTab")
        val recorder = kotlinClass("IosAudioTab", "IosRecorder")
        val files = kotlinClass("IosFilesTab", "IosFilesTab")
        val notes = kotlinClass("IosNotesTab", "IosNotesTab")
        val editor = kotlinClass("IosNotesTab", "IosNoteEditor")
        val actions = kotlinClass("IosItemActions", "IosItemActions")
        val adding = kotlinClass("IosItemActions", "IosFileAdding")
        assertCalls("AudioScreen", swift.getValue("AudioScreen.swift"), "tab", audio)
        assertCalls("SoundPlayer", swift.getValue("SoundPlayer.swift"), "tab", audio)
        assertCalls("RecorderScreen", swift.getValue("RecorderScreen.swift"), "recorder", recorder)
        assertCalls("FilesScreen", swift.getValue("FilesScreen.swift"), "tab", files)
        assertCalls("ReaderScreen", swift.getValue("ReaderScreen.swift"), "tab", files)
        assertCalls("NotesScreen", swift.getValue("NotesScreen.swift"), "tab", notes)
        assertCalls("NoteEditorScreen", swift.getValue("NoteEditorScreen.swift"), "note", editor)
        assertCalls("ItemFlows", swift.getValue("ItemFlows.swift"), "actions", actions)
        assertCalls("ItemFlows", swift.getValue("ItemFlows.swift"), "adding", adding)
        for ((name, text) in swift) {
            assertCalls(name, text.replace("tab.actions.", "shared_actions."), "shared_actions", actions)
        }
        assertCalls("SoundPlayer", swift.getValue("SoundPlayer.swift"), "sound", kotlinClass("IosSound", "IosSound"))
    }

    @Test
    fun theJournalsMenuHasSelectSortAndShow() {
        // Owner, iPhone 12, build 17: it had only Recently Deleted.
        val menu = swift.getValue("NotesScreen.swift").substringAfter("private var moreMenu").substringBefore("private var buttons")
        val journal = menu.substringAfter("if tab.journalOn {").substringBefore("} else {")
        for (part in listOf("selecting = true", "tab.setJournalSort(index:", "tab.setJournalShow(index:")) assertTrue(part in journal, part)
        assertTrue("showDeleted = true" in menu)
        val tab = kotlinClass("IosNotesTab", "IosNotesTab")
        val watched = tab.substringAfter("fun watched()").substringBefore("return null")
        assertTrue("journalSortIndex" in watched && "journalShowIndex" in watched)
        assertTrue("if (journalOn) shownDays()" in tab.substringAfter("fun selectAll()"))
    }

    @Test
    fun everyWordExists() {
        val tab = bridges.resolve("IosItemActions.kt").readText().substringAfter("object TabWords")
        val gallery = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/GalleryWords.kt").readText().substringAfter("object GalleryWords")
        for ((name, text) in swift + ("PhotosHome.swift" to code(root.resolve("iosApp/Cairn/Photos/PhotosHome.swift")))) {
            for (m in Regex("\\b([TW])\\.([A-Z][A-Z0-9_]+)\\b").findAll(text)) {
                val words = if (m.groupValues[1] == "T") tab else gallery
                assertTrue(Regex("const val ${m.groupValues[2]}\\b").containsMatchIn(words), "$name: ${m.value}")
            }
        }
    }

    @Test
    fun originalsAreDeletedOnlyByTheOwnersTap() {
        val flows = swift.getValue("ItemFlows.swift")
        assertEquals(1, Regex("deleteOriginals\\(\\)").findAll(swift.values.joinToString("\n")).count())
        assertTrue("Button(T.DELETE_ORIGINALS_BUTTON, role: .destructive) { adding.deleteOriginals() }" in flows)
        assertTrue("get: { adding.asksAboutOriginals }, set: { _ in }" in flows, "only its three buttons answer it")
        assertTrue("Button(T.KEEP_ORIGINALS, role: .cancel) { adding.keepOriginals() }" in flows)
        val kotlin = kotlinClass("IosItemActions", "IosFileAdding")
        val never = kotlin.substringAfter("fun neverAskAboutOriginals()").substringBefore("\n    }")
        assertFalse("IosOriginals" in never || "deleteOriginals" in never, "Don't Ask Again keeps them")
        // Photos has no such question: the app has no access to the library.
        assertFalse("OriginalsQuestion(adding: note.photos" in swift.getValue("NoteEditorScreen.swift"))
    }

    @Test
    fun nothingIsLoggedCopiedOrStored() {
        for ((name, text) in swift) {
            for (banned in listOf(
                "print(", "NSLog", "os_log", "Logger(", "UIPasteboard", ".textSelection(.enabled)", "UserDefaults", "@AppStorage",
                "@SceneStorage", "FileManager", "PHPhotoLibrary", "write(to", "temporaryDirectory", "contentsOf:", "URLSession",
            )) {
                assertFalse(banned in text, "$name: $banned")
            }
        }
        // The one address opened is the phone's own Settings page, for the microphone.
        assertEquals(1, Regex("openURL\\(").findAll(swift.values.joinToString("\n")).count())
        assertTrue("UIApplication.openSettingsURLString" in swift.getValue("RecorderScreen.swift"))
    }

    @Test
    fun everyTextFieldIsPrivate() {
        for ((name, text) in swift) {
            if ("TextField(" in text || ".searchable(" in text) {
                assertTrue(".autocorrectionDisabled()" in text, "$name: no autocorrection")
                assertTrue(".writingToolsBehavior(.disabled)" in text, "$name: no Writing Tools")
            }
        }
    }

    @Test
    fun aPdfOpensNoLinkAndGivesOutNoText() {
        val reader = swift.getValue("ReaderScreen.swift")
        assertTrue("func pdfViewWillClick(onLink sender: PDFView, with url: URL) {}" in reader)
        assertTrue("override func canPerformAction(_ action: Selector, withSender sender: Any?) -> Bool { false }" in reader)
        assertTrue("drag.isEnabled = false" in reader)
    }

    @Test
    fun soundsAndRecordingsAreNeverFiles() {
        assertTrue("AVAudioPlayer(data: data" in swift.getValue("SoundPlayer.swift"))
        val capture = code(root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/audio/IosAudioCapture.kt"))
        for (banned in listOf("NSFileManager", "NSURL", "AVAudioRecorder", "writeToFile")) assertFalse(banned in capture, banned)
    }

    @Test
    fun theTabsCloseWhatTheyOpen() {
        val home = code(root.resolve("iosApp/Cairn/Photos/PhotosHome.swift"))
        for (box in listOf("box", "audio", "files", "notes")) assertTrue("$box?.close()" in home, box)
        assertTrue(".onDisappear { closePlayer() }" in swift.getValue("AudioScreen.swift"))
        assertTrue(".onDisappear { box.close() }" in swift.getValue("RecorderScreen.swift"))
        // Build 22: a slide out closes the note after the slide; the tab going closes it at once.
        val notes = swift.getValue("NotesScreen.swift")
        assertTrue(".onDisappear { closeEditor(now: true) }" in notes && "if now { return finish() }" in notes)
        assertTrue("closing.close()" in notes.substringAfter("private func closeEditor(now: Bool = false) {"))
        // Lock stands alone, top right, on each of them.
        for (name in listOf("AudioScreen.swift", "FilesScreen.swift", "ReaderScreen.swift", "NotesScreen.swift", "NoteEditorScreen.swift")) {
            assertTrue("ToolbarItem(placement: .topBarTrailing) { LockButton(gallery: gallery) }" in swift.getValue(name), name)
        }
    }

    @Test
    fun theSwitchIsOnlyOnTheIphonesStoragePage() {
        val page = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/StorageScreen.kt").readText()
        assertTrue("Offer to Delete Originals" in page && "if (asksAboutOriginals != null)" in page)
        assertFalse("asksAboutOriginals" in root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText())
    }
}
