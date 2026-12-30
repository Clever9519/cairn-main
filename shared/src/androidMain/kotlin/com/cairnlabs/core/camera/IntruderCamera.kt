package com.cairnlabs.core.camera

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.history.HistoryInbox
import com.cairnlabs.core.intruder.IntruderPhotoSealer
import com.cairnlabs.core.intruder.IntruderShot
import com.cairnlabs.core.intruder.YieldingJobs

/**
 * The intruder photo's camera (P17.4, plan E3, "Photo after wrong tries"): one front-camera photo, taken with
 * **no preview**, sealed into the locked inbox with no key and no unlock (`source` 7), with the capture time the
 * unlock history linked it by.
 *
 * - CameraX `ImageCapture` alone, the front lens, no preview surface, no flash, no settings read (the vault camera's
 *   default settings, spec §17). Capture mode `MAXIMIZE_QUALITY` (DECISIONS "P17.4" 6), **capped at about 2 MP** (1600 x 1200,
 *   JPEG quality 85: some hundreds of KB), so sealing is one small step on `vault-io` (fix round I2).
 * - **The camera belongs to the unlock screen only (fix round I1).** Each photo has a lifecycle of its own that is RESUMED only
 *   while the Activity (the unlock screen's host) is STARTED: it is destroyed, which unbinds and closes the camera, when the
 *   photo ends, when the Activity stops or is destroyed, or when [IntruderShot.drop] is called (a vault opened:
 *   `IntruderPhotoTrigger.cancel`). A dropped photo's JPEG is wiped and nothing is sealed.
 * - **Sealed to the key read when it started** (`IntruderShot`), not to `inbox.pub` at the end.
 * - **Needs the CAMERA permission already granted**, and never asks: the unlock screen shows no prompt. Without it,
 *   [canShoot] says no and nothing happens.
 * - **Plays the shutter sound where the law requires it** ([ShutterSounds.playRequired]) **when the capture really starts**
 *   (`onCaptureStarted`), never for a photo that does not come. The phone's camera light or privacy dot may show.
 * - **Never in the way of the guess.** [shoot] only posts to the main thread; every failure ends in `finished` and a swallowed
 *   exception. A timeout ends a photo that never answers. The seal goes through [jobs], which lets a waiting guess or
 *   fingerprint prompt run first. Only `vault.hdr` is read when sealing, plus `inbox/` listed by name.
 *
 * [canShoot] runs on the worker; [shoot] and the camera on the main thread; the save on the worker.
 */
