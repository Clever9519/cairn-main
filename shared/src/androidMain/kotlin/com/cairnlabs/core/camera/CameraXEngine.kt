package com.cairnlabs.core.camera

import android.content.Context
import android.util.Range
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.cairnlabs.core.crypto.VaultCrypto

/**
 * CameraX for one lens (P7.1, P7.2, P7.3; controls P8.4). Main thread;
 * events and photos arrive there too.
 *
 * Bound to a lifecycle of its own, not the Activity's: it starts RESUMED and
 * [release] destroys it, which unbinds and closes the camera at once. The
 * preview goes to whatever [Preview.SurfaceProvider] is set: the screen's
 * [SecurePreviewView], or a test's.
 *
 * **Photos (P7.2)** come from `ImageCapture` in memory, never a file: the
 * highest resolution in the chosen shape (4:3 or 16:9, P8.4), taken at once
 * without a focus lock first (P8.5), JPEG quality 95. Each JPEG is copied out of the camera's buffer, which is
 * zeroed before it is handed back. The camera is told how the phone is held
 * for every shot, so a sideways photo comes out sideways; the JPEG records
 * its rotation. The front camera's flash is the screen (P8.4).
 *
 * **Video (P7.3, P8.4)** binds the preview (16:9, as the video is), the
 * recorder and, where the camera allows the three together, a second
 * `ImageCapture` at about 1080p for photos while recording. 60 fps and
 * stabilisation are used only where the lens offers them.
 *
 * **Doc scan's frames (P34.3, plan §3.9)** are bound only while a frame listener is set (the camera model sets one
 * only in Doc scan mode): preview + capture + a small `ImageAnalysis` (about 640 x 480, RGBA, the photo's shape, the
 * latest frame only, at most about 8 a second). Each frame is copied into one reused `IntArray` on the analysis
 * thread and handed to the listener there; the buffers are zeroed when the listener is cleared and on [release]. A
 * camera that refuses the three use cases together is bound with preview and capture alone, and sends no frames.
 * Frames are never drawn and never written anywhere (rules 4 and 6).
 */
