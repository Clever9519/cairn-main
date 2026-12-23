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
            setOf("CameraHome.swift", "CameraScreen.swift", "CameraPanel.swift", "CameraFinder.swift", "ScanFlow.swift", "ScanMarkup.swift"),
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

    @Test
    fun usageWordsAndFrameworks() {
        val plist = root.resolve("iosApp/Cairn/Info.plist").readText()
        assertTrue("NSCameraUsageDescription" in plist && "NSMicrophoneUsageDescription" in plist)
        assertFalse("NSPhotoLibrary" in plist)
        val project = root.resolve("iosApp/project.yml").readText()
        for (f in listOf("Vision", "CoreVideo", "CoreMotion", "AudioToolbox", "AVFoundation", "CoreMedia")) assertTrue("- \"$f\"" in project, f)
    }
}