class IntruderCamera(
    context: Context,
    private val writer: InboxWriterV2,
    private val sealer: IntruderPhotoSealer,
    private val jobs: YieldingJobs,
    /** The unlock screen's host: the Activity, while it exists. */
    private val lifecycleOwner: () -> LifecycleOwner?,
    /** A vault is open now: no photo is taken then. */
    private val vaultOpen: () -> Boolean,
    private val sounds: ShutterSounds,
    private val freeBytes: () -> Long?,
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val mainExecutor = ContextCompat.getMainExecutor(appContext)

    /**
     * A photo can be taken now: the Camera permission is granted, the phone has a front camera, the app is on screen (the
     * Activity is started), no vault is open, a capture can be sealed (`inbox.pub`), and the phone has room (P17.5's limits).
     * Cheap; any failure says no.
     */
    fun canShoot(): Boolean = try {
        ContextCompat.checkSelfPermission(appContext, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            CameraXEngine.hasLens(appContext, Lens.FRONT) &&
            !vaultOpen() &&
            lifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true &&
            writer.available() &&
            HistoryInbox.hasRoom(writer, freeBytes)
    } catch (_: Throwable) {
        false
    }

    /** The key `inbox.pub` holds now, read once at the start of a photo (the trigger's `sealKey`). */
    fun sealKey(): ByteArray? = writer.currentKey()

    /** Starts the photo on the main thread and returns at once. [finished] runs once it is over, whatever came of it. */
    fun shoot(shot: IntruderShot, finished: () -> Unit) {
        if (!main.post { Shot(shot, finished).start() }) {
            shot.drop()
            finished()
        }
    }

    /** One photo, from start to [finished]. Main thread, but for the seal. */
    private inner class Shot(private val intruder: IntruderShot, private val finished: () -> Unit) {
        private var done = false
        private var provider: ProcessCameraProvider? = null
        private var useCase: ImageCapture? = null
        private var host: LifecycleOwner? = null
        private var soundPlayed = false
        private val own = OwnLifecycle()
        private val giveUp = Runnable { finish(null) }
        private val watch = LifecycleEventObserver { _, event ->
            // The Activity left the screen (Home, the screen turned off, it ended): the camera does too.
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) finish(null)
        }

        fun start() {
            try {
                // A vault opened, or the photo was dropped, before the camera was even asked.
                intruder.onDrop { main.post { finish(null) } }
                val owner = lifecycleOwner()
                if (intruder.isDropped || vaultOpen() || !startedNow(owner)) return finish(null)
                host = owner
                owner!!.lifecycle.addObserver(watch)
                main.postDelayed(giveUp, timeoutMs)
                val future = ProcessCameraProvider.getInstance(appContext)
                future.addListener({ bindAndTake(runCatching { future.get() }.getOrNull()) }, mainExecutor)
            } catch (_: Throwable) {
                finish(null)
            }
        }

        private fun startedNow(owner: LifecycleOwner?) = owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true

        private fun bindAndTake(cameras: ProcessCameraProvider?) {
            try {
                // The first look at the camera provider can take a moment: check again that the app is still on screen,
                // no vault opened and nothing dropped the photo.
                if (done || cameras == null || intruder.isDropped || vaultOpen() || !startedNow(host)) return finish(null)
                provider = cameras
                // About 2 MP, 4:3: an intruder's face needs no more, and a small JPEG is a small seal (fix round I2).
                val selector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy(Size(1600, 1200), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                    .build()
                // A camera opened this moment has not settled its exposure: let it, as a still picture does.
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setResolutionSelector(selector)
                    .setJpegQuality(JPEG_QUALITY)
                    .build()
                useCase = capture
                // The photo's own lifecycle: RESUMED now, DESTROYED at its end, which closes the camera.
                own.registry.currentState = Lifecycle.State.RESUMED
                cameras.bindToLifecycle(
                    own,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    capture,
                )
                capture.takePicture(
                    mainExecutor,
                    object : ImageCapture.OnImageCapturedCallback() {
                        // Where the law requires the shutter sound, it plays when the capture really starts.
                        override fun onCaptureStarted() = playShutter()

                        override fun onCaptureSuccess(image: ImageProxy) {
                            val jpeg = try {
                                CameraXEngine.copyJpeg(image)
                            } catch (_: Throwable) {
                                null
                            } finally {
                                image.close()
                            }
                            // A fallback for a CameraX that did not call onCaptureStarted.
                            if (jpeg != null) playShutter()
                            finish(jpeg)
                        }

                        override fun onError(exception: ImageCaptureException) = finish(null)
                    },
                )
            } catch (_: Throwable) {
                finish(null)
            }
        }

        private fun playShutter() {
            if (soundPlayed || done || intruder.isDropped) return
            soundPlayed = true
            runCatching { sounds.playRequired() }
        }

        /** Ends the photo once: the camera is let go, and a JPEG, if there is one and it was not dropped, is sealed and wiped. */
        private fun finish(jpeg: ByteArray?) {
            if (done) {
                jpeg?.let(VaultCrypto::wipe)
                return
            }
            done = true
            main.removeCallbacks(giveUp)
            runCatching { host?.lifecycle?.removeObserver(watch) }
            runCatching { useCase?.let { provider?.unbind(it) } }
            runCatching { if (own.registry.currentState != Lifecycle.State.INITIALIZED) own.registry.currentState = Lifecycle.State.DESTROYED }
            if (jpeg == null || intruder.isDropped) {
                jpeg?.let(VaultCrypto::wipe)
                return finished()
            }
            try {
                jobs.run {
                    try {
                        // Wipes the JPEG whatever happens; a photo dropped meanwhile is wiped and not sealed.
                        sealer.seal(intruder, jpeg)
                    } finally {
                        finished()
                    }
                }
            } catch (_: Throwable) {
                VaultCrypto.wipe(jpeg)
                finished()
            }
        }
    }

    companion object {
        /** A photo that has not come back by now is given up, so a stuck camera cannot hold the next one off. */
        const val TIMEOUT_MS = 12_000L

        /** About 2 MP at this quality is some hundreds of KB (fix round I2). */
        const val JPEG_QUALITY = 85
    }
}

/** A photo's own lifecycle (fix round I1): RESUMED while it is taken, DESTROYED at its end, so CameraX closes the camera by itself. Main thread. */
private class OwnLifecycle : LifecycleOwner {
    val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
}