class CameraXEngine(
    context: Context,
    private val lens: Lens,
    private val events: CameraEvents,
    /** `<noBackupFilesDir>/rec`, where recordings are written (P7.3, spec §1); null: no video. */
    private val recDir: java.io.File? = null,
    /** Told of each recording file before it is created, and when it is deleted here (P17.2: the locked camera). */
    private val recordingFiles: RecordingFiles? = null,
) : CameraEngine {

    private val appContext = context.applicationContext
    private val main = ContextCompat.getMainExecutor(context)
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val lifecycle = EngineLifecycle()
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var released = false

    /** True once [release] has run; the app then stops listing this camera (P8.8). */
    val isReleased: Boolean get() = released

    private var mode = CaptureMode.PHOTO
    private var ratio = PhotoRatio.FOUR_THREE
    private var videoOptions = VideoOptions()
    private var photoOptions = PhotoOptions()
    private var focusTimeout = FocusTimeout.FIVE

    /** P8.11: the maker mode wanted in photo mode, and the extensions manager once it is first needed. */
    private var makerMode: MakerMode? = null
    private var extensions: androidx.camera.extensions.ExtensionsManager? = null
    private var extensionsLoading = false
    private var flash = FlashMode.OFF
    private var zoomRatio = 1f
    private var exposureIndex = 0
    private var torchOn = false
    private var rotation = Surface.ROTATION_0
    private var reportedZoom: Pair<Float, Float>? = null

    /**
     * The front camera's flash (P8.4): the screen turns white at full
     * brightness, and the camera is told once it has had a moment to light.
     */
    private val screenFlash = object : ImageCapture.ScreenFlash {
        override fun apply(expirationTimeMillis: Long, listener: ImageCapture.ScreenFlashListener) {
            handler.post {
                if (!released) events.onScreenFlash(true)
                handler.postDelayed({ listener.onCompleted() }, SCREEN_FLASH_SETTLE_MS)
            }
        }

        override fun clear() {
            handler.post { events.onScreenFlash(false) }
        }
    }

    /** Known once the camera is bound; until then zero shutter lag shoots as fast. */
    private var zslSupported = false

    /**
     * P8.16: whether the scene is dark, read from the preview's frames while
     * Zero lag is chosen; in the dark that shutter shoots as Fast, so the
     * phone's own noise reduction is kept. [scene] belongs to the camera's
     * thread; [dark] is its last report, on the main thread.
     */
    private val scene = DarkScene()
    private var dark = false

    /** Photos asked for and not yet delivered: a rebind for [dark] waits for them. */
    private var shotsInFlight = 0
    private var rebindAfterShot = false

    private val sceneWatch = object : android.hardware.camera2.CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: android.hardware.camera2.CameraCaptureSession,
            request: android.hardware.camera2.CaptureRequest,
            result: android.hardware.camera2.TotalCaptureResult,
        ) {
            // Preview frames only: a photo's own frame is not the scene as the preview meters it.
            val intent = result.get(android.hardware.camera2.CaptureResult.CONTROL_CAPTURE_INTENT)
            if (intent == android.hardware.camera2.CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE) return
            val iso = result.get(android.hardware.camera2.CaptureResult.SENSOR_SENSITIVITY) ?: return
            val boost = result.get(android.hardware.camera2.CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100
            if (scene.frame(iso * boost / 100)) {
                val now = scene.dark
                handler.post { sceneChanged(now) }
            }
        }
    }

    /** True while photos are taken with zero shutter lag: chosen, offered, the camera's own mode, and not dark. */
    internal val zeroLagNow: Boolean get() = makerMode == null && shootsZeroLag(photoOptions.shutter, zslSupported, dark)

    /** The scene as last reported; only meaningful while Zero lag is chosen ([watchesTheScene]). */
    internal val sceneIsDark: Boolean get() = dark

    /** P22.11: tells the screen, once, that the preview has a picture. Runs on the camera's thread. */
    private val firstFrame = java.util.concurrent.atomic.AtomicBoolean(false)
    private val firstFrameWatch = object : android.hardware.camera2.CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: android.hardware.camera2.CameraCaptureSession,
            request: android.hardware.camera2.CaptureRequest,
            result: android.hardware.camera2.TotalCaptureResult,
        ) {
            if (firstFrame.compareAndSet(false, true)) handler.post { if (!released) events.onFirstFrame() }
        }
    }

    private var surfaceProvider: Preview.SurfaceProvider? = null
    private var previewRatio = PhotoRatio.FOUR_THREE
    private var preview = buildPreview(previewRatio)
    private var capture = buildCapture(ratio)

    /** Photos while recording (P8.4), when bound beside the recorder. */
    private var snapshot: ImageCapture? = null
    private var recorder = buildRecorder()
    private var video = VideoCapture.withOutput(recorder)
    private var recording: Recording? = null
    private var bound: List<UseCase> = emptyList()

    // ---- P34.3: Doc scan's frames ------------------------------------------------------

    /** Where frames go, set from the main thread; read on the analysis thread. */
    @Volatile
    private var frameListener: ((com.cairnlabs.core.camera.ScanFrame) -> Unit)? = null

    /** The analysis use case while frames are wanted; null otherwise or when the camera refused it. */
    private var analysis: ImageAnalysis? = null

    /** One thread for frames, made with the first listener and shut down on [release]. */
    private var analysisThread: java.util.concurrent.ExecutorService? = null

    /** The reused frame buffers (plaintext), touched only on the analysis thread. */
    private var frameRgba = ByteArray(0)
    private var frameArgb = IntArray(0)
    private var lastFrameAt = 0L

    /** A Doc scan focus is held on the page for the shot; let go once the photo is taken. */
    private var scanFocusHeld = false

    /**
     * P34.6: a photo's rotation. Doc scan keeps its frames' (the screen's), as Sealed Scan does: a page is shot with the
     * phone held flat, where the tilt flips at random, and the outline found on the upright frames must fit the photo.
     */
    private fun shotRotation(): Int = if (frameListener != null) analysis?.targetRotation ?: Surface.ROTATION_0 else rotation

    /** Follows how the phone is held, whatever the screen does, for each photo's rotation. */
    private val orientation = object : OrientationEventListener(context.applicationContext) {
        override fun onOrientationChanged(degrees: Int) {
            if (degrees == ORIENTATION_UNKNOWN) return
            rotation = when (degrees) {
                in 45 until 135 -> Surface.ROTATION_270
                in 135 until 225 -> Surface.ROTATION_180
                in 225 until 315 -> Surface.ROTATION_90
                else -> Surface.ROTATION_0
            }
            capture.targetRotation = shotRotation()
            snapshot?.targetRotation = rotation
            // A recording keeps the rotation it started with.
            if (recording == null) video.targetRotation = rotation
        }
    }

    init {
        val future = ProcessCameraProvider.getInstance(context.applicationContext)
        future.addListener({
            if (released) return@addListener
            val cameras = runCatching { future.get() }.getOrNull() ?: return@addListener events.onError()
            provider = cameras
            if (bind()) {
                if (orientation.canDetectOrientation()) orientation.enable()
            }
        }, main)
    }

    private fun ratioSelector(r: PhotoRatio): AspectRatioStrategy =
        if (r == PhotoRatio.SIXTEEN_NINE) AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY else AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY

    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun buildPreview(r: PhotoRatio): Preview =
        Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratioSelector(r)).build())
            .apply { if (!firstFrame.get()) androidx.camera.camera2.interop.Camera2Interop.Extender(this).setSessionCaptureCallback(firstFrameWatch) }
            .build()

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalZeroShutterLag::class, androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun buildCapture(r: PhotoRatio): ImageCapture = ImageCapture.Builder()
        // P8.5: CameraX's quality mode only adds a focus-and-exposure lock before each shot
        // (1.3 s of a 1.6 s shot on the OnePlus); the capture request and the JPEG are the same.
        // P8.10: the owner's choice, as GrapheneOS Camera offers it.
        // A maker mode does its own capture; zero shutter lag cannot be bound with it.
        // P8.16: in the dark, Zero lag shoots as Fast.
        .setCaptureMode(if (makerMode != null) ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY else captureMode(photoOptions.shutter, zslSupported, dark))
        // P8.16: the preview's ISO is read only while Zero lag is chosen; any other shutter is set up as before.
        .apply { if (watchesTheScene(photoOptions.shutter, zslSupported, makerMode)) androidx.camera.camera2.interop.Camera2Interop.Extender(this).setSessionCaptureCallback(sceneWatch) }
        .setJpegQuality(photoOptions.jpegQuality)
        .setResolutionSelector(
            ResolutionSelector.Builder()
                .setAspectRatioStrategy(ratioSelector(r))
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                .apply { if (photoOptions.highest(lens)) setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE) }
                .build(),
        )
        .build()
        .also {
            it.targetRotation = shotRotation()
            if (lens == Lens.FRONT) it.screenFlash = screenFlash
            it.flashMode = cameraFlashMode(flash)
        }

    /** About 1080p, so the three use cases fit together on most phones (P8.4). */
    private fun buildSnapshot(): ImageCapture = ImageCapture.Builder()
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
        .setJpegQuality(photoOptions.jpegQuality)
        .setResolutionSelector(
            ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                .build(),
        )
        .build()
        .also { it.targetRotation = rotation }

    /** Video (P7.3, P8.12): H.264 + AAC in MP4 (spec §4) at the chosen size, or the next smaller the lens has. */
    private fun buildRecorder(): Recorder {
        val q = cameraXQuality(videoOptions.quality)
        return Recorder.Builder()
            .setQualitySelector(QualitySelector.from(q, FallbackStrategy.lowerQualityOrHigherThan(q)))
            .build()
    }

    private fun buildVideo(fps60: Boolean, stabilised: Boolean): VideoCapture<Recorder> {
        recorder = buildRecorder()
        return VideoCapture.Builder(recorder)
            .apply {
                if (fps60) setTargetFrameRate(Range(60, 60))
                if (stabilised) setVideoStabilizationEnabled(true)
                // P8.12: front videos as the preview showed them, as GrapheneOS Camera's "save video as previewed".
                setMirrorMode(if (videoOptions.mirrorFront) androidx.camera.core.MirrorMode.MIRROR_MODE_ON_FRONT_ONLY else androidx.camera.core.MirrorMode.MIRROR_MODE_OFF)
            }
            .build()
            .also { it.targetRotation = rotation }
    }

    private fun cameraFlashMode(mode: FlashMode): Int = when {
        mode == FlashMode.OFF -> ImageCapture.FLASH_MODE_OFF
        lens == Lens.FRONT -> ImageCapture.FLASH_MODE_SCREEN
        mode == FlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
        else -> ImageCapture.FLASH_MODE_ON
    }

    private fun replacePreview(r: PhotoRatio) {
        if (r == previewRatio) return
        preview.surfaceProvider = null
        previewRatio = r
        preview = buildPreview(r)
        preview.surfaceProvider = surfaceProvider
    }

    /** Binds the preview and the use cases for the current mode; the state is watched once. */
    private fun bind(): Boolean {
        val cameras = provider ?: return false
        return try {
            if (bound.isNotEmpty()) cameras.unbind(*bound.toTypedArray())
            bound = emptyList()
            val cam = if (mode == CaptureMode.VIDEO && recDir != null) bindVideo(cameras) else bindPhoto(cameras)
            val first = camera == null
            camera = cam
            if (first) watch(cam)
            // A rebind can reset these; the choices stay.
            if (zoomRatio != 1f) cam.cameraControl.setZoomRatio(zoomRatio)
            if (exposureIndex != 0) cam.cameraControl.setExposureCompensationIndex(exposureIndex)
            if (torchOn) cam.cameraControl.enableTorch(true)
            true
        } catch (e: Exception) {
            events.onError()
            false
        }
    }

    private fun watch(cam: Camera) {
        val info = cam.cameraInfo
        val display = (appContext.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)
        meteringPoints = androidx.camera.core.DisplayOrientedMeteringPointFactory(display, info, 1f, 1f)
        events.onFlashAvailable(info.hasFlashUnit() || lens == Lens.FRONT)
        reportMakerModes(info)
        // P8.16: the back camera only; the S25's front camera reports it and cannot start with it.
        val zsl = offersZeroLag(lens, runCatching { info.isZslSupported }.getOrDefault(false))
        events.onPhotoAbilities(zeroShutterLag = zsl)
        if (zsl != zslSupported) {
            zslSupported = zsl
            if (photoOptions.shutter == ShutterMode.ZERO_LAG) {
                capture = buildCapture(ratio)
                if (mode == CaptureMode.PHOTO) handler.post { if (!released) bind() }
            }
        }
        val exposure = info.exposureState
        if (exposure.isExposureCompensationSupported) {
            val range = exposure.exposureCompensationRange
            events.onExposureRange(range.lower, range.upper, exposure.exposureCompensationStep.toFloat())
        }
        info.zoomState.observe(lifecycle) { z ->
            val span = z.minZoomRatio to z.maxZoomRatio
            if (span != reportedZoom) {
                reportedZoom = span
                events.onZoomRange(span.first, span.second)
            }
        }
        info.cameraState.observe(lifecycle) { state ->
            when {
                state.error != null && state.error!!.type == CameraState.ErrorType.CRITICAL -> events.onError()
                state.type == CameraState.Type.OPEN -> events.onOpened()
            }
        }
    }

    private fun bindPhoto(cameras: ProcessCameraProvider): Camera {
        replacePreview(ratio)
        snapshot = null
        if (frameListener != null) {
            // P34.3: Doc scan adds the analysis stream; a camera that refuses three use cases is bound without it.
            val stream = analysis ?: buildAnalysis(ratio).also { analysis = it }
            val withFrames = try {
                cameras.bindToLifecycle(lifecycle, photoSelector(cameras), preview, capture, stream).also { bound = listOf(preview, capture, stream) }
            } catch (e: IllegalArgumentException) {
                runCatching { cameras.unbind(preview, capture, stream) }
                null
            }
            if (withFrames != null) return withFrames
            stream.clearAnalyzer()
            analysis = null
        }
        return cameras.bindToLifecycle(lifecycle, photoSelector(cameras), preview, capture).also { bound = listOf(preview, capture) }
    }

    /** About 640 x 480 RGBA frames in the photo's shape, only the latest kept, read on [analysisThread]. */
    private fun buildAnalysis(r: PhotoRatio): ImageAnalysis {
        val thread = analysisThread ?: java.util.concurrent.Executors.newSingleThreadExecutor { task ->
            Thread(task, "doc-scan-frames").apply { isDaemon = true }
        }.also { analysisThread = it }
        return ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(ratioSelector(r))
                    .setResolutionStrategy(ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build(),
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
            .also { it.setAnalyzer(thread, ::analyse) }
    }

    /** On the analysis thread: one frame into the reused buffer, to the listener, at most every [FRAME_GAP_MS]. */
    private fun analyse(image: ImageProxy) {
        try {
            val listener = frameListener ?: return
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastFrameAt < FRAME_GAP_MS) return
            lastFrameAt = now
            val plane = image.planes[0]
            val buffer = plane.buffer
            val n = buffer.remaining()
            if (frameRgba.size < n) {
                frameRgba.fill(0)
                frameRgba = ByteArray(n)
            }
            buffer.get(frameRgba, 0, n)
            val w = image.width
            val h = image.height
            if (frameArgb.size != w * h) {
                frameArgb.fill(0)
                frameArgb = IntArray(w * h)
            }
            val row = plane.rowStride
            val step = plane.pixelStride
            val rgba = frameRgba
            val px = frameArgb
            for (y in 0 until h) {
                var o = y * row
                val d = y * w
                for (x in 0 until w) {
                    px[d + x] = (0xFF shl 24) or ((rgba[o].toInt() and 0xFF) shl 16) or
                        ((rgba[o + 1].toInt() and 0xFF) shl 8) or (rgba[o + 2].toInt() and 0xFF)
                    o += step
                }
            }
            val frame = com.cairnlabs.core.camera.ScanFrame(px, w, h, image.imageInfo.rotationDegrees, lens == Lens.FRONT, now)
            runCatching { listener(frame) }
        } catch (_: Exception) {
            // A bad frame is skipped; the next one comes a moment later.
        } finally {
            image.close()
        }
    }

    /** Zeroes the frame buffers on the analysis thread, after any frame being read there. */
    private fun wipeFrames() {
        val thread = analysisThread ?: return
        runCatching {
            thread.execute {
                frameRgba.fill(0)
                frameArgb.fill(0)
                frameRgba = ByteArray(0)
                frameArgb = IntArray(0)
            }
        }
    }

    override fun setFrameListener(listener: ((com.cairnlabs.core.camera.ScanFrame) -> Unit)?) {
        if (released) return
        val had = frameListener != null
        frameListener = listener
        capture.targetRotation = shotRotation()
        if (listener == null) {
            analysis?.clearAnalyzer()
            analysis = null
            wipeFrames()
        }
        // The analysis stream is bound or unbound with the photo use cases.
        if (had != (listener != null) && camera != null && mode == CaptureMode.PHOTO) bind()
    }

    /**
     * P34.3: Sealed Scan's focus on the page before the shot: autofocus and metering at ([x], [y]) of the preview, then
     * [then] once the camera reports it settled or after [FOCUS_WAIT_MS], whichever is first, and once only.
     */
    override fun focusForShot(x: Float, y: Float, then: () -> Unit) {
        val control = camera?.cameraControl
        val points = meteringPoints
        if (released || control == null || points == null) return then()
        val action = FocusMeteringAction.Builder(points.createPoint(x, y), FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(4, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        val future = runCatching { control.startFocusAndMetering(action) }.getOrNull() ?: return then()
        scanFocusHeld = true
        var done = false
        val go = Runnable {
            if (done) return@Runnable
            done = true
            then()
        }
        future.addListener(go, main)
        handler.postDelayed(go, FOCUS_WAIT_MS)
    }

    /**
     * The lens, or the lens with the maker mode on (P8.11). The extensions
     * manager, which loads the phone maker's library into this process, is
     * made only once a mode is chosen; until it is ready the camera's own is
     * bound and it rebinds when it is.
     */
    private fun photoSelector(cameras: ProcessCameraProvider): CameraSelector {
        val m = makerMode ?: return selector(lens)
        val em = extensions
        if (em == null) {
            if (!extensionsLoading) {
                extensionsLoading = true
                val future = androidx.camera.extensions.ExtensionsManager.getInstanceAsync(appContext, cameras)
                future.addListener({
                    extensionsLoading = false
                    if (released) return@addListener
                    extensions = runCatching { future.get() }.getOrNull()
                    if (extensions == null) makerModeFailed() else if (makerMode != null && mode == CaptureMode.PHOTO) bind()
                }, main)
            }
            return selector(lens)
        }
        val ext = extensionMode(m)
        val usable = runCatching { em.isExtensionAvailable(selector(lens), ext) }.getOrDefault(false)
        if (!usable) {
            handler.post { makerModeFailed() }
            return selector(lens)
        }
        return em.getExtensionEnabledCameraSelector(selector(lens), ext)
    }

    /** The scene went dark or bright (P8.16): with Zero lag chosen, the capture is rebuilt for it, after a photo in flight. */
    private fun sceneChanged(nowDark: Boolean) {
        if (released || nowDark == dark) return
        dark = nowDark
        if (!watchesTheScene(photoOptions.shutter, zslSupported, makerMode)) return
        if (shotsInFlight > 0) rebindAfterShot = true else rebindCapture()
    }

    private fun rebindCapture() {
        capture = buildCapture(ratio)
        if (camera != null && mode == CaptureMode.PHOTO) bind()
    }

    private fun shotDone() {
        if (shotsInFlight > 0) shotsInFlight--
        if (shotsInFlight > 0 || !rebindAfterShot) return
        rebindAfterShot = false
        if (!released && watchesTheScene(photoOptions.shutter, zslSupported, makerMode)) rebindCapture()
    }

    private fun makerModeFailed() {
        if (released || makerMode == null) return
        makerMode = null
        capture = buildCapture(ratio)
        events.onMakerModeFailed()
        if (mode == CaptureMode.PHOTO) bind()
    }

    override fun setMakerMode(mode: MakerMode?) {
        if (released || mode == makerMode) return
        makerMode = mode
        capture = buildCapture(ratio)
        if (camera != null && this.mode == CaptureMode.PHOTO) bind()
    }

    /**
     * The maker modes this lens offers, from the phone's camera service
     * (Camera2's extension list, API 31+), so listing them loads none of the
     * maker's code into this process (P8.11).
     */
    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun reportMakerModes(info: androidx.camera.core.CameraInfo) {
        if (android.os.Build.VERSION.SDK_INT < 31) return events.onMakerModes(emptySet())
        val modes = runCatching {
            val id = androidx.camera.camera2.interop.Camera2CameraInfo.from(info).cameraId
            val manager = appContext.getSystemService(android.hardware.camera2.CameraManager::class.java)
            manager.getCameraExtensionCharacteristics(id).supportedExtensions.mapNotNull(::makerModeOf).toSet()
        }.getOrDefault(emptySet())
        events.onMakerModes(modes)
    }

    /**
     * Preview, recorder and, if they fit, the photo-while-recording capture
     * (P8.4). 60 fps the camera refuses in this combination falls back to 30.
     */
    private fun bindVideo(cameras: ProcessCameraProvider): Camera {
        replacePreview(PhotoRatio.SIXTEEN_NINE)
        val info = cameras.getCameraInfo(selector(lens))
        val canStabilise = runCatching { Recorder.getVideoCapabilities(info).isStabilizationSupported }.getOrDefault(false)
        val qualities = runCatching {
            Recorder.getVideoCapabilities(info).getSupportedQualities(androidx.camera.core.DynamicRange.SDR)
                .mapNotNull { q -> VideoQuality.entries.firstOrNull { cameraXQuality(it) == q } }.toSet()
        }.getOrDefault(emptySet())
        var can60 = runCatching { info.supportedFrameRateRanges.any { it.lower == 60 && it.upper == 60 } }.getOrDefault(false)
        val stabilised = videoOptions.stabilised && canStabilise
        var result: Pair<Camera, Boolean>? = null
        for (fps60 in listOf(videoOptions.fps60 && can60, false).distinct()) {
            video = buildVideo(fps60, stabilised)
            val shot = buildSnapshot()
            val withShot = tryBind(cameras, preview, video, shot)
            result = if (withShot != null) {
                snapshot = shot
                withShot to true
            } else {
                snapshot = null
                tryBind(cameras, preview, video)?.let { it to false }
            }
            if (result != null) break
            can60 = false
        }
        val (cam, shots) = result ?: throw IllegalStateException("video could not be bound")
        events.onVideoAbilities(VideoAbilities(fps60 = can60, stabilisation = canStabilise, snapshot = shots, qualities = qualities))
        return cam
    }

    private fun tryBind(cameras: ProcessCameraProvider, vararg cases: UseCase): Camera? = try {
        cameras.bindToLifecycle(lifecycle, selector(lens), *cases).also { bound = cases.toList() }
    } catch (e: IllegalArgumentException) {
        runCatching { cameras.unbind(*cases) }
        null
    }

    override fun setMode(mode: CaptureMode) {
        if (released || recording != null || mode == this.mode) return
        this.mode = mode
        if (camera != null) bind()
    }

    override fun setRatio(ratio: PhotoRatio) {
        if (released || ratio == this.ratio) return
        this.ratio = ratio
        capture = buildCapture(ratio)
        // P34.3: Doc scan's frames keep the photo's shape, so a point on a frame is a point on the photo.
        analysis?.clearAnalyzer()
        analysis = null
        if (camera != null && mode == CaptureMode.PHOTO) bind()
    }

    override fun setVideoOptions(options: VideoOptions) {
        if (released || recording != null || options == videoOptions) return
        videoOptions = options
        // bindVideo builds a new recorder and VideoCapture with them.
        if (camera != null && mode == CaptureMode.VIDEO) bind()
    }

    override fun setPhotoOptions(options: PhotoOptions) {
        if (released || options == photoOptions) return
        val rebuild = options.shutter != photoOptions.shutter || options.highest(lens) != photoOptions.highest(lens) ||
            options.jpegQuality != photoOptions.jpegQuality
        photoOptions = options
        if (!rebuild) return
        capture = buildCapture(ratio)
        if (camera != null && mode == CaptureMode.PHOTO) bind()
    }

    override fun setFocusTimeout(timeout: FocusTimeout) {
        if (!released) focusTimeout = timeout
    }

    override fun setTorch(on: Boolean) {
        if (released) return
        torchOn = on
        camera?.cameraControl?.enableTorch(on)
    }

    override fun setZoom(ratio: Float) {
        if (released) return
        zoomRatio = ratio
        camera?.cameraControl?.setZoomRatio(ratio)
    }

    override fun setExposure(index: Int) {
        if (released) return
        exposureIndex = index
        camera?.cameraControl?.setExposureCompensationIndex(index)
    }

    /**
     * Starts a recording to a new file in [recDir] (P7.3 decision 2), its size
     * capped so the vault's encrypted copy also fits. Events arrive on the main
     * thread, the finish included, even after [release].
     */
    @android.annotation.SuppressLint("MissingPermission") // withAudio is passed only when RECORD_AUDIO is granted
    override fun startRecording(withAudio: Boolean, events: RecordingEvents): Boolean {
        val dir = recDir ?: return false
        if (released || camera == null || mode != CaptureMode.VIDEO || recording != null) return false
        if (!dir.isDirectory && !dir.mkdirs()) return false
        val limit = (dir.usableSpace - STORAGE_MARGIN) / 2
        if (limit < MIN_RECORDING_BYTES) return false
        val file = java.io.File(dir, randomName() + ".mp4")
        val path = "${dir.name}/${file.name}"
        // P17.2 (review M1): known before it exists, so no sweep can find it unregistered.
        recordingFiles?.opening(path)
        recording = try {
            val output = FileOutputOptions.Builder(file).setFileSizeLimit(limit).build()
            val pending = recorder.prepareRecording(appContext, output)
            if (withAudio) pending.withAudioEnabled()
            pending.start(main) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> events.onStarted()
                    is VideoRecordEvent.Status ->
                        events.onDuration(event.recordingStats.recordedDurationNanos / 1_000_000)
                    is VideoRecordEvent.Finalize -> {
                        recording = null
                        earlyStop(event.error)?.let(events::onStoppedEarly)
                        val usable = !event.hasError() || event.error in KEEPABLE_ERRORS
                        if (usable && file.length() > 0) {
                            events.onFinished(path)
                        } else {
                            file.delete()
                            recordingFiles?.dropped(path)
                            events.onFinished(null)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            file.delete()
            recordingFiles?.dropped(path)
            null
        }
        return recording != null
    }

    override fun stopRecording() {
        recording?.stop()
    }

    override fun pauseRecording() {
        runCatching { recording?.pause() }
    }

    override fun resumeRecording() {
        runCatching { recording?.resume() }
    }

    override fun setRecordingMuted(muted: Boolean) {
        runCatching { recording?.mute(muted) }
    }

    fun setSurfaceProvider(surfaceProvider: Preview.SurfaceProvider?) {
        if (released) return
        this.surfaceProvider = surfaceProvider
        preview.surfaceProvider = surfaceProvider
    }

    /** Called by the preview view: the size the preview appears at, rotation applied. */
    internal fun previewSize(width: Int, height: Int) {
        if (!released) events.onPreviewSize(width, height)
    }

    /** A photo: from the main capture in photo mode, from the snapshot capture while filming (P8.4). */
    override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) = takePicture(null, onJpeg, onFailed)

    /**
     * P34.6: [onStarted] from CameraX's `onCaptureStarted`, when the exposure begins, so Doc scan's shutter sounds as
     * the photo is taken. If CameraX does not say, it runs just before the photo arrives, so a photo is never taken
     * without the sound. Once only; a shot that fails before it starts has none.
     */
    override fun takeScanPhoto(onStarted: () -> Unit, onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) =
        takePicture(onStarted, onJpeg, onFailed)

    private fun takePicture(onStarted: (() -> Unit)?, onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) {
        val use = if (mode == CaptureMode.VIDEO) snapshot else capture
        if (released || camera == null || use == null) return onFailed()
        shotsInFlight++
        var told = onStarted == null
        fun start() {
            if (told) return
            told = true
            onStarted?.invoke()
        }
        use.takePicture(main, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureStarted() = start()

            override fun onCaptureSuccess(image: ImageProxy) {
                val jpeg = try {
                    copyJpeg(image)
                } finally {
                    image.close()
                }
                letGoOfPage()
                start()
                if (jpeg == null) onFailed() else onJpeg(jpeg)
                shotDone()
            }

            override fun onError(exception: ImageCaptureException) {
                letGoOfPage()
                onFailed()
                shotDone()
            }
        })
    }

    /** P34.3: back to continuous focus for the next page after a Doc scan shot. */
    private fun letGoOfPage() {
        if (!scanFocusHeld) return
        scanFocusHeld = false
        if (!released) runCatching { camera?.cameraControl?.cancelFocusAndMetering() }
    }

    override fun setFlash(mode: FlashMode) {
        if (released) return
        flash = mode
        capture.flashMode = cameraFlashMode(mode)
    }

    override fun focusAt(x: Float, y: Float) = meter(x, y, hold = false)

    override fun lockFocusAt(x: Float, y: Float) = meter(x, y, hold = true)

    private fun meter(x: Float, y: Float, hold: Boolean) {
        val control = camera?.cameraControl ?: return
        if (released) return
        // The preview fills its box without cropping, so a point on it is a point on the
        // display-oriented frame; CameraX's display factory undoes the rotation (and the front mirror).
        val point = (meteringPoints ?: return).createPoint(x, y)
        val action = FocusMeteringAction.Builder(point).apply {
            when {
                hold || focusTimeout == FocusTimeout.OFF -> disableAutoCancel()
                else -> setAutoCancelDuration(focusTimeout.seconds.toLong(), java.util.concurrent.TimeUnit.SECONDS)
            }
        }.build()
        runCatching { control.startFocusAndMetering(action) }
    }

    /** Turns a 0..1 point on the display-oriented preview into one on the camera's output. Set once bound. */
    private var meteringPoints: androidx.camera.core.MeteringPointFactory? = null

    override fun release() {
        if (released) return
        released = true
        orientation.disable()
        // A recording stops and still finalizes; its file is saved (P7.3 decision 3).
        runCatching { recording?.stop() }
        preview.surfaceProvider = null
        runCatching { if (bound.isNotEmpty()) provider?.unbind(*bound.toTypedArray()) }
        bound = emptyList()
        camera = null
        // P34.3: no more frames; their buffers are zeroed, then the analysis thread ends.
        frameListener = null
        analysis?.clearAnalyzer()
        analysis = null
        wipeFrames()
        analysisThread?.shutdown()
        analysisThread = null
        lifecycle.destroy()
    }

    private class EngineLifecycle : LifecycleOwner {
        private val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
        fun destroy() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    companion object {
        /** P34.3: at most about 8 frames a second reach the page finder (plan §3.8). */
        private const val FRAME_GAP_MS = 120L

        /** P34.3: how long a Doc scan shot waits for the focus on the page (Sealed Scan's wait). */
        private const val FOCUS_WAIT_MS = 1200L

        internal fun extensionMode(m: MakerMode): Int = when (m) {
            MakerMode.AUTO -> androidx.camera.extensions.ExtensionMode.AUTO
            MakerMode.HDR -> androidx.camera.extensions.ExtensionMode.HDR
            MakerMode.NIGHT -> androidx.camera.extensions.ExtensionMode.NIGHT
            MakerMode.PORTRAIT -> androidx.camera.extensions.ExtensionMode.BOKEH
            MakerMode.RETOUCH -> androidx.camera.extensions.ExtensionMode.FACE_RETOUCH
        }

        /** Camera2's extension constant as a maker mode (API 31+). */
        internal fun makerModeOf(extension: Int): MakerMode? = when (extension) {
            android.hardware.camera2.CameraExtensionCharacteristics.EXTENSION_AUTOMATIC -> MakerMode.AUTO
            android.hardware.camera2.CameraExtensionCharacteristics.EXTENSION_HDR -> MakerMode.HDR
            android.hardware.camera2.CameraExtensionCharacteristics.EXTENSION_NIGHT -> MakerMode.NIGHT
            android.hardware.camera2.CameraExtensionCharacteristics.EXTENSION_BOKEH -> MakerMode.PORTRAIT
            android.hardware.camera2.CameraExtensionCharacteristics.EXTENSION_FACE_RETOUCH -> MakerMode.RETOUCH
            else -> null
        }

        internal fun cameraXQuality(q: VideoQuality): Quality = when (q) {
            VideoQuality.SD -> Quality.SD
            VideoQuality.HD -> Quality.HD
            VideoQuality.FHD -> Quality.FHD
            VideoQuality.UHD -> Quality.UHD
        }

        /** Why a recording ended on its own, for the screen to say (P8.12); null for a stop or an ordinary end. */
        internal fun earlyStop(error: Int): RecordingStop? = when (error) {
            VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE, VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED -> RecordingStop.STORAGE_FULL
            VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE -> RecordingStop.CAMERA_LOST
            else -> null
        }

        /** The CameraX capture mode for [shutter]; zero shutter lag only where the lens has it (P8.10) and the scene is not dark (P8.16). */
        @androidx.annotation.OptIn(androidx.camera.core.ExperimentalZeroShutterLag::class)
        internal fun captureMode(shutter: ShutterMode, zslSupported: Boolean, dark: Boolean): Int = when {
            shootsZeroLag(shutter, zslSupported, dark) -> ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG
            shutter == ShutterMode.FOCUSED -> ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
            else -> ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
        }

        /** How long the white screen shows before the front camera exposes (P8.4). */
        const val SCREEN_FLASH_SETTLE_MS = 300L

        /** Left free on the phone when sizing a recording's limit. */
        const val STORAGE_MARGIN = 500L * 1024 * 1024

        /** Too little room for this, and recording does not start. */
        const val MIN_RECORDING_BYTES = 50L * 1024 * 1024

        /** Endings that still leave a playable file: it is kept and saved. */
        private val KEEPABLE_ERRORS = setOf(
            VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE,
            VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
            VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED,
            VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE,
        )

        /** A random file name: no date or count that says how many were taken. */
        private fun randomName(): String = VaultCrypto.randomBytes(16).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

        fun selector(lens: Lens): CameraSelector =
            if (lens == Lens.FRONT) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA

        /** Whether the phone has [lens], from the system's camera features. */
        fun hasLens(context: Context, lens: Lens): Boolean {
            val pm = context.packageManager
            return when (lens) {
                Lens.BACK -> pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA)
                Lens.FRONT -> pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_FRONT)
            }
        }

        /**
         * The JPEG out of the camera's buffer, which is then zeroed if the
         * buffer allows it (the camera reuses it). Null if it is not a JPEG.
         */
        internal fun copyJpeg(image: ImageProxy): ByteArray? {
            if (image.format != android.graphics.ImageFormat.JPEG || image.planes.isEmpty()) return null
            val buffer = image.planes[0].buffer
            buffer.rewind()
            val jpeg = ByteArray(buffer.remaining())
            buffer.get(jpeg)
            if (!buffer.isReadOnly) {
                buffer.rewind()
                val zeros = ByteArray(minOf(64 * 1024, jpeg.size).coerceAtLeast(1))
                while (buffer.hasRemaining()) buffer.put(zeros, 0, minOf(zeros.size, buffer.remaining()))
            }
            if (jpeg.size < 4 || jpeg[0] != 0xFF.toByte() || jpeg[1] != 0xD8.toByte()) {
                VaultCrypto.wipe(jpeg)
                return null
            }
            return jpeg
        }
    }
}

