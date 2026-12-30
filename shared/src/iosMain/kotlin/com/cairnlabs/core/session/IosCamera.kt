package com.cairnlabs.core.session

import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.camera.CameraHandoff
import com.cairnlabs.core.camera.CameraStatus
import com.cairnlabs.core.camera.CaptureMode
import com.cairnlabs.core.camera.FlashMode
import com.cairnlabs.core.camera.FocusTimeout
import com.cairnlabs.core.camera.GridKind
import com.cairnlabs.core.camera.IosCameraEngine
import com.cairnlabs.core.camera.Lens
import com.cairnlabs.core.camera.PhotoRatio
import com.cairnlabs.core.camera.SelfTimer
import com.cairnlabs.core.camera.VideoQuality
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.ui.FirstShotText
import com.cairnlabs.core.ui.cameraStatus
import com.cairnlabs.core.ui.duration
import com.cairnlabs.core.ui.exposureFraction
import com.cairnlabs.core.ui.exposureFromDrag
import com.cairnlabs.core.ui.exposureLabel
import com.cairnlabs.core.ui.gridStops
import com.cairnlabs.core.ui.message
import com.cairnlabs.core.ui.modeTabs
import com.cairnlabs.core.ui.stepMode
import com.cairnlabs.core.ui.zoomLabel
import platform.UIKit.UIImage
import platform.UIKit.UIView

/*
 * P33.11: what the SwiftUI camera (`iosApp/Cairn/Camera`) needs from Kotlin, as `IosPhotosTab` is for the Photos tab:
 * plain values and plain calls over the shared `CameraModel`, with Android's own words. The shared camera layer
 * (`VaultApp`) makes the models and decides how the camera ends; Swift only draws and passes on touches. Main thread.
 */
