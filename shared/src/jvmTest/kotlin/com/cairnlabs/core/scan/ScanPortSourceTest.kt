package com.cairnlabs.core.scan

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P34.3: the rules around Sealed Scan's engine inside Cairn, read from the source. ONNX Runtime's telemetry is off
 * twice over (its start-up provider removed from the manifest, and `setTelemetry(false)` before any session; rule 3,
 * Owner 2026-12-17 "A: switch it off"); every scanner window is FLAG_SECURE (rule 4); a scan shared from the locked
 * scanner is copied only into the private share folder (rule 6); scanner code has no cache folder, MediaStore, ML Kit
 * or network; frames are read only while Doc scan asks for them; the corner model is closed when the scan ends.
 */
class ScanPortSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private fun read(path: String) = root.resolve(path).readText()

    private val manifest = read("androidApp/src/main/AndroidManifest.xml")
    private val appBuild = read("androidApp/build.gradle.kts")
    private val proguard = read("androidApp/proguard-rules.pro")
    private val net = read("shared/src/androidMain/kotlin/com/cairnlabs/core/scan/AndroidCornerNet.kt")
    private val platform = read("shared/src/androidMain/kotlin/com/cairnlabs/core/scan/AndroidScanPlatform.kt")
    private val engine = read("shared/src/androidMain/kotlin/com/cairnlabs/core/camera/CameraXEngine.kt")
    private val capture = read("androidApp/src/main/kotlin/app/fl/Capture.kt")
    private val lockedWindow = read("androidApp/src/main/kotlin/app/fl/LockedWindow.kt")
    private val main = read("androidApp/src/main/kotlin/app/fl/Main.kt")
    private val model = read("shared/src/commonMain/kotlin/com/cairnlabs/core/scan/ScanModel.kt")

    /** Every file of the scanner's own code: the engine, its phone side and the locked scanner. */
    private val scannerFiles: Map<String, String> =
        (root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/scan").listFiles()!!.toList() +
            root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/scan").listFiles()!!.toList() +
            listOf(
                root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/camera/ScanFrame.kt"),
                root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/ScanScreens.kt"),
                root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/ScanMarkup.kt"),
                root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/ScanEditor.kt"),
                root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/ScanTools.kt"),
                root.resolve("androidApp/src/main/kotlin/app/fl/Capture.kt"),
                root.resolve("androidApp/src/main/kotlin/app/fl/ScanCapture.kt"),
            ))
            .filter { it.isFile && it.name.endsWith(".kt") }
            .associate { it.name to it.readText() }

    // ---- Rule 3: ONNX Runtime's telemetry ----

    @Test
    fun ortsStartUpProviderIsRemovedFromTheManifest() {
        val block = Regex("""<provider[^>]*ai\.onnxruntime\.TelemetryInitializer[^>]*/>""").find(manifest)?.value
            ?: error("the provider removal is missing")
        assertTrue("""tools:node="remove"""" in block, block)
        assertTrue("""android:authorities="${'$'}{applicationId}.onnxruntime_telemetry_initializer"""" in block, block)
        assertEquals(1, Regex("ai\\.onnxruntime\\.TelemetryInitializer").findAll(manifest).count(), "named only in the removal")
    }

    @Test
    fun telemetryIsTurnedOffBeforeAnySessionIsMade() {
        val create = net.substringAfter("fun create(model: ByteArray)")
        val off = create.indexOf("env.setTelemetry(false)")
        val session = create.indexOf("env.createSession(")
        assertTrue(off > 0, "setTelemetry(false) is called")
        assertTrue(session > off, "and before the session")
        assertTrue(create.indexOf("OrtEnvironment.getEnvironment()") in 0 until off)
        assertEquals(1, Regex("createSession\\(").findAll(net).count(), "one place makes sessions")
    }

    @Test
    fun theBuildRefusesAMergedManifestWithOrtsTelemetryInDebugAndRelease() {
        assertTrue("class VerifyNoOrtTelemetry" in appBuild)
        assertTrue("\"verify\${suffix}ManifestNoOrtTelemetry\"" in appBuild)
        assertTrue("SingleArtifact.MERGED_MANIFEST" in appBuild.substringAfter("verify\${suffix}ManifestNoOrtTelemetry"))
        for (word in listOf("\"ai.onnxruntime.TelemetryInitializer\"", "\"onnxruntime_telemetry_initializer\"")) {
            assertTrue(word in appBuild, word)
        }
        val check = appBuild.substringAfter("tasks.named(\"check\")").substringBefore("}")
        assertTrue("verifyReleaseManifestNoOrtTelemetry" in check, check)
        assertTrue("verifyDebugManifestNoOrtTelemetry" in check, check)
        // Wired into assemble and bundle with the other manifest checks.
        assertTrue("verifyTelemetry, verifyOrtTelemetry, \"verifyNetworkUse\")" in appBuild)
    }

    @Test
    fun r8KeepsOrtsJniClassesAndMlKitIsForbidden() {
        assertTrue("-keep class ai.onnxruntime.** { *; }" in proguard)
        assertTrue("^com\\.google\\.mlkit" in appBuild)
        assertTrue("^com\\.google\\.android\\.gms:play-services-mlkit" in appBuild)
    }

    @Test
    fun theModelIsReadFromTheAppsOwnAssetsIntoMemory() {
        assertTrue("assets.open(ASSET).use { it.readBytes() }" in net)
        assertTrue("const val ASSET = \"scan/corners.onnx\"" in net)
        assertTrue(root.resolve("shared/src/androidMain/assets/scan/corners.onnx").isFile || root.resolve("androidApp/src/main/assets/scan/corners.onnx").isFile)
        assertTrue("AndroidCornerNet.open(appContext)" in platform)
        val run = net.substringAfter("override fun run(").substringBefore("override fun close()")
        assertTrue("synchronized(lock)" in run)
        assertTrue("val s = session ?: return null" in run, "a run after the close gives nothing")
        assertTrue("synchronized(lock)" in net.substringAfter("override fun close()").substringBefore("val isClosed"))
    }

    @Test
    fun theScanEndingClosesTheModel() {
        val end = model.substringAfter("    fun end() {").substringBefore("\n    }")
        assertTrue("closeNet()" in end, end)
        val leave = model.substringAfter("override fun docScanOpen(open: Boolean)").substringBefore("override fun")
        assertTrue("closeNet()" in leave, leave)
    }

    // ---- Rule 4: every scanner window is FLAG_SECURE ----

    @Test
    fun everyScannerWindowIsSecure() {
        // The vault's scanner is drawn in Main's window; the locked scanner in Capture, a LockedWindow.
        assertTrue("open class Capture : LockedWindow()" in capture)
        assertTrue("class ScanCapture : Capture()" in read("androidApp/src/main/kotlin/app/fl/ScanCapture.kt"))
        assertTrue("window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)" in lockedWindow)
        assertTrue("WindowManager.LayoutParams.FLAG_SECURE," in main)
        for ((name, text) in scannerFiles) {
            for (word in listOf("FLAG_SECURE)", "clearFlags(WindowManager.LayoutParams.FLAG_SECURE", "SecureOff", "securePolicy", "SecureFlagPolicy")) {
                assertFalse(word in text, "$name: $word")
            }
        }
    }

    // ---- Rule 6 and rule 3: no files, no cache, no MediaStore, no ML Kit, no network ----

    @Test
    fun scannerCodeWritesNoFileAndOpensNoConnection() {
        val words = listOf(
            "MediaStore", "mlkit", "com.google.android.gms", "GmsDocumentScanning", "cacheDir", "externalCacheDir",
            "createTempFile", "FileOutputStream", " File(", "java.io.File", "openOutputStream", "java.net", "URL(", "HttpURLConnection", "Socket",
        )
        for ((name, text) in scannerFiles) {
            // The locked share hands the share sheet its copy in share/ by FileProvider: Capture's one File.
            val seen = if (name == "Capture.kt") text.replace("import java.io.File", "").replace("getUriForFile(this, AndroidShareLauncher.authority(this), File(filesDir, it.path))", "") else text
            for (word in words) assertFalse(word in seen, "$name: $word")
        }
        // Frames and the analysis buffers stay in memory in the camera too.
        for (word in listOf("MediaStore", "createTempFile", "FileOutputStream")) assertFalse(word in engine, word)
    }

    @Test
    fun aLockedShareIsCopiedOnlyIntoThePrivateShareFolder() {
        assertTrue("ScanShareFiles(app.files)" in capture)
        val files = scannerFiles.getValue("ScanShareFiles.kt")
        assertTrue("\"\${VaultPaths.SHARE}/\${newFolderName()}\"" in files)
    }

    @Test
    fun ortIsThePinnedVersionAndOnlyOnAndroid() {
        val toml = read("gradle/libs.versions.toml")
        assertTrue("onnxruntime = \"1.32.0\"" in toml)
        val shared = read("shared/build.gradle.kts")
        assertEquals(1, Regex("libs\\.onnxruntime\\.android").findAll(shared).count())
        assertFalse("onnxruntime" in shared.substringAfter("jvmMain").substringBefore("}"))
    }

    // ---- Frames only while Doc scan asks ----

    @Test
    fun theAnalysisStreamIsBoundOnlyWithAListenerAndFallsBackWithoutIt() {
        val bind = engine.substringAfter("private fun bindPhoto(").substringBefore("private fun buildAnalysis(")
        assertTrue("if (frameListener != null)" in bind)
        assertTrue("catch (e: IllegalArgumentException)" in bind, "three use cases refused: bound without frames")
        assertTrue("cameras.bindToLifecycle(lifecycle, photoSelector(cameras), preview, capture).also" in bind, "the fallback")
        assertTrue("STRATEGY_KEEP_ONLY_LATEST" in engine)
        val release = engine.substringAfter("override fun release()")
        assertTrue("wipeFrames()" in release && "analysisThread?.shutdown()" in release)
        val clear = engine.substringAfter("override fun setFrameListener(").substringBefore("override fun focusForShot")
        assertTrue("wipeFrames()" in clear)
    }

    /**
     * P34.6: the live outline was mapped onto the viewfinder's box, the preview less its top bar and zoom row, so its
     * lower corners fell short of the page on the S25 Ultra. It is placed on the whole preview now.
     */
    @Test
    fun theLiveOutlineIsPlacedOnTheWholePreviewNotTheBoxBetweenTheBars() {
        val screens = scannerFiles.getValue("ScanScreens.kt")
        val finder = screens.substringAfter("internal fun BoxScope.ScanViewfinder(").substringBefore("val words = captureHint(")
        assertTrue("cover: PreviewCover" in screens.substringAfter("internal fun BoxScope.ScanViewfinder(").substringBefore("{"))
        assertTrue("framePoint(p, size.width, size.height, above, below)" in finder)
        assertFalse("outline.bottomLeft.y * size.height" in finder, "the outline mapped onto the box alone")
        assertTrue("ScanViewfinder(scan, model, cue, covered)" in read("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/CameraScreen.kt"))
    }

    /** P34.6: Doc scan's shutter sounds when CameraX starts the photo, and before the photo is handed over at the latest. */
    @Test
    fun theDocScanShutterSoundsWhenTheCameraStartsThePhoto() {
        val take = engine.substringAfter("private fun takePicture(").substringBefore("private fun letGoOfPage(")
        assertTrue("override fun onCaptureStarted() = start()" in take)
        val success = take.substringAfter("override fun onCaptureSuccess(").substringBefore("override fun onError(")
        assertTrue(success.indexOf("start()") in 0 until success.indexOf("onJpeg(jpeg)"), "the sound is never skipped")
        assertTrue("takePicture(onStarted, onJpeg, onFailed)" in engine.substringAfter("override fun takeScanPhoto("))
    }

    /** P34.6: a Doc scan photo keeps the frames' rotation, not the phone's tilt, so the live outline fits it (S25: a flat phone turned page 2). */
    @Test
    fun aDocScanPhotoKeepsTheFramesRotationNotThePhonesTilt() {
        assertTrue("if (frameListener != null) analysis?.targetRotation ?: Surface.ROTATION_0 else rotation" in engine)
        val tilt = engine.substringAfter("override fun onOrientationChanged(").substringBefore("init {")
        assertTrue("capture.targetRotation = shotRotation()" in tilt)
        assertFalse("capture.targetRotation = rotation" in tilt, "the tilt turned a Doc scan photo")
        assertTrue("capture.targetRotation = shotRotation()" in engine.substringAfter("override fun setFrameListener("))
        assertTrue("it.targetRotation = shotRotation()" in engine.substringAfter("private fun buildCapture("))
    }

    @Test
    fun thePageIsDrawnInSealedScansOrderAndABlackAndWhitePhotoIsAPng() {
        val render = platform.substringAfter("private fun renderBitmap(")
        val order = listOf("ScanRender.trimEdges", "ScanRender.cleanBorder", "ScanFilters.apply", "PageMarks.draw").map { render.indexOf(it) }
        assertTrue(order.all { it > 0 } && order == order.sorted(), "$order")
        assertTrue("if (!flat)" in render)
        assertTrue("ScanPng.encode(" in platform && "ScanModel.PNG_MIME" in platform)
        assertTrue("mimeType = photo.mimeType" in scannerFiles.getValue("InboxScanStore.kt"))
    }
}
