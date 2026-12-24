package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.11: the iPhone's camera and scanner, read as text (neither Swift nor Apple's frameworks run on a PC).
 * - Nothing goes to Photos, a log, the clipboard or a file; only a recording has one, in `rec/` (iPhone rule 6).
 * - The scanner uses Apple's Vision and no corner model library (Owner, 2026-12-22); what it looks at is zeroed.
 * - Each view that reads Kotlin reads its watch; the camera's screen closes what it opens.
 * - A photo or a recording never starts without a live connection: Apple answers with an exception Kotlin cannot catch.
 */
class IosCameraSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private fun swift(name: String) = code(root.resolve("iosApp/Cairn/$name"))
    private fun kotlin(name: String) = code(root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/$name"))

    private val screens: Map<String, String> by lazy {
        root.resolve("iosApp/Cairn/Camera").listFiles { f -> f.name.endsWith(".swift") }!!.associate { it.name to code(it) }
    }

    @Test
    fun everyScreenIsThere() {
        assertEquals(
            setOf("CameraHome.swift", "CameraScreen.swift", "CameraPanel.swift", "CameraFinder.swift", "ScanFlow.swift", "ScanMarkup.swift", "ScanPhotos.swift"),
            screens.keys,
        )
    }

    @Test
    fun nothingLeavesMemory() {
        val all = screens + listOf("camera/IosCameraEngine.kt", "camera/IosCameraParts.kt", "scan/IosScanPlatform.kt", "scan/VisionCorners.kt", "session/IosCamera.kt", "session/IosScan.kt").associateWith(::kotlin)
        for ((name, text) in all) {
            for (banned in listOf("print(", "println(", "NSLog", "Logger(", "UIPasteboard", "UserDefaults", "@AppStorage", "@SceneStorage", "FileManager", "NSFileManager", "PHPhotoLibrary", "UIImageWriteToSavedPhotosAlbum", "onnx", "URLSession", "NSURLSession")) {
                assertFalse(banned in text, "$name: $banned")
            }
        }
        val engine = kotlin("camera/IosCameraEngine.kt")
        assertEquals(1, Regex("fileURLWithPath").findAll(engine).count(), "one file: the recording")
        assertTrue("\"\${VaultPaths.REC}/" in engine)
    }

    @Test
    fun textFieldsArePrivate() {
        for ((name, text) in screens) {
            val fields = Regex("TextField\\(").findAll(text).count()
            assertTrue(Regex("autocorrectionDisabled\\(\\)").findAll(text).count() >= fields, name)
            assertTrue(Regex("writingToolsBehavior\\(\\.disabled\\)").findAll(text).count() >= fields, name)
        }
    }

    @Test
    fun whatIsLookedAtIsZeroed() {
        val vision = kotlin("scan/VisionCorners.kt")
        assertTrue("memset(pixels, 0" in vision)
        assertTrue("frameArgb.fill(0)" in kotlin("camera/IosCameraEngine.kt"))
        assertTrue("clearPad()" in screens.getValue("ScanMarkup.swift") && "ink.wipe()" in screens.getValue("ScanMarkup.swift"))
    }

    @Test
    fun appleIsNeverAskedWithoutAConnection() {
        val engine = kotlin("camera/IosCameraEngine.kt")
        val photo = engine.substringAfter("private fun capture(").substringBefore("capturePhotoWithSettings")
        assertTrue("photoConnection()?.let { it.active && it.enabled } != true" in photo)
        val video = engine.substringAfter("override fun startRecording(").substringBefore("startRecordingToOutputFileURL")
        assertTrue("movieConnection()?.let { it.active && it.enabled } != true" in video)
    }

    @Test
    fun theRootShowsTheCameraOverEveryTab() {
        val app = swift("Screens/AppRoot.swift")
        assertTrue("CameraLayer(gallery: app.gallery)" in app)
        assertTrue("cameraKey" in app.substringAfter("var screenKey").substringBefore("var body"))
        val home = screens.getValue("CameraHome.swift")
        assertTrue("box?.close()" in home && "camera.close()" in home)
        val host = kotlin("IosAppHost.kt")
        assertTrue("override val cameraElsewhere" in host, "Compose draws no camera on iPhone")
        assertTrue("onMain: { tab.askForCamera() }" in swift("Photos/PhotosScreen.swift"))
    }

    @Test
    fun viewsThatReadKotlinReadTheirWatch() {
        for ((name, text) in screens) {
            for (part in text.split(Regex("\n(?:private )?struct ")).drop(1)) {
                if ("let box: CameraBox" !in part || "var body" !in part) continue
                val body = part.substringAfter("var body").take(260)
                assertTrue(Regex("(watch|live|scanWatch|scanLive)\\.tick").containsMatchIn(body), "$name: ${part.take(24)}")
            }
        }
    }

    /** Owner, iPhone 12, build 17: the buttons stayed as while opening until Auto was tapped. */
    @Test
    fun theCameraIsDrawnAgainWhenKotlinChanges() {
        val screen = screens.getValue("CameraScreen.swift")
        assertTrue(Regex("GeometryReader \\{ space in\\s*Watched\\(box\\.watch\\) \\{").containsMatchIn(screen))
    }

    /** Build 17: Photo to Doc scan and back changes no output, so the picture does not stop; quiet frames cost nothing. */
    @Test
    fun docScanDoesNotRestartThePicture() {
        val engine = kotlin("camera/IosCameraEngine.kt")
        val listener = engine.substringAfter("override fun setFrameListener(").substringBefore("private fun wipeFrames")
        assertFalse("rebind()" in listener)
        assertTrue("runFrames()" in listener)
        assertTrue("val wanted = frameListener != null" in engine.substringAfter("private fun runFrames()"))
    }

    /** Owner, build 18: "+" in Doc Scan, from Apple's Photos or the vault; read into memory, never a file. */
    @Test
    fun docScanAddsPhotosFromPhotosAndTheVault() {
        val stack = screens.getValue("ScanPhotos.swift")
        assertTrue("scan.pickFromPhotos()" in stack && "scan.openVaultList()" in stack)
        assertTrue("VaultPhotosSheet(box: box)" in screens.getValue("CameraScreen.swift"))
        assertTrue("!camera.scan.pickerOpen" in screens.getValue("CameraScreen.swift"), "the volume buttons take nothing under a picker")
        val host = kotlin("IosAppHost.kt").substringAfter("private val scanGallery").substringBefore("private val scanPlatform")
        assertTrue("photo.take()" in host && "photo.wipe()" in host)
        val picker = kotlin("imports/IosPickers.kt")
        assertTrue("PHPickerConfigurationSelectionOrdered" in picker && "scanRoom.coerceAtLeast(1)" in picker)
    }

    /** Owner, build 18: Video was narrow with black sides, and the buttons moved with the mode. */
    @Test
    fun theButtonsStandStillAndATallPictureKeepsItsWidth() {
        val layout = screens.getValue("CameraScreen.swift").substringAfter("private func upright(").substringBefore("private func sideways(")
        assertTrue("(tall ? 0 : bottom)" in layout)
        assertEquals(1, Regex("Spacer\\(").findAll(layout).count(), "one spacer: the bottom block is measured from the bottom")
        assertTrue("expectShape()" in kotlin("camera/IosCameraEngine.kt").substringAfter("override fun setMode(").substringBefore("override fun setRatio("))
    }

    /** P33.22 B: one window on iPhone, set where the scan is made and not by Android's new look, which stays off. */
    @Test
    fun theScannerIsOneWindowWithoutAndroidsNewLook() {
        val host = kotlin("IosAppHost.kt")
        val made = host.substringAfter("override fun newScan(").substringBefore("private val scanGallery")
        assertTrue(".also { it.oneWindow = true }" in made)
        assertFalse("emberUi" in host)
        val camera = code(root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt"))
            .substringAfter("made = host.newScan(vault)").substringBefore("made.setDestination(")
        assertTrue("if (host.emberUi) made.oneWindow = true" in camera, "the camera's layer does not switch it off again")
    }

    /** What the window draws is watched, or it is not drawn again (build 17). */
    @Test
    fun theScanWindowsStateIsWatched() {
        val scan = kotlin("session/IosScan.kt")
        val inCamera = scan.substringAfter("fun watchedInCamera()").substringBefore("fun watched()")
        for (read in listOf("model.undo", "model.hasCamera", "model.step")) assertTrue(Regex("(?m)^\\s*" + Regex.escape(read) + "$").containsMatchIn(inCamera), read)
        val all = scan.substringAfter("fun watched()").substringBefore("fun watchedLive()")
        assertTrue("watchedInCamera()" in all)
        for (read in listOf(
            "model.allPages", "model.undo", "model.redraw", "model.leftAlone", "model.view", "model.selectedId", "model.notice",
            "model.previewTurns", "model.looksTurns", "p.edgesMissing", "p.marks", "p.turns", "p.cover",
        )) assertTrue(Regex("(?m)^\\s*" + Regex.escape(read) + "$").containsMatchIn(all), read)
    }

    /** One drag is one Undo; Mark Up never takes the marks off the page to draw it without them. */
    @Test
    fun aDragIsOneChangeAndTheMarksStayOnThePage() {
        val scan = kotlin("session/IosScan.kt")
        val drag = scan.substringAfter("fun beginDrag()").substringBefore("fun dragCorner(")
        assertTrue("model.startDrag()" in drag.substringBefore("fun endDrag()") && "model.endDrag()" in drag.substringAfter("fun endDrag()"))
        assertEquals(2, Regex("dragFrom\\?\\.takeIf \\{ model\\.dragging \\}").findAll(scan).count(), "a drag never goes on onto another page")
        assertFalse("setMarks(emptyList())" in scan)
        assertTrue("requestPreview(withMarks = model.step != ScanStep.MARKUP)" in scan)
    }

    /** The microphone joins as soon as it is allowed, but never under a recording, which that would end. */
    @Test
    fun theFirstVideoHasSound() {
        val told = kotlin("camera/IosCameraEngine.kt").substringAfter("override fun microphoneAllowed()").substringBefore("override fun")
        assertTrue("rebind()" in told && "recordingEvents == null" in told)
    }

    @Test
    fun usageWordsAndFrameworks() {
        val plist = root.resolve("iosApp/Cairn/Info.plist").readText()
        assertTrue("NSCameraUsageDescription" in plist && "NSMicrophoneUsageDescription" in plist)
        assertFalse("NSPhotoLibrary" in plist)
        val project = root.resolve("iosApp/project.yml").readText()
        for (f in listOf("Vision", "CoreVideo", "CoreMotion", "AudioToolbox", "AVFoundation", "CoreMedia")) assertTrue("- \"$f\"" in project, f)
    }

    private fun part(name: String) = screens.getValue("ScanFlow.swift").substringAfter("private struct $name").substringBefore("\nprivate struct ")

    /** P33.22 B: the Pages page and the page editor are one window, with Undo and Next at its top. */
    @Test
    fun theScanEditorIsOneWindow() {
        val flow = screens.getValue("ScanFlow.swift")
        for (gone in listOf("PagesPage", "EditPage", "Delete this page?")) assertFalse(gone in flow, gone)
        assertTrue("case 2: EditorPage(box: box, toast: \$toast)" in flow)
        val editor = part("EditorPage")
        for (used in listOf("scan.windowTitle", "scan.undoChange()", "scan.canUndoChange", "scan.windowNext", "scan.canGoOn", "scan.toSave()", "Announcement")) {
            assertTrue(used in editor, used)
        }
        assertEquals(2, Regex("Watched\\(box\\.scanWatch\\)").findAll(editor).count(), "the toolbar's two buttons are drawn again")
        assertTrue("camera.scan.step != 2 ? nil : .dark" in screens.getValue("CameraHome.swift"), "always dark")
        val lines = part("EditorLines")
        for (line in listOf("scan.warningLines", "scan.progressLine", "scan.doneLine", "scan.hintLine", "scan.hintWarns", "scan.doneNumber")) assertTrue(line in lines, line)
        assertTrue(".frame(height: room)" in lines, "the page does not jump")
    }

    /** A grey tool still says why it cannot be used. */
    @Test
    fun theScanToolsAreNeverSwitchedOff() {
        val row = part("ToolRow")
        assertTrue("scan.tapTool(kind: tool.kind)" in row)
        assertFalse(".disabled(" in row)
        assertTrue(".accessibilityValue(state)" in row)
    }

    /** Each move is its own Undo, so there is one, on the drop; VoiceOver has its own two actions. */
    @Test
    fun aPageMovesOnceOnTheDrop() {
        val strip = part("PageStrip")
        assertEquals(1, Regex("scan\\.move\\(").findAll(strip).count())
        assertTrue("scan.move(" in strip.substringAfter(".dropDestination("))
        assertFalse("isTargeted" in strip)
        assertTrue("scan.moveEarlier(id: id)" in strip && "scan.moveLater(id: id)" in strip)
        assertTrue("Watched(box.scanWatch)" in strip.substringAfter("ScrollViewReader"))
    }

    @Test
    fun aCornerDragEndsAndATurnKeepsStill() {
        val edges = part("EdgesArea")
        // The system taking the touch away ends the drag as lifting the finger does.
        assertTrue("scan.endDrag()" in edges.substringAfter(".onChange(of: touching)"))
        assertFalse("allChosen" in part("PageArea"), "leaving All mid-drag makes nothing anew")
        assertTrue("!reduceMotion" in part("TurnSpin"))
    }

    /** The only page deleted: the camera offers it back, moving no button, and not under a picker. */
    @Test
    fun theCameraOffersTheDeletedPageBack() {
        val undo = screens.getValue("CameraScreen.swift").substringAfter("private func pageUndo(").substringBefore("private func noticeCard(")
        assertTrue("!scan.pickerOpen" in undo && "scan.cameraUndoText" in undo)
        assertTrue("UndoBar(" in undo && "scan.undoChange()" in undo && "scan.undoOver()" in undo)
    }
}
