package com.cairnlabs.core.smart.text

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * PDF text (2026-12-25), read as source: no file is written on the way (rule 6), the text layer stays in byte arrays,
 * pages are drawn only in the isolated process, and copying goes through the viewer's sensitive clipboard path.
 */
class PdfTextSourceTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private fun text(path: String) = File(root, path).readText()

    private val common = "shared/src/commonMain/kotlin/com/cairnlabs/core"
    private val android = "shared/src/androidMain/kotlin/com/cairnlabs/core"

    @Test
    fun nothingOnTheWayWritesAFile() {
        val files = listOf(
            "$common/smart/text/PdfText.kt", "$common/smart/text/PdfLines.kt", "$common/smart/text/TextModel.kt",
            "$common/ui/PdfTextScreens.kt", "$android/smart/text/AndroidPdfPictures.kt",
            "shared/src/jvmSharedMain/kotlin/com/cairnlabs/core/smart/text/PdfInflate.jvmShared.kt",
        )
        for (path in files) {
            val source = text(path)
            for (word in listOf("FileOutputStream", "createTempFile", "cacheDir", "filesDir", "openFileOutput", "MediaStore", "RandomAccessFile")) {
                assertFalse(word in source, "$word in $path")
            }
            assertFalse(Regex("\\bjava\\.io\\.File\\b|\\bFile\\(").containsMatchIn(source), "a file in $path")
        }
    }

    @Test
    fun theTextViewsBarIconsFollowTheTheme() {
        val app = text("$common/VaultApp.kt")
        assertTrue("OpenFile.Pdf && !beside && !pdfTextUp)" in app, "not the dark reader's icons over the Text view")
        assertTrue("onDispose { pdfTextUp = false }" in app)
    }

    @Test
    fun theTextLayerIsNeverAString() {
        val parser = text("$common/smart/text/PdfText.kt")
        assertFalse("decodeToString" in parser)
        assertFalse("String(" in parser)
        assertFalse("Charsets" in parser)
    }

    @Test
    fun pagesAreDrawnOnlyInTheSandboxFromMemory() {
        val pictures = text("$android/smart/text/AndroidPdfPictures.kt")
        assertFalse("PdfRenderer" in pictures, "never in the app's own process")
        assertTrue("memfd_create" in pictures && "sandbox.pdfPage(" in pictures)
        assertTrue("wipeAndClose(memory" in pictures.substringAfter("override fun close()"))
        val host = text("$android/AndroidAppHost.kt")
        assertTrue("AndroidPdfPictures.open(decodeSandbox" in host.substringAfter("private fun pdfPictures("))
        val service = text("androidApp/src/main/kotlin/app/fl/ImageWork.kt")
        assertTrue("SandboxProtocol.PDF_PAGE ->" in service && "PdfRenderer(memory)" in service)
    }

    @Test
    fun theSandboxGetsAReadOnlyPdfAndADeadline() {
        val pictures = text("$android/smart/text/AndroidPdfPictures.kt")
        assertTrue("OsConstants.O_RDONLY" in pictures && "F_SEAL_WRITE" in pictures, "read-only, or sealed against writing")
        assertTrue("sandbox.pdfPage(shared" in pictures, "never the writable descriptor unless sealed")
        val sandbox = text("$android/sandbox/DecodeSandbox.kt").substringAfter("fun pdfPage(")
        assertTrue("Deadline(service)" in sandbox.substringBefore("service.transact(") && "deadline.passed" in sandbox && "pdfFault = true" in sandbox)
        val deadline = sandbox.substringAfter("private inner class Deadline(")
        assertTrue("finished.await(TIMEOUT_MS" in deadline && "stopProcess(service)" in deadline)
    }

    @Test
    fun contentStringsInDictionariesAreWipedAndShowTextChecksTheLock() {
        assertTrue("is Dict -> o.map.values.forEach(::wipeObj)" in text("$common/smart/text/PdfText.kt"))
        val host = text("$android/AndroidAppHost.kt").substringAfter("override fun pdfText(").substringBefore("\n    }\n")
        assertTrue("if (vault.isLocked) null else" in host)
        val shown = text("$common/smart/text/PdfLines.kt").substringAfter("object PdfShownText")
        assertTrue(Regex("check\\(!vault.isLocked\\)[^\\n]*\\n[^\\n]*decodeToString").findAll(shown).count() == 2, "checked before each decode")
    }

    /** Selected text is copied through the app's own path, and its menu hands nothing to another app. */
    @Test
    fun selectionCopiesThroughTheSensitiveClipboard() {
        val selection = text("$common/ui/PrivateSelection.kt")
        assertTrue("LocalClipboard provides own" in selection && "SelectionContainer(" in selection)
        assertTrue("it.key == TextContextMenuKeys.CopyKey || it.key == TextContextMenuKeys.SelectAllKey" in selection)
        val screen = text("$common/ui/PdfTextScreens.kt")
        assertTrue("PrivateSelection({ onCopy(it, false) }" in screen && "SelectionContainer" !in screen)
    }

    @Test
    fun copyingUsesTheSensitiveClipboardAndTheReaderOffersItsText() {
        val copy = text("$android/AndroidAppHost.kt").substringAfter("override fun copyText(").substringBefore("\n    }\n")
        assertTrue("SensitiveClip.copy(" in copy && "isUnlocked" in copy)
        val layer = text("$common/VaultApp.kt").substringAfter("private fun GalleryParts.FileReaderLayer(").substringBefore("\n}\n")
        assertTrue("ReaderModeSwitch(" in layer && "PdfTextScreen(" in layer)
        assertTrue("host.textReadingAvailable && vault.textReadingOn" in layer, "only while text reading is on")
        assertTrue("if (pdfText.open) pdfText.close() else filesTab.closeReader()" in layer, "Back goes to Pages first")
    }
}