/**
 * The camera preview on a secure `SurfaceView` (P7.1 decision 3):
 * `setSecure(true)`, because the window's FLAG_SECURE does not reliably cover
 * a SurfaceView's own layer. CameraX's `PreviewView` cannot be used: its
 * surface cannot be marked secure.
 *
 * It hands CameraX the surface once the view's buffer has the size CameraX
 * asked for, as `PreviewView` does. The camera framework rotates the frames
 * for a SurfaceView, so the size reported back has the rotation applied.
 */
class SecurePreviewView(context: Context, private val engine: CameraXEngine) : SurfaceView(context), SurfaceHolder.Callback {

    private var request: SurfaceRequest? = null
    private var provided = false
    private var surfaceSize: Size? = null
    private val main = ContextCompat.getMainExecutor(context)

    init {
        if (!com.cairnlabs.core.ScreenCapturePolicy.allowed) setSecure(true)
        holder.addCallback(this)
    }

    private val surfaceProvider = Preview.SurfaceProvider { newRequest ->
        request?.let { if (!provided) it.willNotProvideSurface() }
        request = newRequest
        provided = false
        val resolution = newRequest.resolution
        holder.setFixedSize(resolution.width, resolution.height)
        newRequest.setTransformationInfoListener(main) { info ->
            val turned = info.rotationDegrees % 180 != 0
            engine.previewSize(
                if (turned) resolution.height else resolution.width,
                if (turned) resolution.width else resolution.height,
            )
        }
        tryProvide()
    }

    /** Attach to the engine; call when the view is on screen. */
    fun attach() = engine.setSurfaceProvider(surfaceProvider)

    fun detach() {
        engine.setSurfaceProvider(null)
        request?.let { if (!provided) it.willNotProvideSurface() }
        request = null
    }

    private fun tryProvide() {
        val r = request ?: return
        if (provided || surfaceSize != r.resolution) return
        provided = true
        r.provideSurface(holder.surface, main) { }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {}

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        surfaceSize = Size(width, height)
        tryProvide()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceSize = null
        // The surface CameraX was given is gone: drop the request so a new one is asked for.
        if (provided) {
            request = null
            provided = false
        }
    }
}
