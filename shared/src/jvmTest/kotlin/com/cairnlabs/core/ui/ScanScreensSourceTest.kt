package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P34.5: the doc scan's screens, read as text (they cannot run on a JVM): the spec's words are in the code, every
 * button says what it does, and nothing opens a window of its own, so FLAG_SECURE covers it all (rule 4).
 */
class ScanScreensSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val main = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    private fun text(path: String) = main.resolve(path).readText().replace("\r\n", "\n")

    private val screens = text("ui/ScanScreens.kt")
    private val markup = text("ui/ScanMarkup.kt")
    private val tools = text("ui/ScanTools.kt")
    private val editor = text("ui/ScanEditor.kt")
    private val topBar = text("ui/CameraTopBar.kt")
    private val files = text("ui/FileScreens.kt")
    private val app = text("VaultApp.kt")

    /** Every window the scanner could draw in: the new files, the scan screens and the camera's top bar. */
    private val drawn = mapOf("ScanScreens.kt" to screens, "ScanMarkup.kt" to markup, "ScanTools.kt" to tools, "CameraTopBar.kt" to topBar, "ScanEditor.kt" to editor)
        .mapValues { (_, source) -> code(source) }

    /** The code without comments, so a KDoc that names a rule does not count as breaking it. */
    private fun code(source: String): String =
        source.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }

    @Test
    fun theNewScreensOpenNoWindowOfTheirOwn() {
        val banned = listOf(
            "Popup(", "DropdownMenu(", "ModalBottomSheet(", "AlertDialog(", "androidx.compose.ui.window", "Activity", "WindowManager",
            "FLAG_SECURE", "SecureOff", "securePolicy", "SecureFlagPolicy", "DialogProperties",
        )
        for ((name, source) in drawn) {
            for (word in banned) assertFalse(word in source, "$name: $word")
            // The only windows are VaultSheet and VaultDialog, which keep the app window's secure flag.
            assertFalse(Regex("(?<![A-Za-z])Dialog\\(").containsMatchIn(source), "$name opens a Dialog")
        }
        assertTrue("VaultSheet(" in tools && "VaultSheet(" in markup)
    }

    @Test
    fun theCameraSaysWhatEachDocScanButtonDoes() {
        assertTrue("\"Auto scan, on\"" in topBar && "\"Auto scan, off\"" in topBar)
        assertEquals(listOf("Torch on", "Flash auto", "Flash on", "Flash off"), listOf("Torch on", "Flash auto", "Flash on", "Flash off").filter { "\"$it\"" in screens })
        assertTrue("\"ID card, off\"" in screens && "\"ID card, the front\"" in screens && "\"ID card, the back\"" in screens)
        assertTrue("model.cycleScanFlash()" in topBar && "model.toggleAutoScan()" in topBar && "scan.startCard()" in topBar && "scan.cancelCard()" in topBar)
        // The Auto word stops growing at 1.15 so the bar keeps its shape.
        assertTrue("CappedText(BAR_FONT_SCALE)" in topBar.substringAfter("private fun DocScanButtons("))
    }

    @Test
    fun theSpecsWordsAreInTheCode() {
        for (line in listOf(
            "Page found · tap the shutter", "Hold steady", "Page found · hold still", "Looking for the page…", "Starting the camera…",
            "Putting both sides on one page…", "Hold still…", "ID card · fit the front in the box", "Now the back · fit it in the box",
            "Auto scan on · hold the page still", "Auto scan off · tap the shutter", "Flash auto · fires when it's dark",
            "Flash on for every page", "Torch on while you frame", "ID card · front, then back, on one page",
            "ID card off · the front stays as a page", "Both sides on one page", "Couldn't put the sides together. The front is kept as a page.",
            "The camera didn't take the photo. Try again.", "No page found. Drag the corners onto it.", "Both sides are already on one page.",
            "No page found in this photo", "Small is for sending. High keeps the most detail.", "Watermark every page",
            "Words printed faintly across each page", "The saved PDF has them too.",
        )) {
            assertTrue("\"$line\"" in screens, line)
        }
        for (line in listOf(
            "Drag over what to hide. Nothing under the box is saved.", "Drag to move · pull a corner to resize", "Drag to place it · pull a corner to resize",
            "Sign with your finger", "Used on this scan only. It's forgotten when the scan is saved or closed.", "\"Clear\"", "\"Use\"",
        )) {
            assertTrue(line in markup, line)
        }
        for (line in listOf(
            "Combine with another scan", "Its pages go after this one's. The other scan moves to Recently deleted.", "Move pages to a new PDF",
            "Tap the pages to move. They keep their order, and at least one stays. The old copy goes to Recently deleted.", "Second half",
        )) {
            assertTrue(line in tools, line)
        }
        // The edit page's four tools say what they do.
        for (line in listOf("Turn the page", "Find the edges again", "Use the whole photo", "Black out or sign", "Picked")) {
            assertTrue("\"$line\"" in screens, line)
        }
    }

    @Test
    fun theMarkupToolsSayWhatTheyDo() {
        for (line in listOf("Black out part of the page", "Add your signature", "Undo the last change", "Delete the selected mark", "Sign again")) {
            assertTrue("\"$line\"" in markup, line)
        }
        // The page under the marks has none of them, and Back keeps them: they go to the model at each change.
        assertTrue("model.setMarks(emptyList())" in markup && "model.setMarks(next)" in markup)
        assertTrue("model.useSignature(signature)" in markup)
        // The pad's own points are wiped as it closes.
        assertTrue("fill(0f)" in markup.substringAfter("fun SignaturePad("))
    }

    @Test
    fun theOneWindowNeverTakesThePagesMarksOffToDrawThePage() {
        // P36.9: the page's marks are what a save burns in, and Next is there while Mark up is open. So the picture is
        // asked for without them, and they are written only as the owner changes them: never emptied, never on dispose.
        val code = code(editor)
        val stage = code.substringAfter("private fun MarkStage(").substringBefore("private val THUMB_WIDTH")
        assertTrue("model.requestPreview(withMarks = false)" in stage)
        assertTrue("marks = page.marks" in stage)
        assertFalse("setMarks(emptyList" in code)
        assertFalse("DisposableEffect" in code)
        assertFalse("onDispose" in code)
        assertEquals(2, Regex("model\\.setMarks\\(").findAll(code).count(), "one for a change, one for its Undo")
        assertTrue("model.setMarks(next)" in code && "model.setMarks(back)" in code)
        for (line in listOf("Back", "Turn the page", "Black out or sign", "Retake this page", "Delete this page", "Add a page", "Move earlier", "Move later", "Delete the selected mark", "Sign again")) {
            assertTrue("\"$line\"" in code, line)
        }
        // Every drag of a corner, an edge or a mark is one change, ended however the gesture ends.
        assertEquals(2, Regex("model\\.startDrag\\(\\)").findAll(screens).count())
        assertEquals(2, Regex("\\} finally \\{\\s+lift\\(\\)").findAll(screens).count())
        assertTrue("if (down) model.startDrag() else model.endDrag()" in code)
        assertTrue("if (moved) dragNow.value(false)" in markup.substringAfter("finally {"))
    }

    @Test
    fun aChangedScanOfAPhotoAsksBeforeItCloses() {
        val layer = app.substringAfter("GalleryParts.ViewerScanLayer(").substringBefore("private fun GalleryParts.ShareLayer(")
        assertTrue("val close = { if (scan.wouldLoseChanges) asking = true else viewerScan = null }" in layer)
        assertTrue("!scan.back() -> close()" in layer && "onClose = close" in layer)
        assertTrue("DiscardScanSheet(" in layer)
    }

    @Test
    fun combineAndSplitAreRowsOfAScansMenuInFiles() {
        assertTrue("scanTools?.takeIf { it.offersCombine(item) }" in files && "COMBINE_ROW" in files)
        assertTrue("scanTools?.takeIf { it.offersSplit(item) }" in files && "SPLIT_ROW" in files)
        assertTrue("ScanToolsSheets(scanTools)" in app)
        assertTrue("scanTools = scanTools" in app, "the Files list and the reader's menu both pass them")
        assertEquals(2, Regex("scanTools = scanTools").findAll(app).count())
    }

    @Test
    fun theFiveLooksFitA360DpPhone() {
        // Five tiles and four 8 dp gaps: 312 dp of the 328 a 360 dp phone leaves between its edges.
        assertEquals(56, lookTileSize(360f))
        assertEquals(312, 5 * lookTileSize(360f) + 4 * 8)
        assertTrue(5 * lookTileSize(360f) + 4 * 8 <= 328)
        assertEquals(64, lookTileSize(412f))
        assertEquals(56, lookTileSize(380f))
        // P34.6: the 7T at its largest display size is 320 dp wide: all five still have the same width.
        assertTrue(5 * lookTileSize(320f) + 4 * lookTileGap(320f) <= 288)
        assertEquals(8, lookTileGap(360f))
    }

    @Test
    fun aMarkedPageShowsAPenOnThePagesGrid() {
        assertTrue("page.marks.isNotEmpty()" in screens.substringAfter("private fun PageCard("))
        assertTrue("pageCardDescription(number, page.marks.isNotEmpty())" in screens)
    }
}
