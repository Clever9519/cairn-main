package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.IosVaultFileSystem
import com.cairnlabs.core.media.IosImages
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.get
import kotlinx.cinterop.plus
import kotlinx.cinterop.readValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import platform.AVFoundation.AVCaptureConnection
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureDeviceFormat
import platform.AVFoundation.AVCaptureDeviceInput
import platform.AVFoundation.AVCaptureDevicePositionBack
import platform.AVFoundation.AVCaptureDevicePositionFront
import platform.AVFoundation.AVCaptureDeviceRotationCoordinator
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInDualCamera
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInDualWideCamera
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInTripleCamera
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInWideAngleCamera
import platform.AVFoundation.AVCaptureExposureModeContinuousAutoExposure
import platform.AVFoundation.AVCaptureExposureModeAutoExpose
import platform.AVFoundation.AVCaptureFileOutput
import platform.AVFoundation.AVCaptureFileOutputRecordingDelegateProtocol
import platform.AVFoundation.AVCaptureFlashModeAuto
import platform.AVFoundation.AVCaptureFlashModeOff
import platform.AVFoundation.AVCaptureFlashModeOn
import platform.AVFoundation.AVCaptureFocusModeAutoFocus
import platform.AVFoundation.AVCaptureFocusModeContinuousAutoFocus
import platform.AVFoundation.AVCaptureMovieFileOutput
import platform.AVFoundation.AVCaptureOutput
import platform.AVFoundation.AVCapturePhoto
import platform.AVFoundation.AVCapturePhotoCaptureDelegateProtocol
import platform.AVFoundation.AVCapturePhotoOutput
import platform.AVFoundation.AVCapturePhotoQualityPrioritizationBalanced
import platform.AVFoundation.AVCapturePhotoQualityPrioritizationQuality
import platform.AVFoundation.AVCapturePhotoQualityPrioritizationSpeed
import platform.AVFoundation.AVCapturePhotoSettings
import platform.AVFoundation.AVCaptureResolvedPhotoSettings
import platform.AVFoundation.AVCaptureSession
import platform.AVFoundation.AVCaptureSessionPreset1280x720
import platform.AVFoundation.AVCaptureSessionPreset1920x1080
import platform.AVFoundation.AVCaptureSessionPreset3840x2160
import platform.AVFoundation.AVCaptureSessionPreset640x480
import platform.AVFoundation.AVCaptureSessionPresetPhoto
import platform.AVFoundation.AVCaptureTorchModeOff
import platform.AVFoundation.AVCaptureTorchModeOn
import platform.AVFoundation.AVCaptureVideoDataOutput
import platform.AVFoundation.AVCaptureVideoDataOutputSampleBufferDelegateProtocol
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVCaptureVideoStabilizationModeAuto
import platform.AVFoundation.AVCaptureVideoStabilizationModeOff
import platform.AVFoundation.AVCaptureVideoStabilizationModeStandard
import platform.AVFoundation.AVErrorMaximumFileSizeReached
import platform.AVFoundation.AVErrorRecordingSuccessfullyFinishedKey
import platform.AVFoundation.AVFrameRateRange
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVVideoCodecKey
import platform.AVFoundation.AVVideoCodecTypeJPEG
import platform.AVFoundation.adjustingExposure
import platform.AVFoundation.adjustingFocus
import platform.AVFoundation.defaultDeviceWithDeviceType
import platform.AVFoundation.exposurePointOfInterest
import platform.AVFoundation.exposurePointOfInterestSupported
import platform.AVFoundation.fileDataRepresentation
import platform.AVFoundation.focusPointOfInterest
import platform.AVFoundation.focusPointOfInterestSupported
import platform.AVFoundation.hasFlash
import platform.AVFoundation.hasTorch
import platform.AVFoundation.isFocusModeSupported
import platform.AVFoundation.isExposureModeSupported
import platform.AVFoundation.isTorchModeSupported
import platform.AVFoundation.maxAvailableVideoZoomFactor
import platform.AVFoundation.minAvailableVideoZoomFactor
import platform.AVFoundation.maxExposureTargetBias
import platform.AVFoundation.minExposureTargetBias
import platform.AVFoundation.setExposureTargetBias
import platform.AVFoundation.torchMode
import platform.AVFoundation.focusMode
import platform.AVFoundation.exposureMode
import platform.AVFoundation.videoZoomFactor
import platform.AVFoundation.virtualDeviceSwitchOverVideoZoomFactors
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRect
import platform.CoreGraphics.CGRectZero
import platform.CoreMedia.CMSampleBufferGetImageBuffer
import platform.CoreMedia.CMSampleBufferRef
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.CMVideoFormatDescriptionGetDimensions
import platform.CoreVideo.CVPixelBufferGetBaseAddress
import platform.CoreVideo.CVPixelBufferGetBytesPerRow
import platform.CoreVideo.CVPixelBufferGetHeight
import platform.CoreVideo.CVPixelBufferGetWidth
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelBufferLock_ReadOnly
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.Foundation.NSError
import platform.Foundation.NSNumber
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSProcessInfoThermalState
import platform.Foundation.thermalState
import platform.Foundation.NSURL
import platform.QuartzCore.CATransaction
import platform.UIKit.UIBlurEffect
import platform.UIKit.UIBlurEffectStyle
import platform.UIKit.UIColor
import platform.UIKit.UIView
import platform.UIKit.UIViewAutoresizingFlexibleHeight
import platform.UIKit.UIViewAutoresizingFlexibleWidth
import platform.UIKit.UIVisualEffectView
import platform.UIKit.accessibilityLabel
import platform.UIKit.isAccessibilityElement
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_queue_t
import platform.darwin.dispatch_time
import kotlin.concurrent.AtomicInt
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The video sizes as Apple's session presets, smallest first (P8.12's qualities). */
@OptIn(ExperimentalForeignApi::class)
private fun presetFor(quality: VideoQuality): String? = when (quality) {
    VideoQuality.SD -> AVCaptureSessionPreset640x480
    VideoQuality.HD -> AVCaptureSessionPreset1280x720
    VideoQuality.FHD -> AVCaptureSessionPreset1920x1080
    VideoQuality.UHD -> AVCaptureSessionPreset3840x2160
}

/** The long side of each video size, to find a format that records it at 60 frames a second. */
private fun longSideOf(quality: VideoQuality): Int = when (quality) {
    VideoQuality.SD -> 640
    VideoQuality.HD -> 1280
    VideoQuality.FHD -> 1920
    VideoQuality.UHD -> 3840
}