class IosCamera internal constructor(
    host: IosAppHost,
    private val handoff: CameraHandoff,
    vault: UnlockedVaultV2,
) {
    private val model = handoff.camera

    /** The corner's picture comes from a grid model of its own: SwiftUI pictures, leased while shown. */
    private var gallery: com.cairnlabs.core.gallery.GalleryModel<UIImage>? = host.newSwiftGallery(vault)
    private val pictures = LentPictures(gallery)

    /** The scanner of this camera (Doc scan), and its pages. */
    val scan = IosScan(handoff, vault, pictures)
    private var closed = false

    /** A lock lets go of the vault's photos and of what is drawn on a scan inside it; the page goes later. */
    private val unlisten: () -> Unit = host.addLockListener {
        close()
        gallery?.locked()
        gallery = null
    }

    init {
        gallery?.start()
    }

    /** Reads everything the camera draws that does not change many times a second, for its watch. */
    fun watched(): Any? {
        model.status
        model.lens
        model.previewWidth
        model.previewHeight
        model.engine
        model.flash
        model.flashAvailable
        model.taking
        model.saving
        model.lastSaved
        model.failed
        model.shotsFailed
        model.shots
        model.mode
        model.scanning
        model.recording
        model.withoutSound
        model.torch
        model.videoSaving
        model.zoom
        model.zoomMin
        model.zoomMax
        model.exposure
        model.exposureMin
        model.exposureMax
        model.focusLocked
        model.grid
        model.timer
        model.ratio
        model.videoOptions
        model.videoAbilities
        model.sound
        model.photoOptions
        model.focusTimeout
        model.selfLight
        model.cameraSounds
        model.level
        model.autoScan
        model.countdown
        model.paused
        model.muted
        model.recordingWithSound
        model.recordingNotice
        model.screenFlash
        handoff.discardAsked
        handoff.corner
        scan.watchedInCamera()
        return null
    }

    /** What changes many times a second: the level and the recording's time. Watched by the small views that show it. */
    fun watchedLive(): Any? {
        model.levelShown
        model.levelRoll
        model.levelDegrees
        model.recordedMs
        return null
    }

    // ---- The preview ------------------------------------------------------------------------

    /** Opens the camera (and asks for it the first time). SwiftUI calls it once, as the screen appears. */
    fun start() = model.start()

    /** The live preview of the lens in use; a new view after a switch, null while none is open. */
    val preview: UIView? get() = (model.engine as? IosCameraEngine)?.preview

    val previewing: Boolean get() = model.status == CameraStatus.PREVIEWING

    /** The first picture is there: until then the preview's place is black. */
    val opening: Boolean get() = model.status == CameraStatus.OPENING

    /** The scanner's pages lie over the camera, or no longer do: it rests meanwhile (P33.23). */
    fun cover(on: Boolean) = model.cover(on)

    /** How much of the picture's shorter side a photo keeps: all of it, or in 16:9 three quarters, cut from the middle. */
    val kept: Double get() = if (!video && !scanning && model.ratio == PhotoRatio.SIXTEEN_NINE) 0.75 else 1.0

    /** Why there is no picture, or null. */
    val notice: String? get() = message(model)?.first

    /** [notice] offers Try Again. */
    val noticeActions: Boolean get() = message(model)?.second == true

    /** [notice] offers Settings: the camera is not allowed. */
    val denied: Boolean get() = model.status == CameraStatus.DENIED

    fun retry() = model.retry()

    fun openSettings() = model.openSettings()

    // ---- The one line, and the first camera -----------------------------------------------------

    /** What the camera has to say over the picture, or null. [proof]: the first shot's line is up. */
    fun statusLine(proof: Boolean): String? =
        cameraStatus(model, justSaved = false, scanFull = handoff.scan.isFull, proof = proof, scanNote = handoff.scan.pickNote)

    val focusLocked: Boolean get() = model.focusLocked

    /** P31.9: the first camera after setup says what to do. */
    val firstCamera: Boolean get() = handoff.firstCamera && previewing && !model.scanning && !model.recording

    /** P24.5: the first capture after setup says once where it went. Swift then calls [proofShown]. */
    val firstShotProof: Boolean get() = handoff.firstShotProof

    fun proofShown() = handoff.firstShotProofShown()

    val proofMs: Int get() = FirstShotText.SHOWN_MS.toInt()

    // ---- Modes ---------------------------------------------------------------------------------

    val modeLabels: List<String> get() = modeTabs(model).map { it.label }

    val modeIndex: Int get() = modeTabs(model).indexOfFirst { it.selected }.coerceAtLeast(0)

    fun chooseMode(index: Int) {
        if (!model.taking) modeTabs(model).getOrNull(index)?.takeIf { !it.selected }?.choose?.invoke()
    }

    /** A swipe across the preview: the next mode to the right for +1, to the left for -1. */
    fun stepModeBy(step: Int) {
        if (!model.recording && model.countdown == null) stepMode(model, step)
    }

    val video: Boolean get() = model.mode == CaptureMode.VIDEO
    val scanning: Boolean get() = model.scanning

    // ---- The shutter --------------------------------------------------------------------------

    val taking: Boolean get() = model.taking
    val recording: Boolean get() = model.recording
    val paused: Boolean get() = model.paused

    /** A capture bumps it: the preview blinks. */
    val shots: Int get() = model.shots
    val shotsFailed: Int get() = model.shotsFailed

    val shutterEnabled: Boolean
        get() = if (video) model.canRecord || model.recording else model.canShoot || model.countdown != null

    fun shutter() = if (video) model.record() else model.shutter()

    val countdown: Int get() = model.countdown ?: 0

    val timeText: String get() = duration(model.recordedMs.coerceAtLeast(1))

    fun pauseOrResume() = model.pauseOrResume()

    val canSnapshot: Boolean get() = model.canSnapshot
    val snapshotOffered: Boolean get() = model.recording && model.videoAbilities.snapshot

    fun snapshot() = model.snapshot()

    val muteOffered: Boolean get() = model.recording && model.recordingWithSound
    val muted: Boolean get() = model.muted

    fun toggleMute() = model.toggleMute()

    /** The front camera's flash: the whole screen white while the photo is taken. */
    val screenFlash: Boolean get() = model.screenFlash

    /** The self illumination: warm white round the front preview. */
    val selfLighting: Boolean get() = model.selfLighting

    // ---- Lens, flash, zoom -----------------------------------------------------------------------

    val front: Boolean get() = model.lens == Lens.FRONT

    /** The switch has a place: two lenses, not while recording. */
    val switchOffered: Boolean get() = !model.recording && model.canSwitch && (previewing || opening)
    val switchEnabled: Boolean get() = previewing && !model.taking

    fun switchLens() = model.switchLens()

    val flashOffered: Boolean get() = model.flashAvailable && previewing && !model.scanning && !video
    val torchOffered: Boolean get() = previewing && !model.scanning && video && model.torchAvailable
    val scanFlashOffered: Boolean get() = model.flashAvailable && previewing && model.scanning

    /** 0 off, 1 auto, 2 on, 3 the torch. */
    val flashIndex: Int
        get() = when {
            model.torch -> 3
            model.flash == FlashMode.AUTO -> 1
            model.flash == FlashMode.ON -> 2
            else -> 0
        }

    val flashLabel: String
        get() = when {
            video -> if (model.torch) "Torch on" else "Torch off"
            model.scanning -> com.cairnlabs.core.ui.scanFlashWords(model.flash, model.torch)
            model.flash == FlashMode.AUTO -> "Flash auto"
            model.flash == FlashMode.ON -> if (front) "Screen flash on" else "Flash on"
            else -> "Flash off"
        }

    /** The next flash (or the torch, in Video). In Doc scan the words to show for it, else null. */
    fun nextFlash(): String? {
        if (model.scanning) {
            model.cycleScanFlash()
            return com.cairnlabs.core.ui.scanFlashToast(model.flash, model.torch)
        }
        if (video) model.toggleTorch() else model.cycleFlash()
        return null
    }

    private val presets: List<Float> get() = model.zoomPresets

    val zoomOffered: Boolean get() = previewing && presets.size > 1

    /** The zoom buttons' words; the chosen one shows the zoom as it is. */
    val zoomLabels: List<String> get() = presets.mapIndexed { i, z -> zoomLabel(if (i == zoomIndex) model.zoom else z) }
    val zoomIndex: Int get() = presets.indexOfLast { it <= model.zoom + 0.01f }.coerceAtLeast(0)

    fun chooseZoom(index: Int) {
        presets.getOrNull(index)?.let(model::zoomTo)
    }

    fun zoomBy(factor: Double) = model.zoomBy(factor.toFloat())

    // ---- Focus and brightness -----------------------------------------------------------------------

    /** A tap at shares (0 to 1) of the preview. False when there is no picture to focus. */
    fun focusAt(x: Double, y: Double): Boolean {
        model.focusAt(x.toFloat(), y.toFloat())
        return previewing
    }

    fun lockFocusAt(x: Double, y: Double): Boolean {
        model.lockFocusAt(x.toFloat(), y.toFloat())
        return previewing
    }

    val canExpose: Boolean get() = model.canExpose
    val exposure: Int get() = model.exposure

    /** Where the brightness knob is on its line, 0 at the top. */
    val exposureShare: Double get() = exposureFraction(model.exposure, model.exposureMin, model.exposureMax).toDouble()
    val exposureText: String get() = exposureLabel(model.exposure, model.exposureStepEv)

    /** A drag of [dy] points along a line [length] points long, from the brightness it had at [start]. */
    fun dragExposure(start: Int, dy: Double, length: Double) {
        model.setExposureIndex(exposureFromDrag(start, dy.toFloat(), length.toFloat(), model.exposureMin, model.exposureMax))
    }

    /** VoiceOver's swipe up or down on Brightness. */
    fun stepExposure(by: Int) = model.setExposureIndex(model.exposure + by)

    // ---- Over the picture ------------------------------------------------------------------------

    /** The guide lines' places, as shares of the width and of the height. Photo's own: none in Video or Doc scan. */
    val gridLines: List<Double> get() = if (model.grid == GridKind.OFF || video || scanning) emptyList() else gridStops(model.grid).map { it.toDouble() }

    val levelShown: Boolean get() = model.levelShown && model.countdown == null

    /** How far the phone is turned, in degrees; 0 is straight. */
    val levelRoll: Double get() = model.levelRoll.toDouble()
    val levelDegrees: Int get() = model.levelDegrees

    // ---- The settings panel --------------------------------------------------------------------------

    val gridIndex: Int get() = model.grid.ordinal

    fun chooseGrid(index: Int) {
        GridKind.entries.getOrNull(index)?.let(model::selectGrid)
    }

    val timerLabels: List<String> get() = SelfTimer.entries.map { if (it == SelfTimer.OFF) "Off" else "${it.seconds} s" }
    val timerIndex: Int get() = model.timer.ordinal

    fun chooseTimer(index: Int) {
        SelfTimer.entries.getOrNull(index)?.let(model::selectTimer)
    }

    val ratioIndex: Int get() = model.ratio.ordinal

    fun chooseRatio(index: Int) {
        PhotoRatio.entries.getOrNull(index)?.let(model::selectRatio)
    }

    /** The sizes this lens records (all of them until it has said), as [VideoQuality] places. */
    val qualityPlaces: List<Int>
        get() = (model.videoAbilities.qualities.ifEmpty { VideoQuality.entries.toSet() } + model.videoOptions.quality).map { it.ordinal }.sorted()

    fun qualityLabel(place: Int): String = VideoQuality.entries[place].label

    val qualityIndex: Int get() = model.videoOptions.quality.ordinal

    fun chooseQuality(place: Int) {
        VideoQuality.entries.getOrNull(place)?.let(model::selectVideoQuality)
    }

    val fps60Offered: Boolean get() = model.videoAbilities.fps60
    val fps60: Boolean get() = model.videoOptions.fps60

    fun toggleFps60() = model.toggleFps60()

    val steadyOffered: Boolean get() = model.videoAbilities.stabilisation
    val steady: Boolean get() = model.videoOptions.stabilised

    fun toggleSteady() = model.toggleStabilisation()

    val sound: Boolean get() = model.sound

    fun toggleSound() = model.toggleSound()

    val levelOn: Boolean get() = model.level

    fun chooseLevel(on: Boolean) = model.setLevelOn(on)

    val soundsOn: Boolean get() = model.cameraSounds

    fun chooseSounds(on: Boolean) = model.setCameraSoundsOn(on)

    val mirrorPhotos: Boolean get() = model.photoOptions.mirrorFront

    fun chooseMirrorPhotos(on: Boolean) = model.setMirrorFrontPhotos(on)

    val mirrorVideos: Boolean get() = model.videoOptions.mirrorFront

    fun chooseMirrorVideos(on: Boolean) = model.setMirrorFrontVideos(on)

    val selfLight: Boolean get() = model.selfLight

    fun chooseSelfLight(on: Boolean) = model.setSelfLightOn(on)

    val focusTimeoutLabels: List<String> get() = FocusTimeout.entries.map { if (it == FocusTimeout.OFF) "Off" else "${it.seconds} s" }
    val focusTimeoutIndex: Int get() = model.focusTimeout.ordinal

    fun chooseFocusTimeout(index: Int) {
        FocusTimeout.entries.getOrNull(index)?.let(model::selectFocusTimeout)
    }

    // ---- Doc scan's switches in the camera's bar ------------------------------------------------------

    val autoScan: Boolean get() = model.autoScan

    /** Auto scan on or off; the words to show for it. */
    fun toggleAutoScan(): String {
        model.toggleAutoScan()
        return com.cairnlabs.core.ui.autoToast(model.autoScan)
    }

    // ---- The corner, and leaving -------------------------------------------------------------------------

    /** The newest capture of this camera still in the vault, or null: the corner's picture. */
    val cornerKey: String? get() = handoff.corner?.id?.toHex()
    val cornerIsVideo: Boolean get() = handoff.corner?.mediaType == com.cairnlabs.core.format.v2.ItemV2.MEDIA_VIDEO

    fun loadCorner(key: String, onReady: (UIImage?) -> Unit): IosCancel =
        lease(pictures, handoff.corner?.id?.takeIf { it.toHex() == key }, onReady)

    fun openCorner() {
        handoff.corner?.let(handoff::openPhoto)
    }

    /** Close: waits for a photo being taken, and asks first while scanned pages are held ([discardAsked]). */
    fun leave() = handoff.close()

    val discardAsked: Boolean get() = handoff.discardAsked
    val discardTitle: String get() = com.cairnlabs.core.ui.discardScanTitle(handoff.scan.pageCount)
    val discardText: String get() = com.cairnlabs.core.ui.discardScanText(handoff.scan.pageCount)

    fun discard() = handoff.discard()

    fun keep() = handoff.keep()

    /** The camera's screen is gone: the corner's pictures are let go. The camera itself is released by the shared layer. */
    fun close() {
        if (closed) return
        closed = true
        unlisten()
        scan.close()
        pictures.letGo()
        gallery?.dispose()
    }
}
