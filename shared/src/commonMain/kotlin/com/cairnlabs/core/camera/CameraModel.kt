package com.cairnlabs.core.camera

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.limits.ItemAllowance
import com.cairnlabs.core.limits.LimitKind

enum class Lens { BACK, FRONT }

enum class FlashMode { OFF, AUTO, ON }

enum class CaptureMode { PHOTO, VIDEO }

/**
 * Where the camera's Scan mode (P18.6) puts each shot: a page of a scan held in memory, never the vault. The open
 * vault's camera has one; the locked camera (P17.2) has none, so it does not offer Scan.
 */
interface ScanTarget {
    /** Pages held, and being decoded. */
    val pageCount: Int

    /** No room for another page. */
    val isFull: Boolean

    /** Takes the JPEG (and wipes it); [done] runs on the main thread, true if a page was added. */
    fun addJpeg(jpeg: ByteArray, done: (Boolean) -> Unit)

    /**
     * P34.3: Doc scan mode opened (true) or was left, the camera released or the vault locked (false). Opening loads
     * the corner model on the scanner's thread; leaving lets it go and forgets the live outline. Main thread.
     */
    fun docScanOpen(open: Boolean) {}

    /**
     * P34.3: one camera frame, on the engine's analysis thread, while Doc scan mode is open. The page found on it
     * becomes [track] (on the main thread). [frame]'s pixels are the engine's and are not kept.
     */
    fun analyse(frame: ScanFrame) {}

    /** The live outline for the camera's overlay, in the preview's own 0..1 (main thread); null while no page is seen. */
    val track: com.cairnlabs.core.scan.TrackState? get() = null

    /** The page under the camera in the coming photo's own 0..1 (unmirrored), to focus on and to start the page's edges. */
    val liveQuad: com.cairnlabs.core.scan.ScanQuad? get() = null

    /** Auto scan (P34.3, Owner's Q6): a page held still is taken by itself. */
    val autoCapture: Boolean get() = false

    /** The camera's choice for Auto scan, given when the camera opens and when it changes. */
    fun chooseAutoCapture(on: Boolean) {}

    /** What takes the photo when Auto scan fires: the camera's shutter, set while Doc scan mode is open. */
    fun setAutoShot(shot: (() -> Unit)?) {}
}

/** The photo's shape (P8.4): the sensor's own 4:3, or 16:9. */
enum class PhotoRatio { FOUR_THREE, SIXTEEN_NINE }

/** The self-timer (P8.4; 5 and 8 s from GrapheneOS Camera, P8.10). */
enum class SelfTimer(val seconds: Int) { OFF(0), THREE(3), FIVE(5), EIGHT(8), TEN(10) }

/** The preview's guide lines (P8.4; kinds from GrapheneOS Camera, P8.10). */
enum class GridKind { OFF, THIRDS, QUARTERS, GOLDEN }

/**
 * How the shutter takes a photo (P8.10, GrapheneOS Camera's "optimise for"):
 * at once (P8.5), from frames the camera already holds (zero shutter lag,
 * where the lens has it), or after a focus-and-exposure lock.
 */
enum class ShutterMode { FAST, ZERO_LAG, FOCUSED }

/** How long a tap's focus and exposure hold before the camera goes back to its own (P8.10); [OFF] holds until the next tap. */
enum class FocusTimeout(val seconds: Int) { OFF(0), THREE(3), FIVE(5), EIGHT(8), TEN(10) }

/** The video size (P8.12): each is used only where the lens can record it, else the next smaller. */
enum class VideoQuality(val label: String) { SD("480p"), HD("720p"), FHD("1080p"), UHD("4K") }

/**
 * The phone maker's photo modes (P8.11, GrapheneOS Camera's mode strip),
 * through CameraX extensions, shown only where the lens offers them. The S25
 * offers Night, Portrait and Face retouch; the OnePlus none.
 */
enum class MakerMode(val label: String) { AUTO("Auto"), HDR("HDR"), NIGHT("Night"), PORTRAIT("Portrait"), RETOUCH("Retouch") }

/** Why a recording ended before it was stopped (P8.12); it is still saved. */
enum class RecordingStop { STORAGE_FULL, CAMERA_LOST }

/** How photos are taken (P8.10); [highestBack] and [highestFront] apply to their own lens. */
data class PhotoOptions(
    val shutter: ShutterMode = ShutterMode.FAST,
    /** Use sizes the lens cannot stream at full speed (P7.2): larger, on the back camera. */
    val highestBack: Boolean = true,
    /** The same for the front camera: off, its slow size gave darker selfies (P8.9). */
    val highestFront: Boolean = false,
    /** JPEG quality, [MIN_JPEG_QUALITY] to 100. */
    val jpegQuality: Int = DEFAULT_JPEG_QUALITY,
    /** Front-camera photos kept as the preview showed them, mirrored (GrapheneOS Camera's default). */
    val mirrorFront: Boolean = true,
) {
    init {
        require(jpegQuality in MIN_JPEG_QUALITY..100) { "JPEG quality must be $MIN_JPEG_QUALITY to 100" }
    }

    fun highest(lens: Lens): Boolean = if (lens == Lens.BACK) highestBack else highestFront

    companion object {
        const val MIN_JPEG_QUALITY = 50
        const val DEFAULT_JPEG_QUALITY = 95
    }
}

/** How videos are recorded (P8.4); each applies only where [VideoAbilities] says the camera can. */
data class VideoOptions(
    val fps60: Boolean = false,
    val stabilised: Boolean = true,
    /** P8.12. */
    val quality: VideoQuality = VideoQuality.FHD,
    /** Front-camera videos kept as the preview showed them, mirrored (P8.12). */
    val mirrorFront: Boolean = true,
)

/** What this lens can do in video mode, reported once video is bound (P8.4). */
data class VideoAbilities(
    val fps60: Boolean = false,
    val stabilisation: Boolean = false,
    /** A photo can be taken while recording. */
    val snapshot: Boolean = false,
    /** The sizes this lens can record (P8.12); empty until reported. */
    val qualities: Set<VideoQuality> = emptySet(),
)

/**
 * The camera's choices (P8.4; all of GrapheneOS Camera's settings but QR,
 * P8.10), so the camera opens as it was left. Written to `<filesDir>/camera`
 * ([com.cairnlabs.core.settings.CameraSettingsStore], spec §1).
 */
data class CameraChoices(
    val grid: GridKind = GridKind.OFF,
    val timer: SelfTimer = SelfTimer.OFF,
    val ratio: PhotoRatio = PhotoRatio.FOUR_THREE,
    val video: VideoOptions = VideoOptions(),
    /** Record sound when the microphone is allowed. */
    val sound: Boolean = true,
    /** The last flash choice; the front camera's is the screen, off or on. */
    val flash: FlashMode = FlashMode.OFF,
    val photo: PhotoOptions = PhotoOptions(),
    val focusTimeout: FocusTimeout = FocusTimeout.FIVE,
    /** GrapheneOS Camera's "self illumination": a white screen around the front preview, at full brightness. */
    val selfLight: Boolean = false,
    /**
     * The shutter sound and other cues. Off, the shutter still sounds where the law requires it.
     * Off by default (FEEDBACK 2026-11-17); a choice already saved on a phone is kept.
     */
    val cameraSounds: Boolean = false,
    /** The level hint (P8.14). */
    val level: Boolean = false,
    /**
     * Doc scan's Auto scan (P34.3, Owner's Q6, rule 8 approved 2026-12-17): on at first, remembered when turned off
     * (flags bit 10 of the camera bytes means "Auto scan off"). The locked scanner always starts with it on.
     */
    val autoScan: Boolean = true,
)