/**
 * P33.11: the camera's live preview, Apple's preview layer over the session, filling this view (aspect fill). It is a
 * plain `UIView`, so SwiftUI holds it in a `UIViewRepresentable`; it draws nothing of the vault, and the lock cover is its
 * own window above it (rule 4 on iPhone). Each layout also turns the preview to match how the phone is held.
 *
 * P33.23 (Owner, build 19): while the camera opens, or changes its mode, a curtain hides what the sensor does meanwhile
 * (black, a jump, the wrong zoom): black at first, then the last picture blurred. It fades once the new picture runs.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosCameraPreviewView : UIView(frame = CGRectZero.readValue()) {
    val previewLayer = AVCaptureVideoPreviewLayer()

    /** Told the preview's turn whenever the view is laid out (main thread). */
    internal var onLayout: (() -> Unit)? = null

    private var curtain: UIView? = null

    /**
     * The picture, blurred, until [lift]: a blur over the live preview, which keeps its last frame while the session
     * changes. Build 22 (Owner: the camera's changes should not flash): a snapshot of a preview layer is black, so the
     * old curtain went black at every change. Nothing if a curtain is there already. Main thread.
     */
    internal fun hold() {
        if (curtain != null) return
        val cover = UIView(frame = bounds).apply {
            autoresizingMask = UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight
            userInteractionEnabled = false
            alpha = 0.0
        }
        val blur = UIVisualEffectView(effect = UIBlurEffect.effectWithStyle(UIBlurEffectStyle.UIBlurEffectStyleDark))
        blur.setFrame(bounds)
        blur.autoresizingMask = UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight
        cover.addSubview(blur)
        addSubview(cover)
        curtain = cover
        UIView.animateWithDuration(HOLD_S, animations = { cover.alpha = 1.0 })
    }

    /** The curtain fades and goes, over [seconds]. Main thread. */
    internal fun lift(seconds: Double = CURTAIN_S) {
        val cover = curtain ?: return
        curtain = null
        UIView.animateWithDuration(seconds, animations = { cover.alpha = 0.0 }, completion = { _ -> cover.removeFromSuperview() })
    }

    private fun newCurtain(): UIView = UIView(frame = bounds).apply {
        backgroundColor = UIColor.blackColor
        autoresizingMask = UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight
        userInteractionEnabled = false
    }

    init {
        backgroundColor = UIColor.blackColor
        previewLayer.videoGravity = AVLayerVideoGravityResizeAspectFill
        previewLayer.backgroundColor = UIColor.blackColor.CGColor
        layer.addSublayer(previewLayer)
        // VoiceOver reads it as one picture, as Android's "Camera preview".
        isAccessibilityElement = true
        accessibilityLabel = "Camera preview"
        // Black until the first picture.
        curtain = newCurtain().also(::addSubview)
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        previewLayer.frame = bounds
        CATransaction.commit()
        onLayout?.invoke()
    }
}

/** How long the curtain takes to fade. */
private const val CURTAIN_S = 0.22

/** How long the first picture takes to come up. */
private const val FIRST_CURTAIN_S = 0.35

/** How long the blur takes to come over the picture at a change. */
private const val HOLD_S = 0.15

