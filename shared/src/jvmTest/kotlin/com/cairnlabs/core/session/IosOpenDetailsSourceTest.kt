package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Owner's choice 11 (2026-12-30): how the iPhone uses [OpenDetails]. Read as text: neither Kotlin/Native nor Swift runs on a PC. */
class IosOpenDetailsSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ios = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private val host by lazy { code(ios.resolve("IosAppHost.kt")) }

    private fun swift(path: String) = code(root.resolve("iosApp/Cairn/$path"))

    @Test
    fun everyLockSavesWhatIsTypedWithTheNotesInOneWait() {
        assertTrue("OpenDetails(worker, main) { area, text -> nav.sayLate(area, text) }" in host)
        val lock = host.substringAfter("internal fun saveOpenNote()").substringBefore("\n    }")
        assertTrue("val notes: (() -> Unit) -> Boolean = { done -> openNotes.saveAtLock { done() } }" in lock)
        assertTrue("if (openDetails.saveAtLock(notes) {" in lock)
        assertEquals(1, Regex("dispatch_semaphore_wait\\(").findAll(lock).count(), "no wait added on top")
        assertTrue("openDetails.locked()" in host.substringAfter("lock.manager.addLockListener {").substringBefore("main {"), "inside the lock")
    }

    @Test
    fun leavingTheAppSavesThemInTheNotesOwnTime() {
        val leaving = host.substringAfter("private fun saveBeforeLock(").substringBefore("\n    }")
        val asked = leaving.indexOf("val details = openDetails.saveNow()")
        val waited = leaving.indexOf("if (!wait({ forNotes }, openNotes::saveNow) && details) wait({ forNotes }, openDetails::behind)")
        assertTrue(asked in 0 until waited, "one wait for both, or for the details alone")
        assertTrue("): Boolean {" in leaving.substringAfter("fun wait(").substringBefore("dispatch_semaphore_create"))
    }

    @Test
    fun everyTabsSheetIsHeldAndSavesByTheTabsOwnWay() {
        val saves = mapOf(
            "IosFilesTab.kt" to "tab.setNote(it, text)", "IosAudioTab.kt" to "library.setNote(it, text)",
            "IosFound.kt" to "saveNote(key, text)", "IosGallery.kt" to "saveInfoFromViewer(host, vault, model, photo.id, note, name, { problem = model.albumError }, ended)",
        )
        for ((file, save) in saves) {
            val open = code(ios.resolve("session/$file")).substringAfter("fun openDetails(key: String): TypedDetails?").substringBefore("\n    }")
            assertTrue("host.openDetails.open" in open && save in open, file)
        }
        val photos = code(ios.resolve("session/IosGallery.kt")).substringAfter("fun openDetails(key: String): TypedDetails?").substringBefore("\n    }")
        assertEquals(1, Regex("item\\(key\\)").findAll(photos).count(), "as it opens; a photo that left the list on screen is still saved")
        val found = code(ios.resolve("session/IosFound.kt")).substringAfter("private fun saveNote(").substringBefore("\n    }")
        assertTrue("change { if (vault.items.any { it.id == item.id && it.caption != clean }) vault.setCaption(item.id, clean) }" in found, "compared behind the saves before it")
        assertTrue("ended = ended," in code(ios.resolve("session/IosViewer.kt")).substringAfter("fun saveInfoFromViewer("))
    }

    @Test
    fun theSheetsTypeIntoItAndLetGoInsideTheLock() {
        val sheet = swift("Tabs/ItemFlows.swift").substringAfter("struct DetailsSheet: View {").substringBefore("\n}\n")
        assertTrue("held.typed(note: now)" in sheet.substringAfter(".onChange(of: note)").substringBefore(".onDisappear"))
        val gone = sheet.substringAfter("details.onForgotten = {").substringBefore("}")
        assertTrue("typed?.text = nil" in gone && "note = \"\"" in gone)
        assertTrue("held?.close()" in sheet.substringAfter(".onDisappear {").substringBefore("\n        }"))
        for (path in listOf("Files/FilesScreen.swift", "Audio/AudioScreen.swift", "Search/SearchPage.swift", "Search/SearchRecording.swift")) {
            val made = swift(path).substringAfter("DetailsSheet(\n").substringBefore("\n        )\n")
            assertTrue(Regex("open: \\{ (tab|finder)\\.openDetails\\(key: (target\\.)?key\\) \\}").containsMatchIn(made), path)
        }
        val info = swift("Photos/WhoInfo.swift")
        assertTrue(".onChange(of: draft.note) { _, _ in draft.typed() }" in info && ".onChange(of: draft.name) { _, _ in draft.typed() }" in info)
        val forgotten = info.substringAfter("details.onForgotten = { [weak self] in").substringBefore("}")
        assertTrue("self?.note = \"\"" in forgotten && "self?.name = \"\"" in forgotten)
        val apps = root.resolve("iosApp/Cairn").walk().filter { it.extension == "swift" }.joinToString("\n") { it.readText() }
        assertFalse(Regex("\\.(saveNote|saveInfo)\\(").containsMatchIn(apps), "no sheet saves behind its back")
    }
}