/**
 * What one save reports back, on the main thread (P17.2): the item now in the open vault, or a capture sealed
 * into the locked inbox, which nothing locked-side can read back. Null means it was lost.
 */
sealed interface CameraSaved {
    class InVault(val item: ItemV2) : CameraSaved

    /** Sealed into the locked inbox (the locked camera); it shows in the vault after the next unlock. */
    data object InInbox : CameraSaved
}

/** What a recording reports, on the main thread (P7.3). */
interface RecordingEvents {
    fun onStarted()

    /** How long it has been recording. */
    fun onDuration(ms: Long)

    /** It is ending on its own, before [onFinished] (P8.12): the phone is full or the camera went away. */
    fun onStoppedEarly(reason: RecordingStop) {}

    /**
     * It ended: [path] is the finished temp file in `rec/` to be saved, or
     * null if nothing usable was written (the file, if any, is already gone).
     * Arrives even after the engine was released: leaving the app stops a
     * recording, and it is still saved (decision 3).
     */
    fun onFinished(path: String?)
}

/** The platform camera for one lens (P7.1, P7.2). Main thread; callbacks arrive there too. */
interface CameraEngine {
    /**
     * Takes one photo (P7.2): the JPEG in memory, handed to [onJpeg], which
     * owns and wipes it. [onFailed] if the camera could not take it.
     */
    fun takePhoto(onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit)

    /**
     * P34.6, Doc scan: [takePhoto], and [onStarted] once on the main thread when the camera starts taking the photo,
     * before [onJpeg] or [onFailed], so the shutter sounds as the photo is taken (Marble Scan's order). An engine
     * that cannot tell calls it just before asking for the photo.
     */
    fun takeScanPhoto(onStarted: () -> Unit, onJpeg: (ByteArray) -> Unit, onFailed: () -> Unit) {
        onStarted()
        takePhoto(onJpeg, onFailed)
    }

    fun setFlash(mode: FlashMode)

    /** Focus and meter at a point of the preview, each coordinate 0..1 from the top left. */
    fun focusAt(x: Float, y: Float)

    /**
     * P34.3, Doc scan: focus and meter on the page at ([x], [y]) of the preview, then [then] on the main thread once
     * the camera has settled or after a short wait, whichever is first; the next photo is taken there.
     */
    fun focusForShot(x: Float, y: Float, then: () -> Unit) {
        focusAt(x, y)
        then()
    }

    /**
     * P34.3: small frames for Doc scan's live outline, to [listener] on the engine's own analysis thread, or none
     * (null). Set by the camera model only while Doc scan mode is open; cleared on leaving it, on release and on a
     * lock. Clearing zeroes the frame buffers. An engine whose camera refuses the extra stream binds without it and
     * sends nothing (the scanner then finds edges on each photo only).
     */
    fun setFrameListener(listener: ((ScanFrame) -> Unit)?) {}

    /** Photo or video use cases (P7.3); switching rebinds the camera. */
    fun setMode(mode: CaptureMode) {}

    /** The flash as a light while filming (back camera). */
    fun setTorch(on: Boolean) {}

    /** Starts recording to a new temp file in `rec/`. False if it could not start. */
    fun startRecording(withAudio: Boolean, events: RecordingEvents): Boolean = false

    fun stopRecording() {}

    fun pauseRecording() {}

    fun resumeRecording() {}

    /** Silences or restores the sound of the recording in progress (P8.12). */
    fun setRecordingMuted(muted: Boolean) {}

    /** A maker mode for photos, or null for the camera's own (P8.11); rebinds in photo mode. */
    fun setMakerMode(mode: MakerMode?) {}

    /** Zoom, within the range [CameraEvents.onZoomRange] reported (P8.4). */
    fun setZoom(ratio: Float) {}

    /** Exposure compensation, in steps of [CameraEvents.onExposureRange] (P8.4). */
    fun setExposure(index: Int) {}

    /** Focus and meter at a point and hold there until the next tap (P8.4). */
    fun lockFocusAt(x: Float, y: Float) = focusAt(x, y)

    /** The photo's shape (P8.4); rebinds in photo mode. */
    fun setRatio(ratio: PhotoRatio) {}

    /**
     * P33.23: something covers the whole camera (true), such as the scanner's pages, or no longer does. An engine whose
     * camera would run on behind it, warming the phone, stops it meanwhile (iPhone).
     */
    fun setCovered(covered: Boolean) {}

    /** Frame rate and stabilisation (P8.4); rebinds in video mode. */
    fun setVideoOptions(options: VideoOptions) {}

    /** Shutter mode, size and JPEG quality (P8.10); rebinds in photo mode when they change the capture. */
    fun setPhotoOptions(options: PhotoOptions) {}

    /** How long a tap's focus holds (P8.10). */
    fun setFocusTimeout(timeout: FocusTimeout) {}

    /** The owner has just allowed the microphone, with this engine open: an engine that holds it open takes it now (iPhone). */
    fun microphoneAllowed() {}

    /** Unbinds and closes the camera. Idempotent. */
    fun release()
}

/** What the engine reports, on the main thread. */
interface CameraEvents {
    fun onOpened()

    /** The first picture of this engine's preview is there (P22.11); for drawing only. */
    fun onFirstFrame() {}

    /** The preview's size as it appears on screen (rotation applied). */
    fun onPreviewSize(width: Int, height: Int)

    /** Whether this lens has a flash; for the front lens, the screen as a flash (P8.4). */
    fun onFlashAvailable(available: Boolean) {}

    /** The zoom range of this lens (P8.4); below 1 on a phone that exposes its ultrawide. */
    fun onZoomRange(min: Float, max: Float) {}

    /** Exposure compensation steps from [min] to [max], each [stepEv] stops; none if min == max (P8.4). */
    fun onExposureRange(min: Int, max: Int, stepEv: Float) {}

    /** What video mode can do on this lens (P8.4). */
    fun onVideoAbilities(abilities: VideoAbilities) {}

    /** Whether this lens can take photos with zero shutter lag (P8.10). */
    fun onPhotoAbilities(zeroShutterLag: Boolean) {}

    /** The maker modes this lens offers (P8.11), as the phone's camera service lists them. */
    fun onMakerModes(available: Set<MakerMode>) {}

    /** The chosen maker mode could not be used after all; the camera went back to its own (P8.11). */
    fun onMakerModeFailed() {}

    /** The front camera's screen flash: light the screen white, or stop (P8.4). */
    fun onScreenFlash(on: Boolean) {}

    /** The camera could not open or failed (in use by another app, disabled, …). */
    fun onError()
}

/** The CAMERA runtime permission (P7.1 decision 4). Main thread. */
interface CameraPermission {
    fun granted(): Boolean

    /** Shows the system prompt; [onResult] runs on the main thread. */
    fun request(onResult: (Boolean) -> Unit)