/**
 * The camera for one lens on iPhone (P33.11), Apple's AVFoundation behind the shared [CameraEngine], as CameraX is on
 * Android (`CameraXEngine`). Main thread for every call; [events] arrive on the main thread too.
 *
 * - **Session:** one `AVCaptureSession` per engine, configured and started on its own serial queue (starting blocks).
 *   The back camera is Apple's virtual device (triple, dual wide, dual or wide), so zoom below 1 reaches the ultrawide
 *   the way Apple's own camera does; 1 is the wide lens.
 * - **Photos** come from `AVCapturePhotoOutput` as JPEG in memory ([takePhoto], wiped by whoever takes it), never a
 *   file. 16:9 photos are cut from the 4:3 picture, keeping its EXIF turn, since iPhone takes stills at 4:3. The front
 *   camera's photo is not mirrored here: the shared model mirrors it as the preview showed it (P8.10).
 * - **Videos** record to `rec/` (rule 6 on iPhone: "complete unless open" while written, swept at every launch and
 *   lock) through `AVCaptureMovieFileOutput`, a QuickTime movie. The finish arrives even after [release]: leaving the
 *   app stops a recording, and it is still sealed (rule 5).
 * - **Doc scan's frames** ([setFrameListener]) come from a small BGRA stream, at most one every [frameGap], into
 *   one reused buffer that is zeroed when the listener is cleared. They never leave memory (rules 4 and 6).
 * - **Shutter sound:** Apple's own is switched off where iOS allows it ([soundSuppressed]), so the shared model's
 *   choice decides; where the law requires it, iOS plays it and cannot be stopped.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosCameraEngine(
    private val lens: Lens,
    private val events: CameraEvents,
    /** The app's file system, for `rec/` (rule 6). */
    private val files: IosVaultFileSystem,
    /** Rule 5: a recording's file is known before it exists, so no sweep can take it from under the seal. */
    private val recordingFiles: RecordingFiles? = null,
) : CameraEngine {

    private val session = AVCaptureSession()
    private val queue: dispatch_queue_t = dispatch_queue_create("cairn.camera.session", null)
    private val frameQueue: dispatch_queue_t = dispatch_queue_create("cairn.camera.frames", null)

    /** The view SwiftUI shows; made here so the session and its preview are one. */
    val preview = IosCameraPreviewView()

    private var device: AVCaptureDevice? = null
    private var input: AVCaptureDeviceInput? = null
    private var audioInput: AVCaptureDeviceInput? = null
    private val photoOutput = AVCapturePhotoOutput()
    private val movieOutput = AVCaptureMovieFileOutput()
    private var frameOutput: AVCaptureVideoDataOutput? = null
    private var rotation: AVCaptureDeviceRotationCoordinator? = null

    private var mode = CaptureMode.PHOTO
    private var flash = FlashMode.OFF
    private var ratio = PhotoRatio.FOUR_THREE
    private var photoOptions = PhotoOptions()
    private var videoOptions = VideoOptions()
    private var focusTimeout = FocusTimeout.FIVE

    /** The zoom factor Apple calls 1 on the wide lens: 2 on a dual-wide back camera, 1 elsewhere. */
    private var wideFactor = 1.0

    @kotlin.concurrent.Volatile
    private var released = false
    private var opened = false
    private var firstFrameSeen = false

    /** Changes to the session asked for and not yet made; the curtain stays until there are none. Main thread. */
    private var changes = 1

    /** What the session was last bound for ([shape]); on [queue]. */
    private var bound: List<Any>? = null

    /** The scanner's pages lie over the camera ([setCovered]): the session stands still. */
    @kotlin.concurrent.Volatile
    private var covered = false

    /** Each focus a tap starts; a later tap's timer does not undo an earlier one's hold. */
    private var focusGen = 0

    // ---- recording ----
    private var recordingEvents: RecordingEvents? = null
    private var recordingPath: String? = null
    private var durationGen = 0
    private val recordingDelegate = RecordingDelegate()

    // ---- Doc scan frames (frame queue) ----
    @kotlin.concurrent.Volatile
    private var frameListener: ((ScanFrame) -> Unit)? = null
    private var frameArgb = IntArray(0)
    private var nextFrameAt = 0L
    private val frameDelegate = FrameDelegate()

    /** The preview's turn for the frames, written on the main thread, read on the frame queue. */
    private val previewTurn = AtomicInt(90)

    /** The zoom and the light as last chosen, to set again after the session changes. */
    @kotlin.concurrent.Volatile
    private var zoomRatio = 1f

    @kotlin.concurrent.Volatile
    private var torchOn = false

    /** The preview's short and long side (main thread), and the size last told. */
    private var uprightSize: Pair<Int, Int>? = null
    private var toldSize: Pair<Int, Int>? = null

    // Last of the fields: from here the session's queue reads them.
    init {
        preview.previewLayer.session = session
        preview.onLayout = {
            turnPreview()
            // The turn is known a moment after the screen has turned.
            after(TURN_MS) { if (!released) turnPreview() }
        }
        if (lens == Lens.FRONT) {
            // The front preview is a mirror, as Apple's own camera shows it.
            preview.previewLayer.connection?.automaticallyAdjustsVideoMirroring = true
        }
        dispatch_async(queue) { configure(first = true) }
    }

    // ---- set-up --------------------------------------------------------------------------------

    private fun pickDevice(): AVCaptureDevice? {
        val video = AVMediaTypeVideo ?: return null
        if (lens == Lens.FRONT) {
            return AVCaptureDevice.defaultDeviceWithDeviceType(AVCaptureDeviceTypeBuiltInWideAngleCamera ?: return null, video, AVCaptureDevicePositionFront)
        }
        for (type in listOf(AVCaptureDeviceTypeBuiltInTripleCamera, AVCaptureDeviceTypeBuiltInDualWideCamera, AVCaptureDeviceTypeBuiltInDualCamera, AVCaptureDeviceTypeBuiltInWideAngleCamera)) {
            val t = type ?: continue
            AVCaptureDevice.defaultDeviceWithDeviceType(t, video, AVCaptureDevicePositionBack)?.let { return it }
        }
        return null
    }

    /** On [queue]: the inputs and outputs for the current mode. Rebinds when the mode or a choice that shapes it changes. */
    private fun configure(first: Boolean = false) {
        if (released) return
        try {
            if (first) {
                val picked = pickDevice() ?: return onMain { if (!released) events.onError() }
                device = picked
                input = AVCaptureDeviceInput.deviceInputWithDevice(picked, null) ?: return onMain { if (!released) events.onError() }
                // The wide lens is Apple's 1x; on a virtual back camera it is the first switch-over factor.
                wideFactor = (picked.virtualDeviceSwitchOverVideoZoomFactors.firstOrNull() as? NSNumber)?.doubleValue ?: 1.0
            }
            val d = device ?: return
            // Choices made while the camera was still opening are in it already: binding again would show black twice.
            val wanted = shape()
            if (wanted == bound) return onMain { changed(first = false) }
            bound = wanted
            session.beginConfiguration()
            try {
                if (first) input?.let { if (session.canAddInput(it)) session.addInput(it) }
                bindOutputs(d)
            } finally {
                session.commitConfiguration()
            }
            if (mode == CaptureMode.VIDEO) chooseVideoFormat(d)
            // A new size or format puts the zoom back to the widest lens and the light out. The zoom is set before the
            // picture runs, or its first frames are the ultrawide's (build 19: "zoomed differently").
            zoomNow(d, zoomRatio)
            if (!session.running && !covered) session.startRunning()
            zoomNow(d, zoomRatio)
            if (torchOn) applyTorch(true)
            reportLens(d)
            onMain {
                if (released) return@onMain
                if (first) {
                    rotation = AVCaptureDeviceRotationCoordinator(device = d, previewLayer = preview.previewLayer)
                    turnPreview()
                    opened = true
                    events.onOpened()
                }
                changed(first)
            }
            // Walks through every format of the camera: after the picture is there, not before.
            reportVideo(d)
        } catch (_: Throwable) {
            onMain { if (!released) events.onError() }
        }
    }

    /** Everything that decides how the session is bound. */
    private fun shape(): List<Any> = when (mode) {
        CaptureMode.PHOTO -> listOf(mode, photoOptions.shutter, photoOptions.highest(lens))
        CaptureMode.VIDEO -> listOf(mode, photoOptions.shutter, videoOptions, IosCameraPermission.microphoneAllowed())
    }

    private fun bindOutputs(d: AVCaptureDevice) {
        // The photo output stays in both modes: a photo while recording comes from it (P8.4's snapshot).
        if (!session.outputs.contains(photoOutput) && session.canAddOutput(photoOutput)) session.addOutput(photoOutput)
        // Known before the first photo, so its click is the camera's own choice too (build 15's first shot was silent).
        soundSuppressed = photoOutput.shutterSoundSuppressionSupported
        // No more than the shutter's choice needs: the most made the camera keep more work ready all the time (P33.23).
        photoOutput.maxPhotoQualityPrioritization = priority()
        when (mode) {
            CaptureMode.PHOTO -> {
                if (session.outputs.contains(movieOutput)) session.removeOutput(movieOutput)
                audioInput?.let { session.removeInput(it) }
                audioInput = null
                AVCaptureSessionPresetPhoto?.let { if (session.canSetSessionPreset(it)) session.sessionPreset = it }
                @Suppress("DEPRECATION")
                photoOutput.highResolutionCaptureEnabled = photoOptions.highest(lens)
                // Always there in Photo and quiet until Doc scan listens: adding it only then stopped and restarted the
                // picture at every change between the two (build 17).
                bindFrames(true)
                runFrames()
            }
            CaptureMode.VIDEO -> {
                bindFrames(false)
                presetFor(videoOptions.quality)?.let { preset ->
                    if (session.canSetSessionPreset(preset)) session.sessionPreset = preset
                }
                if (!session.outputs.contains(movieOutput) && session.canAddOutput(movieOutput)) session.addOutput(movieOutput)
                // The microphone joins only once it is allowed (the shared model asks when Video is first chosen).
                if (audioInput == null && IosCameraPermission.microphoneAllowed()) {
                    AVMediaTypeAudio?.let { audio ->
                        AVCaptureDevice.defaultDeviceWithMediaType(audio)?.let { mic ->
                            AVCaptureDeviceInput.deviceInputWithDevice(mic, null)?.let { made ->
                                if (session.canAddInput(made)) {
                                    session.addInput(made)
                                    audioInput = made
                                }
                            }
                        }
                    }
                }
                movieConnection()?.let { c ->
                    val wanted = if (videoOptions.stabilised) AVCaptureVideoStabilizationModeAuto else AVCaptureVideoStabilizationModeOff
                    if (c.supportsVideoStabilization) c.preferredVideoStabilizationMode = wanted
                }
            }
        }
        // The front camera's stills and videos are not mirrored here (the shared model and the saver decide).
        photoConnection()?.let { c ->
            if (c.supportsVideoMirroring) {
                c.automaticallyAdjustsVideoMirroring = false
                c.videoMirrored = false
            }
        }
        if (lens == Lens.FRONT) {
            movieConnection()?.let { c ->
                if (c.supportsVideoMirroring) {
                    c.automaticallyAdjustsVideoMirroring = false
                    c.videoMirrored = videoOptions.mirrorFront
                }
            }
        }
    }

    private fun bindFrames(on: Boolean) {
        val had = frameOutput
        if (on && had == null) {
            val out = AVCaptureVideoDataOutput()
            out.videoSettings = mapOf<Any?, Any?>("PixelFormatType" to NSNumber(unsignedInt = kCVPixelFormatType_32BGRA))
            out.alwaysDiscardsLateVideoFrames = true
            out.setSampleBufferDelegate(frameDelegate, frameQueue)
            if (session.canAddOutput(out)) {
                session.addOutput(out)
                frameOutput = out
            }
            // A camera that refuses the extra stream binds without it: the scanner then finds edges on each photo only.
        } else if (!on && had != null) {
            had.setSampleBufferDelegate(null, null)
            session.removeOutput(had)
            frameOutput = null
        }
    }

    /** On [queue]: the frames flow only while Doc scan listens, so a quiet stream costs no work and no heat. */
    private fun runFrames() {
        val c = AVMediaTypeVideo?.let { frameOutput?.connectionWithMediaType(it) } ?: return
        val wanted = frameListener != null
        if (c.enabled != wanted) c.enabled = wanted
    }

    /** On [queue], video mode: the size and frame rate chosen, where this lens has them (P8.12), else the next smaller. */
    private fun chooseVideoFormat(d: AVCaptureDevice) {
        if (!videoOptions.fps60) return
        val long = longSideOf(videoOptions.quality)
        val format = d.formats.filterIsInstance<AVCaptureDeviceFormat>().firstOrNull { f ->
            val (w, h) = dimensions(f)
            max(w, h) == long && f.videoSupportedFrameRateRanges.filterIsInstance<AVFrameRateRange>().any { it.maxFrameRate >= 59.9 }
        } ?: return
        if (!d.lockForConfiguration(null)) return
        try {
            d.activeFormat = format
            d.activeVideoMinFrameDuration = CMTimeMake(1, 60)
            d.activeVideoMaxFrameDuration = CMTimeMake(1, 60)
        } finally {
            d.unlockForConfiguration()
        }
    }

    private fun dimensions(f: AVCaptureDeviceFormat): Pair<Int, Int> =
        CMVideoFormatDescriptionGetDimensions(f.formatDescription).useContents { width to height }

    /** On [queue]: this lens's flash, brightness, zoom and shape, told on the main thread. Quick. */
    private fun reportLens(d: AVCaptureDevice) {
        val flashHere = if (lens == Lens.FRONT) true else d.hasFlash
        val minBias = d.minExposureTargetBias
        val maxBias = d.maxExposureTargetBias
        val low = max(-EXPOSURE_STEPS, ceil(minBias * STEPS_PER_EV).toInt())
        val high = min(EXPOSURE_STEPS, floor(maxBias * STEPS_PER_EV).toInt())
        val zoomLow = (d.minAvailableVideoZoomFactor / wideFactor).toFloat()
        val zoomHigh = (min(d.maxAvailableVideoZoomFactor, wideFactor * MAX_ZOOM) / wideFactor).toFloat()
        val (short, long) = previewDimensions(d)
        onMain {
            if (released) return@onMain
            events.onFlashAvailable(flashHere)
            events.onExposureRange(low, high, 1f / STEPS_PER_EV)
            events.onZoomRange(zoomLow, max(zoomLow, zoomHigh))
            events.onPhotoAbilities(zeroShutterLag = false)
            events.onMakerModes(emptySet())
            uprightSize = short to long
            tellPreviewSize()
        }
    }

    /** On [queue]: what Video can do on this lens, told on the main thread. */
    private fun reportVideo(d: AVCaptureDevice) {
        val formats = d.formats.filterIsInstance<AVCaptureDeviceFormat>()
        val qualities = VideoQuality.entries.filter { q -> presetFor(q)?.let { session.canSetSessionPreset(it) } == true }.toSet()
        val can60 = formats.any { f ->
            max(dimensions(f).first, dimensions(f).second) == longSideOf(videoOptions.quality) &&
                f.videoSupportedFrameRateRanges.filterIsInstance<AVFrameRateRange>().any { it.maxFrameRate >= 59.9 }
        }
        val stabilise = d.activeFormat.isVideoStabilizationModeSupported(AVCaptureVideoStabilizationModeStandard)
        onMain {
            if (released) return@onMain
            events.onVideoAbilities(VideoAbilities(fps60 = can60, stabilisation = stabilise, snapshot = true, qualities = qualities))
        }
    }

    /** The preview's size as it is on screen now: lying down when the phone is held sideways. Main thread. */
    private fun tellPreviewSize() {
        val (short, long) = uprightSize ?: return
        val size = if (previewTurn.value % 180 == 0) long to short else short to long
        if (released || size == toldSize) return
        toldSize = size
        events.onPreviewSize(size.first, size.second)
    }

    /** The preview's size as it appears, standing upright: the format's own, turned, and cut to 16:9 for such photos. */
    private fun previewDimensions(d: AVCaptureDevice): Pair<Int, Int> {
        val (w, h) = dimensions(d.activeFormat)
        val long = max(w, h)
        var short = min(w, h)
        if (mode == CaptureMode.PHOTO && ratio == PhotoRatio.SIXTEEN_NINE) short = (long * 9.0 / 16.0).roundToInt()
        return short to long
    }

    /**
     * One change to the session is made. After the last, the curtain waits for the preview to run (P22.11); after a mode
     * change also for the light to settle, since its first pictures are dark. It goes after [CURTAIN_MOST_MS] at the
     * latest. Main thread.
     */
    private fun changed(first: Boolean) {
        changes--
        val from = NSProcessInfo.processInfo.systemUptime
        fun look() {
            if (released || covered || changes > 0) return
            val waited = (NSProcessInfo.processInfo.systemUptime - from) * 1000
            // Build 22 (Owner's recording: the first picture popped in dark, then brightened): the first lift waits a
            // little for the light too, and fades more slowly, so the picture comes up already near its brightness.
            val settled = device?.adjustingExposure != true
            val light = if (first) settled || waited >= FIRST_LIGHT_MS else waited >= CURTAIN_LEAST_MS && settled
            val runs = preview.previewLayer.previewing && light
            if (!runs && waited < CURTAIN_MOST_MS) return after(CURTAIN_POLL_MS) { look() }
            preview.lift(if (first) FIRST_CURTAIN_S else CURTAIN_S)
            if (!firstFrameSeen) {
                firstFrameSeen = true
                events.onFirstFrame()
            }
        }
        look()
    }

    /** The preview turned to how the phone is held, and the frames told the same turn. Main thread. */
    private fun turnPreview() {
        val angle = rotation?.videoRotationAngleForHorizonLevelPreview ?: 90.0
        preview.previewLayer.connection?.let { c -> if (c.isVideoRotationAngleSupported(angle)) c.videoRotationAngle = angle }
        previewTurn.value = ((angle.roundToInt() % 360) + 360) % 360
        tellPreviewSize()
    }

    private fun photoConnection(): AVCaptureConnection? = AVMediaTypeVideo?.let { photoOutput.connectionWithMediaType(it) }
    private fun movieConnection(): AVCaptureConnection? = AVMediaTypeVideo?.let { movieOutput.connectionWithMediaType(it) }

    // ---- photos ----------------------------------------------------------------------------------

    override fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) = shoot(null, onJpeg, onFailed)

    override fun takeScanPhoto(onStarted: () -> Unit, onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) = shoot(onStarted, onJpeg, onFailed)

    private fun shoot(onStarted: (() -> Unit)?, onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) {
        if (released || !opened) return onFailed()
        val screenFlash = lens == Lens.FRONT && flash == FlashMode.ON && mode == CaptureMode.PHOTO
        if (screenFlash) {
            // The front camera's flash is the screen, white at full brightness, for a moment before and during the shot.
            events.onScreenFlash(true)
            after(SCREEN_FLASH_MS) { capture(onStarted, onJpeg, onFailed, screenFlash = true) }
        } else {
            capture(onStarted, onJpeg, onFailed, screenFlash = false)
        }
    }

    /**
     * Build 15 (Owner: the first shots often failed, and the camera could stop answering): the photo is asked for on
     * the session's queue, after any change of mode or format queued before it, never in the middle of one. What the
     * main thread owns (the choices, the turn, the delegates in flight) is read or changed there first. Every photo
     * ends once, with its picture or as a failure, even when Apple ends it with an error and no picture, or never
     * answers ([PHOTO_TIMEOUT_MS]): the shared model's shutter then never waits for ever.
     */
    private fun capture(onStarted: (() -> Unit)?, onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit, screenFlash: Boolean) {
        if (released) {
            if (screenFlash) events.onScreenFlash(false)
            return onFailed()
        }
        val angle = rotation?.videoRotationAngleForHorizonLevelCapture ?: 90.0
        val wantedFlash = when {
            lens == Lens.FRONT || mode == CaptureMode.VIDEO -> AVCaptureFlashModeOff
            flash == FlashMode.ON -> AVCaptureFlashModeOn
            flash == FlashMode.AUTO -> AVCaptureFlashModeAuto
            else -> AVCaptureFlashModeOff
        }
        val wantedPriority = priority()
        val photoMode = mode == CaptureMode.PHOTO
        val cut = photoMode && ratio == PhotoRatio.SIXTEEN_NINE
        val quality = photoOptions.jpegQuality
        val delegate = PhotoDelegate(
            onStarted = { onStarted?.invoke() },
            onDone = { jpeg ->
                if (screenFlash) events.onScreenFlash(false)
                if (jpeg == null) {
                    onFailed()
                } else if (cut) {
                    // Off the main thread: decoding and encoding a 12 MP photo takes a moment.
                    dispatch_async(queue) {
                        val sixteenNine = try {
                            IosPhotoCut.sixteenNine(jpeg, quality)
                        } finally {
                            VaultCrypto.wipe(jpeg)
                        }
                        onMain { if (sixteenNine == null) onFailed() else onJpeg(sixteenNine) }
                    }
                } else {
                    onJpeg(jpeg)
                }
            },
        )
        inFlight += delegate
        after(PHOTO_TIMEOUT_MS) { delegate.finish(null) }
        dispatch_async(queue) {
            // Without a live connection (the camera is changing its mode, or another app took it) Apple's call is an
            // exception, which Kotlin cannot catch: it is a failed photo instead.
            if (released || photoConnection()?.let { it.active && it.enabled } != true) {
                onMain { delegate.finish(null) }
                return@dispatch_async
            }
            photoConnection()?.let { c -> if (c.isVideoRotationAngleSupported(angle)) c.videoRotationAngle = angle }
            val settings = AVCapturePhotoSettings.photoSettingsWithFormat(mapOf<Any?, Any?>(AVVideoCodecKey to AVVideoCodecTypeJPEG))
            val modes = photoOutput.supportedFlashModes.mapNotNull { (it as? NSNumber)?.longValue }
            if (wantedFlash in modes) settings.flashMode = wantedFlash
            // More than the output was bound for is an exception, which Kotlin cannot catch.
            settings.photoQualityPrioritization = min(wantedPriority, photoOutput.maxPhotoQualityPrioritization)
            @Suppress("DEPRECATION")
            settings.highResolutionPhotoEnabled = photoOutput.highResolutionCaptureEnabled && photoMode
            soundSuppressed = photoOutput.shutterSoundSuppressionSupported
            if (soundSuppressed) settings.shutterSoundSuppressionEnabled = true
            try {
                photoOutput.capturePhotoWithSettings(settings, delegate)
            } catch (_: Throwable) {
                onMain { delegate.finish(null) }
            }
        }
    }

    private fun priority() = when (photoOptions.shutter) {
        ShutterMode.FAST -> AVCapturePhotoQualityPrioritizationBalanced
        ShutterMode.ZERO_LAG -> AVCapturePhotoQualityPrioritizationSpeed
        ShutterMode.FOCUSED -> AVCapturePhotoQualityPrioritizationQuality
    }

    /** Photo delegates in flight: the output does not keep them, so they are kept here until their photo arrives. Main thread. */
    private val inFlight = mutableSetOf<PhotoDelegate>()

    private inner class PhotoDelegate(
        private val onStarted: () -> Unit,
        private val onDone: (ByteArray?) -> Unit,
    ) : NSObject(), AVCapturePhotoCaptureDelegateProtocol {
        private var started = false
        private var finished = false

        override fun captureOutput(output: AVCapturePhotoOutput, willCapturePhotoForResolvedSettings: AVCaptureResolvedPhotoSettings) {
            onMain {
                if (!started && !finished) {
                    started = true
                    onStarted()
                }
            }
        }

        override fun captureOutput(output: AVCapturePhotoOutput, didFinishProcessingPhoto: AVCapturePhoto, error: NSError?) {
            // The JPEG is copied into the Kotlin heap once, here, and the photo's own copy is let go with it.
            val data = if (error == null) didFinishProcessingPhoto.fileDataRepresentation() else null
            val jpeg = data?.let { d -> d.bytes?.let { IosImages.copyOut(it, d.length.toInt()) } }
            onMain { finish(jpeg) }
        }

        /** Apple's last word on a photo: comes after its picture, or alone when the photo failed. */
        override fun captureOutput(output: AVCapturePhotoOutput, didFinishCaptureForResolvedSettings: AVCaptureResolvedPhotoSettings, error: NSError?) {
            onMain { finish(null) }
        }

        /** Main thread. Once per photo: a second end (Apple's last word, the timeout) does nothing. */
        fun finish(jpeg: ByteArray?) {
            if (finished) {
                jpeg?.let { VaultCrypto.wipe(it) }
                return
            }
            finished = true
            inFlight -= this
            if (!started) {
                started = true
                onStarted()
            }
            if (released && jpeg != null) {
                VaultCrypto.wipe(jpeg)
                onDone(null)
            } else {
                onDone(jpeg)
            }
        }
    }

    // ---- focus, exposure, zoom, flash, torch -------------------------------------------------

    override fun setFlash(mode: FlashMode) {
        flash = mode
    }

    override fun focusAt(x: Float, y: Float) = focus(x, y, hold = focusTimeout == FocusTimeout.OFF)

    override fun lockFocusAt(x: Float, y: Float) = focus(x, y, hold = true)

    /**
     * Focus and meter at a point of the preview (0..1), then back to the camera's own after the timeout unless held.
     * [asked] runs on the main thread once the camera has been told, which can be a while after this returns.
     */
    private fun focus(x: Float, y: Float, hold: Boolean, asked: () -> Unit = {}) {
        val d = device ?: return
        if (released) return
        val point = preview.previewLayer.captureDevicePointOfInterestForPoint(layerPoint(x, y))
        val gen = ++focusGen
        val px = point.useContents { this.x }
        val py = point.useContents { this.y }
        dispatch_async(queue) {
            if (!d.lockForConfiguration(null)) return@dispatch_async onMain(asked)
            try {
                if (d.focusPointOfInterestSupported && d.isFocusModeSupported(AVCaptureFocusModeAutoFocus)) {
                    d.focusPointOfInterest = CGPointMake(px, py)
                    d.focusMode = AVCaptureFocusModeAutoFocus
                }
                if (d.exposurePointOfInterestSupported && d.isExposureModeSupported(AVCaptureExposureModeAutoExpose)) {
                    d.exposurePointOfInterest = CGPointMake(px, py)
                    d.exposureMode = AVCaptureExposureModeAutoExpose
                }
            } finally {
                d.unlockForConfiguration()
            }
            onMain(asked)
        }
        if (!hold && focusTimeout != FocusTimeout.OFF) {
            after(focusTimeout.seconds * 1000L) { if (gen == focusGen) backToAuto() }
        }
    }

    /** The camera's own focus and exposure again, on the middle of the picture. */
    private fun backToAuto() {
        val d = device ?: return
        if (released) return
        dispatch_async(queue) {
            if (!d.lockForConfiguration(null)) return@dispatch_async
            try {
                if (d.focusPointOfInterestSupported) d.focusPointOfInterest = CGPointMake(0.5, 0.5)
                if (d.isFocusModeSupported(AVCaptureFocusModeContinuousAutoFocus)) d.focusMode = AVCaptureFocusModeContinuousAutoFocus
                if (d.exposurePointOfInterestSupported) d.exposurePointOfInterest = CGPointMake(0.5, 0.5)
                if (d.isExposureModeSupported(AVCaptureExposureModeContinuousAutoExposure)) d.exposureMode = AVCaptureExposureModeContinuousAutoExposure
            } finally {
                d.unlockForConfiguration()
            }
        }
    }

    /**
     * P34.3, Doc scan, for every shot, by hand or by Auto: focus and meter on the page, then [then] once the lens and the
     * light have settled or after [FOCUS_WAIT_MS], whichever is first, and once only (Sealed Scan's order).
     *
     * P33.23 (Owner, build 19: "focus first, then take the picture"): the wait is counted from when the camera was told,
     * not from the press, and the lens must have been seen to move, or have had [FOCUS_START_MS] to start. The camera
     * goes back to focusing by itself [FOCUS_BACK_MS] later, as Android's does.
     */
    override fun focusForShot(x: Float, y: Float, then: () -> Unit) {
        val d = device
        if (released || d == null) return then()
        var done = false
        val go = {
            if (!done) {
                done = true
                then()
            }
        }
        focus(x, y, hold = true) {
            val told = NSProcessInfo.processInfo.systemUptime
            var moved = false
            fun poll() {
                if (done) return
                val waited = (NSProcessInfo.processInfo.systemUptime - told) * 1000
                val moving = d.adjustingFocus || d.adjustingExposure
                if (moving) moved = true
                if (released || (!moving && (moved || waited >= FOCUS_START_MS))) go() else after(FOCUS_POLL_MS) { poll() }
            }
            poll()
        }
        after(FOCUS_WAIT_MS) { go() }
        val gen = focusGen
        after(FOCUS_BACK_MS) { if (gen == focusGen) backToAuto() }
    }

    override fun setZoom(ratio: Float) {
        zoomRatio = ratio
        applyZoom(ratio)
    }

    private fun applyZoom(ratio: Float) {
        val d = device ?: return
        dispatch_async(queue) { if (!released) zoomNow(d, ratio) }
    }

    /** On [queue]. */
    private fun zoomNow(d: AVCaptureDevice, ratio: Float) {
        val factor = (ratio * wideFactor).coerceIn(d.minAvailableVideoZoomFactor, min(d.maxAvailableVideoZoomFactor, wideFactor * MAX_ZOOM))
        if (abs(d.videoZoomFactor - factor) < 0.001 || !d.lockForConfiguration(null)) return
        try {
            d.videoZoomFactor = factor
        } finally {
            d.unlockForConfiguration()
        }
    }

    override fun setExposure(index: Int) {
        val d = device ?: return
        dispatch_async(queue) {
            if (released || !d.lockForConfiguration(null)) return@dispatch_async
            try {
                val bias = (index / STEPS_PER_EV).coerceIn(d.minExposureTargetBias, d.maxExposureTargetBias)
                d.setExposureTargetBias(bias, null)
            } finally {
                d.unlockForConfiguration()
            }
        }
    }

    override fun setTorch(on: Boolean) {
        torchOn = on
        applyTorch(on)
    }

    private fun applyTorch(on: Boolean) {
        val d = device ?: return
        dispatch_async(queue) {
            if (released || !d.hasTorch || !d.lockForConfiguration(null)) return@dispatch_async
            try {
                val wanted = if (on) AVCaptureTorchModeOn else AVCaptureTorchModeOff
                if (d.isTorchModeSupported(wanted)) d.torchMode = wanted
            } finally {
                d.unlockForConfiguration()
            }
        }
    }

    override fun setFocusTimeout(timeout: FocusTimeout) {
        focusTimeout = timeout
    }

    // ---- modes and choices -----------------------------------------------------------------------

    override fun setMode(mode: CaptureMode) {
        if (this.mode == mode) return
        this.mode = mode
        rebind()
    }

    /**
     * The microphone joins the session at a bind, and Video was bound before the owner answered: the first recording had no
     * sound, and nothing said so. Bound again now. Not under a recording, which a change to the session would end.
     */
    override fun microphoneAllowed() {
        if (mode == CaptureMode.VIDEO && recordingEvents == null) rebind()
    }

    override fun setRatio(ratio: PhotoRatio) {
        if (this.ratio == ratio) return
        this.ratio = ratio
        // Stills are always 4:3 here (16:9 is cut from them); only the preview's shape changes.
        device?.let { d -> dispatch_async(queue) { reportLens(d) } }
    }

    override fun setVideoOptions(options: VideoOptions) {
        if (videoOptions == options) return
        videoOptions = options
        if (mode == CaptureMode.VIDEO && recordingEvents == null) rebind()
    }

    override fun setPhotoOptions(options: PhotoOptions) {
        if (photoOptions == options) return
        // The JPEG's quality and the mirroring are for the photo alone; the picture need not stop for them.
        val binds = options.shutter != photoOptions.shutter || options.highest(lens) != photoOptions.highest(lens)
        photoOptions = options
        if (binds && mode == CaptureMode.PHOTO) rebind()
    }

    override fun setMakerMode(mode: MakerMode?) {
        // iPhone has no maker modes: Apple's own processing applies to every photo. The shared model offers none.
        if (mode != null) events.onMakerModeFailed()
    }

    private fun rebind() {
        if (released) return
        changes++
        preview.hold()
        dispatch_async(queue) { configure() }
    }

    /** The scanner's pages came over the camera or went: the sensor and the picture rest meanwhile (heat, build 19). */
    override fun setCovered(covered: Boolean) {
        if (released || this.covered == covered) return
        this.covered = covered
        if (covered) {
            dispatch_async(queue) { if (this.covered && !released) session.stopRunning() }
            return
        }
        changes++
        preview.hold()
        dispatch_async(queue) {
            if (!this.covered && !released) {
                if (!session.running) session.startRunning()
                if (torchOn) applyTorch(true)
            }
            onMain { changed(first = false) }
        }
    }

    // ---- Doc scan frames -------------------------------------------------------------------------

    override fun setFrameListener(listener: ((ScanFrame) -> Unit)?) {
        if (released) return
        frameListener = listener
        // In Video there is no stream; the change back to Photo starts it if it is wanted.
        dispatch_async(queue) { if (!released) runFrames() }
        if (listener == null) wipeFrames()
    }

    /** Zeroes the frame buffer on the frame queue, after any frame being read there. */
    private fun wipeFrames() {
        dispatch_async(frameQueue) {
            frameArgb.fill(0)
            frameArgb = IntArray(0)
        }
    }

    private inner class FrameDelegate : NSObject(), AVCaptureVideoDataOutputSampleBufferDelegateProtocol {
        override fun captureOutput(output: AVCaptureOutput, didOutputSampleBuffer: CMSampleBufferRef?, fromConnection: AVCaptureConnection) {
            val listener = frameListener ?: return
            val sample = didOutputSampleBuffer ?: return
            val now = (NSProcessInfo.processInfo.systemUptime * 1000).toLong()
            if (now < nextFrameAt) return
            nextFrameAt = now + frameGap()
            val buffer = CMSampleBufferGetImageBuffer(sample) ?: return
            if (CVPixelBufferLockBaseAddress(buffer, kCVPixelBufferLock_ReadOnly) != 0) return
            try {
                val base = CVPixelBufferGetBaseAddress(buffer)?.reinterpret<ByteVar>() ?: return
                val width = CVPixelBufferGetWidth(buffer).toInt()
                val height = CVPixelBufferGetHeight(buffer).toInt()
                val rowBytes = CVPixelBufferGetBytesPerRow(buffer).toInt()
                // About 640 on the long side, by taking every step-th pixel: the finder shrinks it further itself.
                val step = max(1, max(width, height) / FRAME_LONG_SIDE)
                val w = width / step
                val h = height / step
                if (w < 16 || h < 16) return
                if (frameArgb.size != w * h) {
                    frameArgb.fill(0)
                    frameArgb = IntArray(w * h)
                }
                val px = frameArgb
                for (y in 0 until h) {
                    val row = (base + (y * step * rowBytes))!!.reinterpret<IntVar>()
                    val d = y * w
                    for (x in 0 until w) {
                        // BGRA bytes read as a little-endian int are 0xAARRGGBB; alpha forced opaque.
                        px[d + x] = row[x * step] or (0xFF shl 24)
                    }
                }
                val frame = ScanFrame(px, w, h, previewTurn.value, lens == Lens.FRONT, now)
                runCatching { listener(frame) }
                // Never busy more than a third of the time, however slow a look is.
                val done = (NSProcessInfo.processInfo.systemUptime * 1000).toLong()
                nextFrameAt = max(nextFrameAt, done + 2 * (done - now))
            } catch (_: Throwable) {
                // A bad frame is skipped; the next one comes a moment later.
            } finally {
                CVPixelBufferUnlockBaseAddress(buffer, kCVPixelBufferLock_ReadOnly)
            }
        }
    }

    /** The time between two looks for a page: longer as the phone warms up (Owner, build 19). */
    private fun frameGap(): Long = when (NSProcessInfo.processInfo.thermalState) {
        NSProcessInfoThermalState.NSProcessInfoThermalStateNominal -> FRAME_GAP_MS
        NSProcessInfoThermalState.NSProcessInfoThermalStateFair -> FRAME_GAP_WARM_MS
        else -> FRAME_GAP_HOT_MS
    }

    // ---- recording -------------------------------------------------------------------------------

    override fun startRecording(withAudio: Boolean, events: RecordingEvents): Boolean {
        if (released || !opened || mode != CaptureMode.VIDEO || recordingEvents != null || movieOutput.recording) return false
        // As in [capture]: recording into a session that is still changing is an exception, not a failure.
        if (movieConnection()?.let { it.active && it.enabled } != true) return false
        val space = files.usableSpace()
        val limit = (space - STORAGE_MARGIN) / 2
        if (limit < MIN_RECORDING_BYTES) return false
        runCatching { files.createDirectories(VaultPaths.REC) }
        val path = "${VaultPaths.REC}/${ObjectId.random().toHex()}.mov"
        val url = NSURL.fileURLWithPath(files.absolutePath(path))
        recordingFiles?.opening(path)
        recordingEvents = events
        recordingPath = path
        movieOutput.maxRecordedFileSize = limit
        AVMediaTypeAudio?.let { audio -> movieOutput.connectionWithMediaType(audio)?.enabled = withAudio }
        val angle = rotation?.videoRotationAngleForHorizonLevelCapture ?: 90.0
        movieConnection()?.let { c -> if (c.isVideoRotationAngleSupported(angle)) c.videoRotationAngle = angle }
        return try {
            movieOutput.startRecordingToOutputFileURL(url, recordingDelegate)
            true
        } catch (_: Throwable) {
            recordingEvents = null
            recordingPath = null
            runCatching { files.delete(path) }
            recordingFiles?.dropped(path)
            false
        }
    }

    override fun stopRecording() {
        if (movieOutput.recording) movieOutput.stopRecording()
    }

    override fun pauseRecording() {
        if (movieOutput.recording) movieOutput.pauseRecording()
    }

    override fun resumeRecording() {
        if (movieOutput.recording) movieOutput.resumeRecording()
    }

    override fun setRecordingMuted(muted: Boolean) {
        AVMediaTypeAudio?.let { audio -> movieOutput.connectionWithMediaType(audio)?.enabled = !muted }
    }

    /** The recorded time, about four times a second, while recording. */
    private fun tickDuration(gen: Int) {
        after(DURATION_TICK_MS) {
            val ev = recordingEvents ?: return@after
            if (gen != durationGen) return@after
            val seconds = CMTimeGetSeconds(movieOutput.recordedDuration)
            if (seconds.isFinite() && seconds >= 0) ev.onDuration((seconds * 1000).toLong())
            tickDuration(gen)
        }
    }

    private inner class RecordingDelegate : NSObject(), AVCaptureFileOutputRecordingDelegateProtocol {
        override fun captureOutput(output: AVCaptureFileOutput, didStartRecordingToOutputFileAtURL: NSURL, fromConnections: List<*>) {
            onMain {
                val ev = recordingEvents ?: return@onMain
                ev.onStarted()
                tickDuration(++durationGen)
            }
        }

        override fun captureOutput(output: AVCaptureFileOutput, didFinishRecordingToOutputFileAtURL: NSURL, fromConnections: List<*>, error: NSError?) {
            // A recording that ended with an error may still be whole: Apple says so in the error's details.
            val finished = error == null ||
                (error.userInfo[AVErrorRecordingSuccessfullyFinishedKey] as? NSNumber)?.boolValue == true
            val full = error?.code == AVErrorMaximumFileSizeReached
            onMain {
                val ev = recordingEvents
                val path = recordingPath
                recordingEvents = null
                recordingPath = null
                durationGen++
                if (ev == null || path == null) return@onMain
                if (error != null) ev.onStoppedEarly(if (full) RecordingStop.STORAGE_FULL else RecordingStop.CAMERA_LOST)
                val usable = finished && runCatching { files.size(path) }.getOrDefault(0L) > 0
                if (usable) {
                    ev.onFinished(path)
                } else {
                    runCatching { files.delete(path) }
                    recordingFiles?.dropped(path)
                    ev.onFinished(null)
                }
            }
        }
    }

    // ---- release ---------------------------------------------------------------------------------

    override fun release() {
        if (released) return
        released = true
        frameListener = null
        preview.onLayout = null
        // A recording in progress stops; its finish still arrives and is sealed (rule 5).
        if (movieOutput.recording) movieOutput.stopRecording()
        wipeFrames()
        val d = device
        dispatch_async(queue) {
            runCatching {
                if (d != null && d.hasTorch && d.lockForConfiguration(null)) {
                    try {
                        if (d.isTorchModeSupported(AVCaptureTorchModeOff)) d.torchMode = AVCaptureTorchModeOff
                    } finally {
                        d.unlockForConfiguration()
                    }
                }
            }
            frameOutput?.setSampleBufferDelegate(null, null)
            // Stopping waits for a recording's file to be finished first; its delegate is called after.
            session.stopRunning()
        }
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private fun layerPoint(x: Float, y: Float): CValue<platform.CoreGraphics.CGPoint> =
        preview.bounds.useContents { CGPointMake(size.width * x, size.height * y) }

    private fun onMain(block: () -> Unit) = dispatch_async(dispatch_get_main_queue(), block)

    private fun after(ms: Long, block: () -> Unit) =
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, ms * NSEC_PER_MSEC.toLong()), dispatch_get_main_queue(), block)

    companion object {
        /** iOS let this phone switch Apple's shutter sound off, so the camera's own choice decides (main thread). */
        @kotlin.concurrent.Volatile
        var soundSuppressed = false
            private set

        /** Whether this phone has a camera on that side. */
        fun hasLens(lens: Lens): Boolean {
            val video = AVMediaTypeVideo ?: return false
            val position = if (lens == Lens.FRONT) AVCaptureDevicePositionFront else AVCaptureDevicePositionBack
            val wide = AVCaptureDeviceTypeBuiltInWideAngleCamera ?: return false
            return AVCaptureDevice.defaultDeviceWithDeviceType(wide, video, position) != null
        }

        private const val FRAME_GAP_MS = 120L
        private const val FRAME_GAP_WARM_MS = 200L
        private const val FRAME_GAP_HOT_MS = 350L
        private const val FRAME_LONG_SIDE = 640
        private const val CURTAIN_POLL_MS = 30L
        private const val CURTAIN_LEAST_MS = 200.0
        /** The longest the first picture waits for the light to settle, counted from the session opening. */
        private const val FIRST_LIGHT_MS = 350.0
        private const val CURTAIN_MOST_MS = 1_200.0
        private const val TURN_MS = 350L
        private const val SCREEN_FLASH_MS = 450L
        private const val FOCUS_POLL_MS = 30L
        private const val FOCUS_START_MS = 300.0
        private const val FOCUS_WAIT_MS = 2_000L
        private const val FOCUS_BACK_MS = 4_000L
        private const val DURATION_TICK_MS = 250L
        /** A photo Apple never answers is a failed one after this long (build 15). */
        private const val PHOTO_TIMEOUT_MS = 10_000L
        /** Exposure compensation in thirds of a stop, at most two stops each way, as Apple's own camera offers. */
        private const val STEPS_PER_EV = 3f
        private const val EXPOSURE_STEPS = 6
        /** Zoom up to ten times the wide lens. */
        private const val MAX_ZOOM = 10.0
        /** Left free for the vault's encrypted copy and the system, as on Android. */
        private const val STORAGE_MARGIN = 200L shl 20
        private const val MIN_RECORDING_BYTES = 50L shl 20
    }
}
