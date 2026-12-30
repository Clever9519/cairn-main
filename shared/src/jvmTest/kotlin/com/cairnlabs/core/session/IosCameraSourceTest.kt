package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.11: the iPhone's camera and scanner, read as text (neither Swift nor Apple's frameworks run on a PC).
 * - Nothing goes to Photos, a log, the clipboard or a file; only a recording has one, in `rec/` (iPhone rule 6).
 * - The scanner uses Core ML and Apple's Vision, both part of iOS, and no library (P33.23); what it looks at is zeroed.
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
            setOf("CameraHome.swift", "CameraScreen.swift", "CameraPanel.swift", "CameraFinder.swift", "ScanFlow.swift", "ScanEditor.swift", "ScanSave.swift", "ScanMarkup.swift", "ScanPhotos.swift"),
            screens.keys,
        )
    }

    @Test
    fun nothingLeavesMemory() {
        val all = screens + listOf("camera/IosCameraEngine.kt", "camera/IosCameraParts.kt", "scan/IosScanPlatform.kt", "scan/VisionCorners.kt", "scan/CoreMlCorners.kt", "session/IosCamera.kt", "session/IosScan.kt").associateWith(::kotlin)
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

    /** Owner, builds 18 and 19: the buttons and the picture stand at one place in every mode, never behind the shutter. */
    @Test
    fun thePictureAndTheButtonsStandStillInEveryMode() {
        val layout = screens.getValue("CameraScreen.swift").substringAfter("private func upright(").substringBefore("private func top(")
        assertTrue("size.height - bar - bottom" in layout)
        for (mode in listOf("camera.video", "camera.aspect", "camera.kept")) assertFalse(mode in layout, mode)
        assertEquals(1, Regex("camera\\.scanning").findAll(layout).count(), "only the note under the shutter")
        assertEquals(1, Regex("Spacer\\(").findAll(layout).count(), "one spacer: the bottom block is measured from the bottom")
    }

    /** Build 19: the modes stand close together with Photo over the shutter, and the save page's switches are large. */
    @Test
    fun theModesAreCloseAndTheSaveSwitchesAreLarge() {
        val bar = screens.getValue("CameraScreen.swift").substringAfter("private struct ModeBar").substringBefore("final class PhoneTurn")
        // Build 22 (Owner: "tighter bar, animation should be same as we have for navigation bar in photos page"): the
        // system's segmented control, whose thumb moves as the system tab bar's does, in equal places.
        assertTrue("UISegmentedControl(items: labels)" in bar && "apportionsSegmentWidthsByContent = false" in bar, "one width each: Photo is in the middle")
        assertTrue(".frame(width: place * CGFloat(labels.count))" in bar && ".frame(width: place * 3, height: 44)" in bar)
        assertTrue("if labels.count == 2 { Color.clear.frame(width: place, height: 1) }" in bar, "also in a note's camera")
        assertTrue("private var place: CGFloat = 78" in bar, "tighter than build 21's 90")
        assertTrue("withAlphaComponent(0.7)], for: .normal)" in bar, "the modes not chosen are dimmer")
        assertTrue(".sensoryFeedback(.selection, trigger: chosen)" in bar && "animate: !reduceMotion" in bar)
        assertTrue("control.isUserInteractionEnabled = context.environment.isEnabled" in bar && "control.isEnabled" !in bar)
        assertFalse("glassEffect" in bar || "matchedGeometryEffect" in bar, "no copy of the tab bar's motion")
        assertEquals(2, Regex("WideChoice\\(options:").findAll(part("SavePage")).count())
        assertFalse(".segmented" in part("SavePage"))
        assertTrue("minHeight: 44" in part("WideChoice") && ".isSelected" in part("WideChoice"))
    }

    /** Build 22 (Owner: "camera launch animation to be fixed as well. also doc scan"): no black flash, a soft way in. */
    @Test
    fun theCameraGrowsInAndNeverFlashesBlack() {
        val home = screens.getValue("CameraHome.swift").substringAfter("struct CameraLayer").substringBefore("private struct CameraRoot")
        assertTrue(".scaleEffect(shown || reduceMotion ? 1 : 0.92)" in home && ".opacity(shown ? 1 : 0)" in home)
        assertTrue(home.indexOf("camera.start()") < home.indexOf("withAnimation("), "the lens opens while the screen grows in")
        val finder = screens.getValue("CameraFinder.swift")
        assertTrue("ScanOverlay(box: box, size: size, toast: \$toast).transition(.opacity)" in finder)
        assertTrue(".animation(reduceMotion ? nil : .easeOut(duration: 0.25), value: camera.scanning && camera.previewing)" in finder)
        val engine = kotlin("camera/IosCameraEngine.kt")
        val hold = engine.substringAfter("internal fun hold() {").substringBefore("internal fun lift(")
        assertFalse("snapshotViewAfterScreenUpdates" in hold || "newCurtain()" in hold, "a preview layer's snapshot is black")
        assertTrue("alpha = 0.0" in hold && "animateWithDuration(HOLD_S" in hold)
        assertTrue("preview.lift(if (first) FIRST_CURTAIN_S else CURTAIN_S)" in engine, "the first picture comes up slower")
        val screen = screens.getValue("CameraScreen.swift")
        assertTrue(".opacity(camera.shutterEnabled || camera.opening ? 1 : 0.5)" in screen, "no grey shutter while the lens opens")
    }

    /** Build 19: each mode shows its own settings only, split as Android's quick settings are. */
    @Test
    fun eachModeShowsItsOwnSettings() {
        val panel = screens.getValue("CameraPanel.swift")
        assertTrue("if camera.video { video(camera) } else { photo(camera) }" in panel)
        val photo = panel.substringAfter("private func photo(").substringBefore("private func video(")
        val video = panel.substringAfter("private func video(").substringBefore("private func quality(")
        for (name in listOf("Grid", "Self-Timer", "Aspect Ratio", "Level", "Mirror Front Photos", "Front Light")) {
            assertTrue("\"$name\"" in photo, name)
            assertFalse("\"$name\"" in video, name)
        }
        for (name in listOf("Record Sound", "60 fps", "Stabilization", "Mirror Front Videos")) {
            assertTrue("\"$name\"" in video, name)
            assertFalse("\"$name\"" in photo, name)
        }
        assertTrue("quality(camera)" in video)
    }

    /** Build 19: the first pictures of a mode came from the wrong lens; nothing slow stands before the first picture. */
    @Test
    fun theZoomIsSetBeforeThePictureRuns() {
        val configure = kotlin("camera/IosCameraEngine.kt").substringAfter("private fun configure(").substringBefore("private fun shape()")
        assertTrue(configure.indexOf("zoomNow(d, zoomRatio)") in 1 until configure.indexOf("session.startRunning()"))
        assertTrue(configure.indexOf("events.onOpened()") < configure.indexOf("reportVideo(d)"))
    }

    /** Build 19: a page is shot once the lens has settled, counted from when the camera was told to focus. */
    @Test
    fun aPageIsFocusedBeforeItIsShot() {
        val focus = kotlin("camera/IosCameraEngine.kt").substringAfter("override fun focusForShot(").substringBefore("override fun setZoom(")
        assertTrue("d.adjustingFocus || d.adjustingExposure" in focus)
        assertTrue("moved || waited >= FOCUS_START_MS" in focus)
        assertTrue("backToAuto()" in focus)
    }

    /** Build 19, heat: the camera rests behind the scanner's pages, and looks for a page less often on a warm phone. */
    @Test
    fun theCameraRestsBehindTheScannersPages() {
        assertTrue(Regex("onChange\\(of: camera\\.scan\\.reviewing, initial: true\\)[^\n]*camera\\.cover\\(on: over\\)").containsMatchIn(screens.getValue("CameraHome.swift")))
        val engine = kotlin("camera/IosCameraEngine.kt")
        assertTrue("session.stopRunning()" in engine.substringAfter("override fun setCovered("))
        assertTrue("thermalState" in engine.substringAfter("private fun frameGap()"))
    }

    /** Build 19, "the best" edges: Android's network, tested on the phone before it is used, with Vision behind it. */
    @Test
    fun theCornerModelIsAndroidsAndIsTested() {
        assertTrue("CoreMlCorners.open() ?: VisionCorners()" in kotlin("scan/IosScanPlatform.kt"))
        assertTrue("if (CornerSelfTest.passes(net)) return net" in kotlin("scan/CoreMlCorners.kt"))
        // The file `tools/make_corners_mlmodel.py` made and compared with Android's; Xcode compiles it into the app.
        val model = java.security.MessageDigest.getInstance("SHA-256").digest(root.resolve("iosApp/Cairn/Models/Corners.mlmodel").readBytes())
        assertEquals("a6e70c9b8a4dacffd3007054fc8739c0814fce02f0154fe36cad1aef74af041c", model.joinToString("") { "%02x".format(it) })
        val project = root.resolve("iosApp/project.yml").readText()
        assertTrue("- path: Cairn/Models/Corners.mlmodel\n        buildPhase: sources" in project)
        assertTrue("COREML_CODEGEN_LANGUAGE: None" in project)
        // The pixel work is Kotlin: the phone's build has the optimised framework, and the workflow makes that one.
        assertTrue("iosArm64/releaseFramework" in project.substringAfter("        Debug:").substringBefore("        Release:"))
        assertTrue(":shared:linkReleaseFrameworkIosArm64" in root.resolve("codemagic.yaml").readText().substringAfter("  ios-app:").substringBefore("  ios-boards:"))
    }

    /** P33.22 B: one window on iPhone, set where the scan is made and not by Android's new look, which stays off. */
    @Test
    fun theScannerIsOneWindowWithoutAndroidsNewLook() {
        val host = kotlin("IosAppHost.kt")
        val made = host.substringAfter("override fun newScan(").substringBefore("private val scanGallery")
        assertTrue("it.oneWindow = true" in made)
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
        for (f in listOf("Vision", "CoreML", "CoreVideo", "CoreMotion", "AudioToolbox", "AVFoundation", "CoreMedia")) assertTrue("- \"$f\"" in project, f)
    }

    /** A struct of the scanner's pages, whichever of their files it is in. */
    private fun part(name: String): String {
        val start = Regex("(?m)^(private )?struct $name\\b")
        val text = listOf("ScanFlow.swift", "ScanEditor.swift", "ScanSave.swift", "ScanMarkup.swift").map(screens::getValue)
            .single { start.containsMatchIn(it) }
        return text.substring(start.find(text)!!.range.last + 1).split(Regex("\n(?:private )?struct ")).first()
    }

    /** P33.22 B: the Pages page and the page editor are one window, with Undo and Next at its top. */
    @Test
    fun theScanEditorIsOneWindow() {
        val flow = listOf("ScanFlow.swift", "ScanEditor.swift", "ScanSave.swift").joinToString("\n", transform = screens::getValue)
        for (gone in listOf("PagesPage", "EditPage", "Delete this page?")) assertFalse(gone in flow, gone)
        assertTrue("EditorPage(box: box, toast: \$toast)" in flow)
        val editor = part("EditorPage")
        for (used in listOf("scan.windowTitle", "scan.undoChange()", "scan.canUndoChange", "scan.windowNext", "scan.canGoOn", "scan.toSave()", "Announcement")) {
            assertTrue(used in editor, used)
        }
        assertEquals(2, Regex("Watched\\(box\\.scanWatch\\)").findAll(editor).count(), "the toolbar's two places are drawn again")
        assertTrue("camera.scan.step >= 4 ? nil : .dark" in screens.getValue("CameraHome.swift"), "the editor and Mark Up are dark")
        assertTrue(".environment(\\.colorScheme, .dark)" in editor && ".toolbarColorScheme(.dark, for: .navigationBar)" in editor)
        val lines = part("EditorLines")
        for (line in listOf("scan.warningLines", "scan.progressLine", "scan.doneLine", "scan.hintLine", "scan.hintWarns", "scan.doneNumber")) assertTrue(line in lines, line)
        assertTrue(".frame(height: tall)" in lines, "the page does not jump")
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

    /** P33.24: Save is pushed over the editor; only the system's back from Save goes back, and only it has one. */
    @Test
    fun saveIsPushedOverTheEditor() {
        val flow = part("ScanFlow")
        assertTrue("NavigationStack(path: path(scan))" in flow)
        assertTrue("get: { scan.step >= 4 ? [ScanRoute.save] : [] }" in flow)
        assertTrue("if now.isEmpty, scan.step == 4 { scan.back() }" in flow)
        assertTrue(".navigationBarBackButtonHidden(sealing)" in part("SavePage") && "let sealing: Bool = step >= 5" in part("SavePage"))
    }

    /** The tick waits for the shared model's "saved", and the form stays under the cover for a save that fails. */
    @Test
    fun theTickWaitsForTheSave() {
        val cover = part("SealedCover")
        assertEquals(1, Regex("\\btick\\.transition").findAll(cover).count())
        assertTrue("if step == 6 { tick.transition" in cover)
        assertTrue(".opacity(sealing ? 0 : 1)" in part("SavePage"))
        assertTrue("reduceMotion" in cover && "reduceMotion" in part("BusyBar") && "reduceMotion" in part("WideChoice"))
    }

    /** One visit to Mark Up begins and ends once, also when the window goes at a lock. */
    @Test
    fun markUpIsEndedWhenItIsLeft() {
        val editor = part("EditorPage")
        assertEquals(1, Regex("scan\\.beginMarkup\\(\\)").findAll(editor).count())
        assertEquals(1, Regex("scan\\.endMarkup\\(\\)").findAll(editor).count())
        assertTrue("guard markWatch == nil" in editor && "guard let watch = markWatch" in editor)
        assertTrue(".onChange(of: marking, initial: true)" in editor && ".onDisappear { stopMarks(scan) }" in editor)
    }

    /** Pictures are marked private, the spinner waits, the switch needs two pages, and Reduce Motion slides nothing. */
    @Test
    fun theEditorMovesCarefully() {
        for (name in listOf("NeighbourPage", "LookLayers", "SavedStack", "PageStrip", "LookStrip", "EdgesArea")) {
            assertTrue(".privacySensitive()" in part(name), name)
        }
        assertTrue("Task.sleep(for: .milliseconds(400))" in part("LateSpinner"))
        assertTrue(Regex("if scan\\.allOffered \\{\\s*AllSwitch\\(box: box\\)").containsMatchIn(part("UnderPage")))
        assertTrue("if !marking && !reduceMotion && width > 0" in part("LookPager"))
        for (name in listOf("PageArea", "TurnSpin", "ToolRow")) assertTrue("reduceMotion" in part(name), name)
        assertTrue(".id(scan.pageId)" in part("PageArea"), "no picture outlives its page")
    }

    /** The only page deleted: the camera offers it back, moving no button, and not under a picker. */
    @Test
    fun theCameraOffersTheDeletedPageBack() {
        val undo = screens.getValue("CameraScreen.swift").substringAfter("private func pageUndo(").substringBefore("private func noticeCard(")
        assertTrue("!scan.pickerOpen" in undo && "scan.cameraUndoText" in undo)
        assertTrue("UndoBar(" in undo && "scan.undoChange()" in undo && "scan.undoOver()" in undo)
    }
}