    /** Opens the app's page in the phone's settings. Leaving the app locks the vault, as always. */
    fun openSettings()
}

enum class CameraStatus {
    /** Waiting for the system's permission prompt. */
    ASKING,

    /** The prompt was refused: the screen explains and offers settings. */
    DENIED,
    OPENING,
    PREVIEWING,

    /** The phone has no camera on either side. */
    NO_CAMERA,
    ERROR,
}

/**
 * The camera screen's state (P7.1, P7.2), apart from the composables and
 * CameraX so the JVM tests reach it. Main thread.
 *
 * - **Permission is asked for when the screen first opens**, not at install
 *   or launch (P7.1 decision 4).
 * - **One engine at a time**; switching lenses releases the old one first.
 * - **The shutter** takes one photo at a time; each is handed to [save]
 *   (decision 1), which stores it in the vault on a worker and reports back.
 *   Several can be waiting to be saved; they are saved in order.
 * - **[close] is the owner's Close or Back** (P8.8): it waits for a photo
 *   being taken, so the shot is saved, then ends the screen.
 * - **[release] closes the camera**: when the screen ends, and so on a lock
 *   or leaving the app. A photo the camera delivers after that is wiped, not
 *   saved.
 */
class CameraModel(
    private val permission: CameraPermission,
    private val hasLens: (Lens) -> Boolean,
    private val newEngine: (Lens, CameraEvents) -> CameraEngine,
    /** Stores a JPEG on a worker (it owns and wipes it); the callback runs on the main thread with what was saved, or null if it was lost. */
    private val save: (ByteArray, (CameraSaved?) -> Unit) -> Unit = { jpeg, done -> VaultCrypto.wipe(jpeg); done(null) },
    /** Plays the shutter sound, where the phone allows or the law requires it (decision 3). */
    private val shutterSound: () -> Unit = {},
    /** With camera sounds off (P8.10): the shutter sound only where the law requires it. */
    private val requiredShutterSound: () -> Unit = {},
    /** The RECORD_AUDIO permission (P7.3), asked when Video is first chosen. */
    private val microphone: CameraPermission? = null,
    /**
     * Stores a finished recording's temp file in the vault on a worker, then
     * deletes it (P7.3). Progress 0..1 and the result arrive on the main
     * thread; a null path only reports that the recording ended.
     */
    private val saveVideo: (path: String?, startedAt: Long, onProgress: (Float) -> Unit, done: (CameraSaved?) -> Unit) -> Unit =
        { _, _, _, done -> done(null) },
    /** A recording started: the host keeps the vault open long enough to save it if the app is left (decision 3). */
    private val recordingStarted: () -> Unit = {},
    /** P17.2 (review M1): a recording that started but left nothing usable counts in [failed], so the screen says so. */
    private val emptyRecordingIsLost: Boolean = false,
    /** Pauses the idle lock while recording; returns the function that resumes it. */
    private val holdIdle: () -> (() -> Unit) = { {} },
    private val keepScreenOn: (Boolean) -> Unit = {},
    private val clock: () -> Long = { 0 },
    /** The camera's choices when it opens (P8.4). */
    choices: CameraChoices = CameraChoices(),
    /** Each change to the choices, for the host to keep while the app runs. */
    private val onChoices: (CameraChoices) -> Unit = {},
    /** Runs a block after a delay on the main thread and returns its cancel: the self-timer's clock (P8.4). */
    private val schedule: (delayMs: Long, block: () -> Unit) -> (() -> Unit) = { _, block -> block(); {} },
    /** The window at full brightness, for the front camera's screen flash (P8.4). */
    private val fullBrightness: (Boolean) -> Unit = {},
    /** Starts the gravity sensor for the level hint (P8.14), readings on the main thread; returns its stop. */
    private val gravity: (onReading: (x: Float, y: Float, z: Float) -> Unit) -> (() -> Unit) = { { } },
    /** P18.6: where Scan mode's shots go. Null: Scan is not offered. */
    val scan: ScanTarget? = null,
    /**
     * The open area's free limits (Phase 11 §4.2): asked before a photo is taken or a recording starts, never during
     * one. Null (the locked camera, whose captures fold in later): no limit. Scan shots are pages, not photos.
     */
    private val allowance: ItemAllowance? = null,
) {
    var status by mutableStateOf(CameraStatus.OPENING)
        private set
    var lens by mutableStateOf(Lens.BACK)
        private set
    var previewWidth by mutableIntStateOf(0)
        private set
    var previewHeight by mutableIntStateOf(0)
        private set

    /** The engine while one exists; the screen attaches its secure preview to it. */
    var engine: CameraEngine? by mutableStateOf(null)
        private set

    var flash by mutableStateOf(choices.flash)
        private set
    var flashAvailable by mutableStateOf(false)
        private set

    /** The camera is taking a photo; the shutter waits. */
    var taking by mutableStateOf(false)
        private set

    /** Photos taken and not yet in the vault. */
    var saving by mutableIntStateOf(0)
        private set

    /** The last photo saved into the open vault, for the corner preview. */
    var lastSaved by mutableStateOf<ItemV2?>(null)
        private set

    /** What the corner can show; one that outlives this camera when it is left only for a while (P22.12). */
    var corner = CornerShots()

    /** A recording did not make it into the vault. Main thread, and also when this screen is long gone: whoever sets it says so to the owner. */
    var onVideoLost: () -> Unit = {}

    /** Called beside [onVideoLost]: the vault may still be open, and this camera's screen [gone]. */
    var onVideoNotSaved: () -> Unit = {}

    /** This camera's screen has ended ([release]): nothing it counts as failed is seen any more. */
    val gone: Boolean get() = released

    /** Captures sealed into the locked inbox (P17.2, the locked camera); its corner reads the session instead. */
    var savedToInbox by mutableIntStateOf(0)
        private set

    private fun saved(result: CameraSaved?) {
        when (result) {
            is CameraSaved.InVault -> {
                lastSaved = result.item
                corner.add(result.item)
            }
            CameraSaved.InInbox -> savedToInbox++
            null -> failed++
        }
    }

    /** Photos the camera could not take, or that were lost before they were saved. */
    var failed by mutableIntStateOf(0)
        private set

    /** P34.5: shots the camera itself did not take (not pages the scan could not keep), for Doc scan's toast. */
    var shotsFailed by mutableIntStateOf(0)
        private set

    /**
     * Bumped at each shutter press, so the screen can blink; in Doc scan (P34.6, as Marble Scan) only once the photo
     * has arrived, since the camera first focuses on the page and the owner must hold still until then.
     */
    var shots by mutableIntStateOf(0)
        private set

    var mode by mutableStateOf(CaptureMode.PHOTO)
        private set

    /**
     * Scan mode (P18.6): the camera is in Photo for the engine, and each shot becomes a page of the scan instead of a
     * photo in the vault. Not saved: the camera opens in Photo.
     */
    var scanning: Boolean
        get() = scanningState
        private set(value) {
            scanningState = value
            syncScan()
            // Photo's level and self light do not show in Doc scan.
            syncBrightness()
        }
    private var scanningState by mutableStateOf(false)

    val scanOffered: Boolean get() = scan != null

    /** P36.16: the lens and zoom Photo or Video had before Doc scan, to give back; null outside Doc scan. */
    private var beforeScan: Pair<Lens, Float>? = null

    /** The shape photos are taken in now: Photo's choice, but always the whole 4:3 in Doc scan (Owner, build 19). */
    private val shotRatio: PhotoRatio get() = if (beforeScan != null) PhotoRatio.FOUR_THREE else ratio

    /** A zoom to set once the lens being opened has said what it can do. */
    private var zoomDue: Float? = null

    /**
     * P36.16: Doc scan always reads with the back lens at 1× (a phone with no back lens keeps its front one). Called
     * before [scanning] is set, so that the new lens is the one that gets the frame listener.
     */
    private fun takeScanLens() {
        beforeScan = lens to (zoomDue ?: zoom)
        zoomDue = null
        if (lens != Lens.BACK && hasLens(Lens.BACK)) {
            lens = Lens.BACK
            if (engine != null || status == CameraStatus.ERROR) open()
        } else {
            engine?.setRatio(shotRatio)
            zoomTo(1f)
        }
    }

    /** Leaving Doc scan: Photo and Video get their own lens and zoom again. */
    private fun giveBackLens() {
        val (was, at) = beforeScan ?: return
        beforeScan = null
        if (was != lens && hasLens(was)) {
            lens = was
            if (engine != null || status == CameraStatus.ERROR) {
                open()
                zoomDue = at
            }
        } else {
            engine?.setRatio(shotRatio)
            zoomTo(at)
        }
    }

    /** P34.3: Doc scan is open on this camera (told to [scan]); frames go to it from [framesTo]. */
    private var docOpen = false
    private var framesTo: CameraEngine? = null

    /** A Doc scan shot is being taken: frames are not read meanwhile (P34 plan §3.8). Any thread reads it. */
    @kotlin.concurrent.Volatile
    private var shooting = false

    /**
     * P34.3: tells [scan] whether Doc scan is open, hands it the shutter for Auto scan, and gives the engine a frame
     * listener only while Doc scan is open on a camera that is not released (plan §2.3). The torch goes off on leaving.
     */
    private fun syncScan() {
        val target = scan ?: return
        val open = scanningState && !released
        if (open != docOpen) {
            docOpen = open
            target.docScanOpen(open)
            target.setAutoShot(if (open) ::autoShutter else null)
            if (!open && torch) setTorchOn(false)
        }
        val wanted = if (open && mode == CaptureMode.PHOTO) engine else null
        if (framesTo !== wanted) {
            framesTo?.setFrameListener(null)
            framesTo = wanted
            wanted?.setFrameListener { frame -> if (!shooting) target.analyse(frame) }
        }
    }

    /** Auto scan fired (P34.3): the shutter, without the self-timer, if a shot can be taken now. */
    private fun autoShutter() {
        if (!scanning || countdown != null || !canShoot) return
        take()
    }
    var recording by mutableStateOf(false)
        private set
    var recordedMs by mutableStateOf(0L)
        private set

    /** The microphone was refused: videos record without sound, and the screen says so. */
    var withoutSound by mutableStateOf(false)
        private set
    var torch by mutableStateOf(false)
        private set

    /** 0..1 while a recording is being encrypted into the vault, else null. */
    var videoSaving by mutableStateOf<Float?>(null)
        private set

    /** Zoom (P8.4): 1 is the main lens; the range is the lens's, 1..1 until it reports. */
    var zoom by mutableStateOf(1f)
        private set
    var zoomMin by mutableStateOf(1f)
        private set
    var zoomMax by mutableStateOf(1f)
        private set

    /** Exposure compensation (P8.4), in steps of [exposureStepEv]; 0 is the camera's own. */
    var exposure by mutableIntStateOf(0)
        private set
    var exposureMin by mutableIntStateOf(0)
        private set
    var exposureMax by mutableIntStateOf(0)
        private set
    var exposureStepEv by mutableStateOf(0f)
        private set

    /** A long press held focus and exposure at a point; the next tap lets go (P8.4). */
    var focusLocked by mutableStateOf(false)
        private set

    var grid by mutableStateOf(choices.grid)
        private set
    var timer by mutableStateOf(choices.timer)
        private set
    var ratio by mutableStateOf(choices.ratio)
        private set
    var videoOptions by mutableStateOf(choices.video)
        private set

    /** Record sound (P8.4). Off, videos are silent even with the microphone allowed. */
    var sound by mutableStateOf(choices.sound)
        private set

    /** Shutter mode, sizes, JPEG quality and front mirroring (P8.10). */
    var photoOptions by mutableStateOf(choices.photo)
        private set
    var focusTimeout by mutableStateOf(choices.focusTimeout)
        private set
    var selfLight by mutableStateOf(choices.selfLight)
        private set
    var cameraSounds by mutableStateOf(choices.cameraSounds)
        private set
    var level by mutableStateOf(choices.level)
        private set

    /** Doc scan's Auto scan (P34.3, Q6): kept with the choices; [scan] is told now and at each change. */
    var autoScan by mutableStateOf(choices.autoScan)
        private set

    init {
        scan?.chooseAutoCapture(autoScan)
    }

    /** The Auto pill in Doc scan: on or off, remembered with the camera's choices (the locked camera keeps none). */
    fun toggleAutoScan() {
        autoScan = !autoScan
        scan?.chooseAutoCapture(autoScan)
        choicesChanged()
    }

    /** The maker modes this lens offers (P8.11); empty on most phones. */
    var makerModes by mutableStateOf<Set<MakerMode>>(emptySet())
        private set

    /** The maker mode in use in Photo, or null for the camera's own. Not saved: the camera opens in Photo. */
    var makerMode by mutableStateOf<MakerMode?>(null)
        private set

    /** The last maker mode chosen could not be used (P8.11); cleared by the next choice. */
    var makerModeFailed by mutableStateOf(false)
        private set

    /** The level hint's reading (P8.14); [levelShown] says whether it is drawn. */
    private val levelReading = Level()
    var levelRoll by mutableStateOf(0f)
        private set
    var levelDegrees by mutableIntStateOf(0)
        private set
    var levelShown by mutableStateOf(false)
        private set
    private var stopGravity: (() -> Unit)? = null

    /** The gravity sensor runs only while the hint can show: on, Photo (not Doc scan), the preview up, not covered. */
    private fun syncLevel() {
        val want = level && !released && mode == CaptureMode.PHOTO && !scanningState && !covered && status == CameraStatus.PREVIEWING
        if (want && stopGravity == null) {
            levelReading.reset()
            stopGravity = gravity { x, y, z ->
                if (stopGravity == null) return@gravity
                levelReading.update(x, y, z)
                levelRoll = levelReading.roll
                levelDegrees = levelReading.shownDegrees
                levelShown = levelReading.shown
            }
        } else if (!want && stopGravity != null) {
            val stop = stopGravity
            stopGravity = null
            stop?.invoke()
            levelShown = false
        }
    }

    /** This lens offers zero shutter lag; elsewhere that choice shoots as fast (P8.10). */
    var zeroShutterLagAvailable by mutableStateOf(false)
        private set

    /**
     * The self illumination is lit (P8.10): on, the front camera, Photo (not Doc scan), and
     * the preview showing. The screen around the preview is white and at full
     * brightness.
     */
    val selfLighting: Boolean
        get() = selfLight && lens == Lens.FRONT && mode == CaptureMode.PHOTO && !scanning && status == CameraStatus.PREVIEWING && !released

    /** Seconds left on the self-timer, or null when it is not counting (P8.4). */
    var countdown by mutableStateOf<Int?>(null)
        private set

    var paused by mutableStateOf(false)
        private set

    /** The recording in progress records sound, so it can be muted (P8.12). */
    var recordingWithSound by mutableStateOf(false)
        private set

    /** Its sound is muted for now (P8.12, GrapheneOS Camera's mic button). */
    var muted by mutableStateOf(false)
        private set

    /** The last recording ended on its own, and why; cleared by the next one (P8.12). */
    var recordingNotice by mutableStateOf<RecordingStop?>(null)
        private set

    var videoAbilities by mutableStateOf(VideoAbilities())
        private set

    /** The screen is lit white as the front camera's flash (P8.4). */
    var screenFlash by mutableStateOf(false)
        private set

    private var micAsked = false
    private var shotHold: (() -> Unit)? = null
    private var resumeIdle: (() -> Unit)? = null
    private var cancelTick: (() -> Unit)? = null

    /** Ends the screen once the photo being taken has arrived or failed ([close]). */
    private var pendingClose: (() -> Unit)? = null
    private var cancelCloseWait: (() -> Unit)? = null

    private var released by mutableStateOf(false)

    /** Whether [fullBrightness] was last asked on, so it is asked only on a change. */
    private var bright = false

    /** The window at full brightness while the screen flash or the self illumination needs it. */
    private fun syncBrightness() {
        // The level hint follows the same changes (status, lens, mode, release).
        syncLevel()
        val want = !released && (screenFlash || selfLighting)
        if (want == bright) return
        bright = want
        fullBrightness(want)
    }

    val canSwitch: Boolean get() = hasLens(Lens.BACK) && hasLens(Lens.FRONT)

    val canShoot: Boolean
        get() = status == CameraStatus.PREVIEWING && !taking && engine != null && mode == CaptureMode.PHOTO &&
            !(scanning && scan?.isFull == true)

    val canRecord: Boolean get() = status == CameraStatus.PREVIEWING && engine != null && mode == CaptureMode.VIDEO

    /** A photo can be taken while recording, on cameras that can (P8.4). */
    val canSnapshot: Boolean get() = recording && videoAbilities.snapshot && !taking && engine != null

    /** The lens in use has shown a picture: the black over the preview goes (P22.11). The shutter does not wait for it. */
    var frameShown by mutableStateOf(false)
        private set

    val canExpose: Boolean get() = exposureMin < exposureMax

    /**
     * The zoom buttons (P8.4): the ultrawide where the lens reaches below 1,
     * 1, and 2 where it reaches that far.
     */
    val zoomPresets: List<Float>
        get() = buildList {
            if (zoomMin < 0.95f) add(zoomMin)
            add(1f)
            if (zoomMax >= 2f) add(2f)
            if (zoomMax >= 5f) add(5f)
        }

    /** The screen opened. */
    fun start() {
        if (released) return
        held = false
        if (permission.granted()) {
            open()
        } else {
            status = CameraStatus.ASKING
            permission.request { granted ->
                if (released) return@request
                if (granted) {
                    open()
                } else {
                    forgetEarlyShot()
                    status = CameraStatus.DENIED
                }
            }
        }
    }

    /**
     * P36.16: the camera waits for its page to finish growing before it opens ([start]). Meanwhile the shutter is
     * live: a tap opens the camera at once and is taken as soon as the preview is there.
     */
    var held by mutableStateOf(false)
        private set
    private var early by mutableStateOf(false)
    private var shotDue = false

    /** The shutter takes a tap before the preview is there: while [held] and while the camera then opens. */
    val takesEarlyTap: Boolean get() = held || (early && status == CameraStatus.OPENING)

    fun holdStart() {
        if (engine == null && !released) {
            held = true
            early = true
        }
    }

    /** A tap on the shutter while it [takesEarlyTap]. */
    private fun startForShot() {
        shotDue = true
        if (held) start()
    }

    /** The camera was refused, failed, closed or changed to another mode: the early tap is not taken later. */
    private fun forgetEarlyShot() {
        early = false
        shotDue = false
    }

    /** "Try again" after a refusal. */
    fun retry() {
        if (status == CameraStatus.DENIED || status == CameraStatus.ERROR) start()
    }

    fun openSettings() = permission.openSettings()

    private var covered = false
    private var coverTold = false

    /** P33.23: the scanner's pages lie over the whole camera, or no longer do ([CameraEngine.setCovered]). */
    fun cover(on: Boolean) {
        covered = on
        syncCover()
        syncLevel()
    }

    /** The engine rests under a cover, but not before the photo it is taking has arrived. */
    private fun syncCover() {
        val rest = covered && !taking
        if (rest == coverTold) return
        coverTold = rest
        engine?.setCovered(rest)
    }

    fun switchLens() {
        if (!canSwitch || released || taking || recording) return
        stopCountdown()
        lens = if (lens == Lens.BACK) Lens.FRONT else Lens.BACK
        if (engine != null || status == CameraStatus.ERROR) open()
    }

    /** Off → auto → on → off; the front camera's screen flash is off or on (P8.4). */
    fun cycleFlash() {
        if (!flashAvailable) return
        flash = when (flash) {
            FlashMode.OFF -> if (lens == Lens.FRONT) FlashMode.ON else FlashMode.AUTO
            FlashMode.AUTO -> FlashMode.ON
            FlashMode.ON -> FlashMode.OFF
        }
        engine?.setFlash(flash)
        choicesChanged()
    }

    /** A tap: focus and meter there, letting go of a lock. */
    fun focusAt(x: Float, y: Float) {
        if (status != CameraStatus.PREVIEWING) return
        focusLocked = false
        engine?.focusAt(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
    }

    /** A long press: focus and meter there and hold until the next tap (P8.4). */
    fun lockFocusAt(x: Float, y: Float) {
        val e = engine ?: return
        if (status != CameraStatus.PREVIEWING) return
        focusLocked = true
        e.lockFocusAt(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
    }

    /** Zoom to [ratio], kept inside the lens's range (P8.4). */
    fun zoomTo(ratio: Float) {
        val e = engine ?: return
        if (status != CameraStatus.PREVIEWING || ratio.isNaN()) return
        val clamped = ratio.coerceIn(zoomMin, zoomMax)
        if (clamped == zoom) return
        zoom = clamped
        e.setZoom(clamped)
    }

    /** A pinch: zoom by [factor] of the current zoom. */
    fun zoomBy(factor: Float) = zoomTo(zoom * factor)

    /** Exposure compensation, kept inside the lens's range (P8.4). */
    fun setExposureIndex(index: Int) {
        val e = engine ?: return
        if (!canExpose || status != CameraStatus.PREVIEWING) return
        val clamped = index.coerceIn(exposureMin, exposureMax)
        if (clamped == exposure) return
        exposure = clamped
        e.setExposure(clamped)
    }

    /** Off → thirds → quarters → golden ratio → off (P8.10). */
    fun cycleGrid() = selectGrid(GridKind.entries[(grid.ordinal + 1) % GridKind.entries.size])

    /** Off → 3 → 5 → 8 → 10 s → off (P8.10). */
    fun cycleTimer() = selectTimer(SelfTimer.entries[(timer.ordinal + 1) % SelfTimer.entries.size])

    fun selectGrid(kind: GridKind) {
        if (kind == grid) return
        grid = kind
        choicesChanged()
    }

    /** Not while it counts down. */
    fun selectTimer(t: SelfTimer) {
        if (countdown != null || t == timer) return
        timer = t
        choicesChanged()
    }

    // ---- The settings sheet (P8.10) -------------------------------------------

    /** Zero shutter lag is offered only where the lens has it; elsewhere it shoots as [ShutterMode.FAST]. */
    fun selectShutter(mode: ShutterMode) = applyPhotoOptions(photoOptions.copy(shutter = mode))

    fun setHighestResolution(lens: Lens, on: Boolean) =
        applyPhotoOptions(if (lens == Lens.BACK) photoOptions.copy(highestBack = on) else photoOptions.copy(highestFront = on))

    fun setJpegQuality(quality: Int) =
        applyPhotoOptions(photoOptions.copy(jpegQuality = quality.coerceIn(PhotoOptions.MIN_JPEG_QUALITY, 100)))

    fun setMirrorFrontPhotos(on: Boolean) = applyPhotoOptions(photoOptions.copy(mirrorFront = on))

    private fun applyPhotoOptions(options: PhotoOptions) {
        if (options == photoOptions || released) return
        photoOptions = options
        // A rebind in the middle of a shot would lose it; the engine takes the new options after it.
        engine?.setPhotoOptions(options)
        choicesChanged()
    }

    fun selectFocusTimeout(timeout: FocusTimeout) {
        if (timeout == focusTimeout || released) return
        focusTimeout = timeout
        engine?.setFocusTimeout(timeout)
        choicesChanged()
    }

    fun setSelfLightOn(on: Boolean) {
        if (on == selfLight || released) return
        selfLight = on
        syncBrightness()
        choicesChanged()
    }

    fun setCameraSoundsOn(on: Boolean) {
        if (on == cameraSounds) return
        cameraSounds = on
        choicesChanged()
    }

    fun setLevelOn(on: Boolean) {
        if (on == level) return
        level = on
        syncLevel()
        choicesChanged()
    }

    fun selectRatio(newRatio: PhotoRatio) {
        if (newRatio == ratio || taking || recording || countdown != null || released) return
        ratio = newRatio
        engine?.setRatio(shotRatio)
        choicesChanged()
    }

    fun toggleFps60() = applyVideoOptions(videoOptions.copy(fps60 = !videoOptions.fps60))

    /** P8.12: any size; the lens records it or the next smaller ([recordingQuality]). */
    fun selectVideoQuality(quality: VideoQuality) = applyVideoOptions(videoOptions.copy(quality = quality))

    /** The next size this lens can record, round to the smallest (the options row's chip). */
    fun cycleVideoQuality() {
        val offered = videoAbilities.qualities.sorted().ifEmpty { return }
        val next = offered.firstOrNull { it > (recordingQuality ?: videoOptions.quality) } ?: offered.first()
        selectVideoQuality(next)
    }

    fun setMirrorFrontVideos(on: Boolean) = applyVideoOptions(videoOptions.copy(mirrorFront = on))

    /**
     * The size a recording is made at (P8.12): the chosen one, or the largest
     * smaller one the lens has. Null until the lens reports its sizes.
     */
    val recordingQuality: VideoQuality?
        get() = videoAbilities.qualities.filter { it <= videoOptions.quality }.maxOrNull()
            ?: videoAbilities.qualities.minOrNull()

    /** Mutes or unmutes the recording in progress, when it records sound (P8.12). */
    fun toggleMute() {
        val e = engine ?: return
        if (!recording || !recordingWithSound) return
        muted = !muted
        e.setRecordingMuted(muted)
    }

    fun toggleStabilisation() = applyVideoOptions(videoOptions.copy(stabilised = !videoOptions.stabilised))

    private fun applyVideoOptions(options: VideoOptions) {
        if (recording || released) return
        videoOptions = options
        engine?.setVideoOptions(options)
        choicesChanged()
    }

    /** Sound on or off for the next recording (P8.4). */
    fun toggleSound() {
        if (recording) return
        sound = !sound
        choicesChanged()
    }

    /** The choices now, as the host saves them. */
    val choices: CameraChoices
        get() = CameraChoices(grid, timer, ratio, videoOptions, sound, flash, photoOptions, focusTimeout, selfLight, cameraSounds, level, autoScan)

    private fun choicesChanged() = onChoices(choices)

    /**
     * The shutter. With the self-timer on, the first press counts down and
     * the photo is taken at zero; a press while counting stops it (P8.4).
     * The timer is Photo's: a page in Doc scan is taken at the press (Owner, build 19).
     */
    fun shutter() {
        if (countdown != null) {
            stopCountdown()
            return
        }
        if (takesEarlyTap) return startForShot()
        if (!canShoot) return
        // Refused at the press, not after the countdown.
        if (!scanning && allowance?.check(LimitKind.PHOTOS) == false) return
        if (timer == SelfTimer.OFF || scanning) take() else tick(timer.seconds)
    }

    private fun tick(left: Int) {
        if (left <= 0) {
            countdown = null
            cancelTick = null
            take()
            return
        }
        countdown = left
        cancelTick = schedule(1000L) { if (countdown == left) tick(left - 1) }
    }

    private fun stopCountdown() {
        cancelTick?.invoke()
        cancelTick = null
        countdown = null
    }

    /** A photo while recording, on cameras that can (P8.4). */
    fun snapshot() {
        if (canSnapshot) take()
    }

    /** Pauses or resumes the recording (P8.4); the time shown counts only what was recorded. */
    fun pauseOrResume() {
        val e = engine ?: return
        if (!recording) return
        paused = !paused
        if (paused) e.pauseRecording() else e.resumeRecording()
    }

    private fun take() {
        val e = engine ?: return
        if (released || taking || status != CameraStatus.PREVIEWING) return
        // Asked again: a countdown or a recording's snapshot ends up here, and an import may have filled the limit.
        // Checked and held in one step (review I1), so an import running meanwhile cannot take the same place.
        val hold = if (scanning || allowance == null) null else allowance.take(LimitKind.PHOTOS) ?: return
        dropShotHold()
        shotHold = hold
        taking = true
        val mirror = lens == Lens.FRONT && photoOptions.mirrorFront && !scanning
        val toScan = if (scanning) scan else null
        // P34.6: in Doc scan the shutter sounds as the photo is taken and the screen blinks once it has arrived (Sealed
        // Scan's order), so nothing says "done" while the camera is still focusing; Photo sounds and blinks at the press.
        if (toScan == null) {
            shots++
            if (cameraSounds) shutterSound() else requiredShutterSound()
        }
        // P34.3: no frames are read while a Doc scan shot is taken, and the camera focuses on the page first.
        if (toScan != null) shooting = true
        val page = toScan?.track?.quad
        val onJpeg: (ByteArray) -> Unit = { jpeg ->
            shooting = false
            if (released || e !== engine) {
                VaultCrypto.wipe(jpeg)
                if (e === engine) {
                    taking = false
                    dropShotHold()
                }
            } else {
                taking = false
                if (toScan != null) shots++
                // As the preview showed it (P8.10): the EXIF orientation flipped, in place, the pixels untouched.
                if (mirror) com.cairnlabs.core.media.JpegMirror.flipHorizontally(jpeg)
                saving++
                if (toScan != null) {
                    // P18.6: a page, in memory; the scan wipes the JPEG once it is decoded.
                    toScan.addJpeg(jpeg) { added ->
                        saving--
                        if (!added) failed++
                    }
                } else {
                    // The place stays taken until the photo is in the vault or lost.
                    val landed = shotHold
                    shotHold = null
                    save(jpeg) { item ->
                        landed?.invoke()
                        saving--
                        saved(item)
                    }
                }
                syncCover()
                finishClose()
            }
        }
        val onFailed: () -> Unit = {
            shooting = false
            if (e === engine) {
                taking = false
                dropShotHold()
                failed++
                shotsFailed++
                syncCover()
                finishClose()
            }
        }
        if (toScan == null) {
            e.takePhoto(onJpeg, onFailed)
            return
        }
        // P34.6: every Doc scan shot focuses first, as Marble Scan's: on the middle of the page the camera sees, else on
        // the middle of the picture. The shutter sounds when the camera starts the photo (required where the law asks).
        val sounded = booleanArrayOf(false)
        val started: () -> Unit = {
            if (!sounded[0] && !released && e === engine) {
                sounded[0] = true
                if (cameraSounds) shutterSound() else requiredShutterSound()
            }
        }
        val (x, y) = scanFocusPoint(page)
        e.focusForShot(x, y) { e.takeScanPhoto(started, onJpeg, onFailed) }
    }

    /** P34.6: where a Doc scan shot focuses, 0..1 of the preview: the middle of [page], or of the picture with none. */
    private fun scanFocusPoint(page: com.cairnlabs.core.scan.ScanQuad?): Pair<Float, Float> {
        if (page == null) return 0.5f to 0.5f
        val x = page.points.sumOf { it.x.toDouble() }.toFloat() / 4f
        val y = page.points.sumOf { it.y.toDouble() }.toFloat() / 4f
        return x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f)
    }

    /** The shot being taken will not arrive: its place is free again. */
    private fun dropShotHold() {
        shotHold?.invoke()
        shotHold = null
    }

    /**
     * The owner closed the camera, with Close or Back (P8.8). A photo being
     * taken is waited for, at most [CLOSE_WAIT_MS]: the shutter has already
     * sounded, so closing in the moment before the JPEG arrives must not throw
     * the photo away. [onClosed] then ends the screen, which calls [release].
     * A second close while waiting changes nothing.
     *
     * A lock or leaving the app does not come through here: those release the
     * camera at once, and a photo not yet delivered is lost, as rule 5 has it.
     */
    fun close(onClosed: () -> Unit) {
        if (pendingClose != null) return
        stopCountdown()
        if (released || !taking) return onClosed()
        pendingClose = onClosed
        cancelCloseWait = schedule(CLOSE_WAIT_MS) { finishClose() }
    }

    private fun finishClose() {
        val close = pendingClose ?: return
        pendingClose = null
        cancelCloseWait?.invoke()
        cancelCloseWait = null
        close()
    }

    /**
     * A maker mode (P8.11): Photo with the phone maker's processing. Only one
     * this lens offers; from Video it goes to Photo first.
     */
    fun selectMakerMode(m: MakerMode) {
        if (m !in makerModes || recording || taking || released || m == makerMode) return
        stopCountdown()
        makerModeFailed = false
        scanning = false
        giveBackLens()
        if (mode != CaptureMode.PHOTO) selectMode(CaptureMode.PHOTO)
        if (mode != CaptureMode.PHOTO) return
        makerMode = m
        engine?.setMakerMode(m)
    }

    /** Scan (P18.6): shots become pages of a scan. Only where [scan] is given; from Video it goes to Photo first. */
    fun selectScan() {
        if (scan == null || scanning || recording || taking || released) return
        stopCountdown()
        makerModeFailed = false
        if (mode != CaptureMode.PHOTO) selectMode(CaptureMode.PHOTO)
        if (mode != CaptureMode.PHOTO) return
        if (makerMode != null) {
            makerMode = null
            engine?.setMakerMode(null)
        }
        takeScanLens()
        scanning = true
    }

    /** Photo or video. Video asks for the microphone the first time; a refusal records without sound. */
    fun selectMode(newMode: CaptureMode) {
        if (newMode == CaptureMode.PHOTO && mode == CaptureMode.PHOTO && makerMode != null && !taking && !released) {
            // Photo again from a maker mode: the camera's own.
            stopCountdown()
            makerMode = null
            engine?.setMakerMode(null)
            return
        }
        if (newMode == CaptureMode.PHOTO && mode == CaptureMode.PHOTO && scanning && !taking && !released) {
            // Photo again from Scan: the camera's own photo mode.
            stopCountdown()
            scanning = false
            giveBackLens()
            return
        }
        if (newMode == mode || recording || taking || released) return
        stopCountdown()
        scanning = false
        if (makerMode != null) {
            makerMode = null
            engine?.setMakerMode(null)
        }
        forgetEarlyShot()
        mode = newMode
        if (torch) setTorchOn(false)
        engine?.setMode(newMode)
        giveBackLens()
        syncBrightness()
        val mic = microphone ?: return
        if (newMode == CaptureMode.VIDEO && !micAsked) {
            micAsked = true
            if (mic.granted()) {
                withoutSound = false
            } else {
                mic.request { granted ->
                    withoutSound = !granted
                    if (granted && !released) engine?.microphoneAllowed()
                }
            }
        }
    }

    /** The torch is the back camera's flash; the front camera's "flash" is the screen, for photos only. */
    val torchAvailable: Boolean get() = flashAvailable && lens == Lens.BACK

    /** The torch while filming, and in Doc scan (P34.3, its Torch flash mode); never remembered, off on leaving Doc scan. */
    fun toggleTorch() {
        if ((mode == CaptureMode.VIDEO || scanning) && torchAvailable) setTorchOn(!torch)
    }

    /**
     * P34.5, Doc scan's one flash button (spec S1): Auto, On, Torch, Off, round again. The torch is the flash set to
     * Off with the light on, so the state to show is [torch] when it is lit, else [flash]. The front lens, which has
     * the screen as its flash, goes On and Off only. Nothing here is remembered but the flash choice, as before.
     */
    fun cycleScanFlash() {
        if (!scanning || !flashAvailable) return
        if (torch) {
            setTorchOn(false)
            return
        }
        when (flash) {
            FlashMode.AUTO -> setScanFlash(FlashMode.ON)
            FlashMode.ON -> {
                setScanFlash(FlashMode.OFF)
                if (torchAvailable) setTorchOn(true)
            }
            FlashMode.OFF -> setScanFlash(if (lens == Lens.FRONT) FlashMode.ON else FlashMode.AUTO)
        }
    }

    private fun setScanFlash(next: FlashMode) {
        flash = next
        engine?.setFlash(next)
        choicesChanged()
    }

    private fun setTorchOn(on: Boolean) {
        torch = on
        engine?.setTorch(on)
    }

    /** Starts or stops a recording. */
    fun record() {
        if (takesEarlyTap) return startForShot()
        val e = engine ?: return
        if (recording) {
            e.stopRecording()
            return
        }
        if (!canRecord) return
        // Only the start is asked: a recording under way is never cut off, and is saved (Phase 11 §4.2).
        val hold = if (allowance == null) null else allowance.take(LimitKind.VIDEOS) ?: return
        val startedAt = clock()
        val micAllowed = microphone?.granted() == true
        withoutSound = !micAllowed
        val withAudio = micAllowed && sound
        paused = false
        muted = false
        recordingNotice = null
        val started = e.startRecording(withAudio, object : RecordingEvents {
            override fun onStarted() {
                recordedMs = 0
            }

            override fun onDuration(ms: Long) {
                if (recording) recordedMs = ms
            }

            override fun onStoppedEarly(reason: RecordingStop) {
                recordingNotice = reason
            }

            override fun onFinished(path: String?) {
                recording = false
                paused = false
                muted = false
                recordingWithSound = false
                val length = recordedMs
                recordedMs = 0
                holding(false)
                if (path != null) videoSaving = 0f
                saveVideo(path, startedAt, { progress -> if (videoSaving != null) videoSaving = progress }) { item ->
                    hold?.invoke()
                    if (item == null && (path != null || length > 0)) { onVideoLost(); onVideoNotSaved() }
                    if (path == null) {
                        if (emptyRecordingIsLost) failed++
                        return@saveVideo
                    }
                    videoSaving = null
                    saved(item)
                }
            }
        })
        if (started) {
            recording = true
            recordingWithSound = withAudio
            recordingStarted()
            holding(true)
        } else {
            hold?.invoke()
            failed++
        }
    }

    private fun holding(on: Boolean) {
        if (on && resumeIdle == null) {
            resumeIdle = holdIdle()
            keepScreenOn(true)
        } else if (!on && resumeIdle != null) {
            resumeIdle?.invoke()
            resumeIdle = null
            keepScreenOn(false)
        }
    }

    private fun open() {
        engine?.release()
        engine = null
        taking = false
        dropShotHold()
        val chosen = when {
            hasLens(lens) -> lens
            hasLens(other(lens)) -> other(lens)
            else -> {
                forgetEarlyShot()
                status = CameraStatus.NO_CAMERA
                return
            }
        }
        lens = chosen
        zoomDue = null
        previewWidth = 0
        previewHeight = 0
        flashAvailable = false
        if (chosen == Lens.FRONT && flash == FlashMode.AUTO) flash = FlashMode.OFF
        zoom = 1f
        zoomMin = 1f
        zoomMax = 1f
        exposure = 0
        exposureMin = 0
        exposureMax = 0
        focusLocked = false
        videoAbilities = VideoAbilities()
        zeroShutterLagAvailable = false
        makerModes = emptySet()
        status = CameraStatus.OPENING
        frameShown = false
        syncBrightness()
        val events = Events()
        torch = false
        engine = newEngine(chosen, events).also {
            events.owner = it
            it.setRatio(shotRatio)
            it.setVideoOptions(videoOptions)
            it.setPhotoOptions(photoOptions)
            it.setFocusTimeout(focusTimeout)
            it.setMakerMode(makerMode)
            it.setFlash(flash)
            it.setMode(mode)
        }
        coverTold = false
        syncCover()
        syncScan()
    }

    /**
     * Close, or the screen went away (a lock included). A recording in
     * progress stops; its file is still saved when it finishes (decision 3).
     */
    fun release() {
        released = true
        forgetEarlyShot()
        stopCountdown()
        pendingClose = null
        cancelCloseWait?.invoke()
        cancelCloseWait = null
        screenFlash = false
        syncBrightness()
        taking = false
        dropShotHold()
        // P34.3: frames stop and the scan lets its corner model go before the camera closes.
        syncScan()
        engine?.release()
        engine = null
        holding(false)
    }

    private fun other(l: Lens) = if (l == Lens.BACK) Lens.FRONT else Lens.BACK

    /** Events from one engine; a replaced engine's late events are ignored. */
    private inner class Events : CameraEvents {
        var owner: CameraEngine? = null
        private val current get() = owner != null && owner === engine

        override fun onFirstFrame() {
            if (current) frameShown = true
        }

        override fun onOpened() {
            if (!current) return
            status = CameraStatus.PREVIEWING
            syncBrightness()
            val due = shotDue
            forgetEarlyShot()
            if (due) {
                if (mode == CaptureMode.VIDEO) record() else shutter()
            }
        }

        override fun onPreviewSize(width: Int, height: Int) {
            if (current && width > 0 && height > 0) {
                previewWidth = width
                previewHeight = height
            }
        }

        override fun onFlashAvailable(available: Boolean) {
            if (current) flashAvailable = available
        }

        override fun onZoomRange(min: Float, max: Float) {
            if (!current || min <= 0f || max < min) return
            zoomMin = min
            zoomMax = max
            zoom = zoom.coerceIn(min, max)
            zoomDue?.let { due ->
                zoomDue = null
                zoom = due.coerceIn(min, max)
                engine?.setZoom(zoom)
            }
        }

        override fun onExposureRange(min: Int, max: Int, stepEv: Float) {
            if (!current || max < min) return
            exposureMin = min
            exposureMax = max
            exposureStepEv = stepEv
            exposure = exposure.coerceIn(min, max)
        }

        override fun onVideoAbilities(abilities: VideoAbilities) {
            if (current) videoAbilities = abilities
        }

        override fun onPhotoAbilities(zeroShutterLag: Boolean) {
            if (current) zeroShutterLagAvailable = zeroShutterLag
        }

        override fun onMakerModes(available: Set<MakerMode>) {
            if (!current) return
            makerModes = available
            // The other lens's mode, which this one lacks: back to the camera's own.
            val m = makerMode
            if (m != null && m !in available) {
                makerMode = null
                engine?.setMakerMode(null)
            }
        }

        override fun onMakerModeFailed() {
            if (!current || makerMode == null) return
            makerMode = null
            makerModeFailed = true
        }

        override fun onScreenFlash(on: Boolean) {
            if (released || on == screenFlash) return
            screenFlash = on
            syncBrightness()
        }

        override fun onError() {
            if (!current) return
            engine?.release()
            engine = null
            taking = false
            dropShotHold()
            forgetEarlyShot()
            status = CameraStatus.ERROR
            syncBrightness()
            finishClose()
        }
    }

    companion object {
        /** The longest [close] waits for a photo being taken: longer than a shot with flash on a slow camera. */
        const val CLOSE_WAIT_MS = 3_000L
    }
}

/**
 * Told about each recording file before the engine creates it, and when the engine deletes one itself (P17.2,
 * review I1, M1): the locked camera's sweeps then leave exactly the files in use. Paths are relative to `rec/`.
 */
interface RecordingFiles {
    /** [path] is about to be created. */
    fun opening(path: String)

    /** The engine deleted [path] itself: the recording could not start, or wrote nothing usable. */
    fun dropped(path: String)
}
