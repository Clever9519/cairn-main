package com.cairnlabs.core.camera

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.engine.sweepTemporaryDirectory
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.VaultFileSystem

/** How one phone-camera photo or video ended (P8.6, P8.7). */
enum class PhoneCameraOutcome {
    /** In the vault. */
    SAVED,

    /** The camera app came back without a photo or video, or (a photo) with an empty file. Nothing kept. */
    CANCELLED,

    /**
     * The vault locked while the camera app was open or while saving: rule
     * 5's minute ran out (a photo), the screen turned off (a video), or the
     * app was left during the save. The shot was deleted.
     */
    LOCKED,

    /** One is already being taken or saved. */
    BUSY,

    /** CAMERA was refused (Android will not start the camera app without it). */
    NO_PERMISSION,

    /** Nothing on this phone can take it. */
    NO_CAMERA_APP,

    /** It could not be stored: not a photo or video, location that could not be removed, or storage. Deleted. */
    FAILED,

    /** A video: too little free space to record one and keep its encrypted copy (P8.7). The camera was not opened. */
    NO_SPACE,

    /**
     * A video: the camera app said it recorded one, but the file it was given
     * is empty or gone (P8.7). Some camera apps ignore that file for video and
     * save to the gallery instead, where the vault cannot look (rule 3).
     */
    MISSING,
}

/**
 * Hands one temp file to the phone's own camera app (P8.6, P8.7). Android:
 * `AndroidPhoneCameraLauncher`. Main thread.
 */
interface PhoneCameraLauncher {
    /**
     * Starts the camera app writing a photo into [path] (relative to
     * `filesDir`, inside `capture/`). False if no camera app can take it;
     * throws for any other failure. [lens] is the side to open on, or null
     * to leave it to the camera app; a camera app may ignore it.
     */
    fun launch(path: String, lens: Lens?): Boolean

    /**
     * The same for a video (P8.7), asked to stop at [maxBytes]. No time limit
     * is asked for. False if no camera app can record it.
     */
    fun launchVideo(path: String, maxBytes: Long, lens: Lens?): Boolean = false

    /** Takes back every access to `capture/` the camera app was given. Safe to call when none was. */
    fun revokeAll()
}

/**
 * The second way to take a photo (P8.6, approved by Owner 2026-11-12) or a
 * video (P8.7, docs/OVERNIGHT_PLAN.md decision 1): the phone's own camera app
 * takes it, with the processing it keeps for itself, writing straight into a
 * temp file in `<filesDir>/capture/`. It never reaches the gallery.
 *
 * **A photo** is read into memory, its file deleted at once, and stored like
 * an in-app one ([save]: location removed, maker data by the owner's setting).
 *
 * **A video** is never read into memory: it is encrypted straight from the
 * temp file ([saveVideo], with progress), which is deleted when that ends.
 *
 * - **One at a time.** A second request while one is asked, open or saving
 *   is refused ([PhoneCameraOutcome.BUSY]).
 * - **A photo holds rule 5's camera grace**, taken just before the camera app
 *   starts and released when it comes back, whatever happened. It is never
 *   lengthened: after 60 s the vault locks as always, and the shot is deleted
 *   on return.
 * - **A video holds the one grace with no time limit** ([beginVideoGrace]):
 *   the vault stays open behind the camera for as long as it records, and
 *   only the screen turning off locks it. While the video is then saved, the
 *   idle lock is held and the screen kept on; leaving the app during the save
 *   locks at once, and the video is lost.
 * - **Everything but a saved photo or video deletes the temp file**:
 *   cancelled, empty, the vault locked, a failure to launch or to store, or a
 *   result that this process did not ask for (it was killed and restarted
 *   while the camera app was open). A lock takes back the camera app's access
 *   at once ([onLock]), and the whole folder is swept each time, so a file
 *   the camera app wrote after the lock sweep is caught too. The launch sweep
 *   is the backstop. Nothing about a pending shot is saved anywhere (rule 2):
 *   after a restart there is nothing to resume, only a folder to empty.
 *
 * [files] is rooted at `filesDir`. [worker] is the vault's single worker
 * thread, which also runs the lock sweep, so a read and a sweep never
 * overlap. Call everything else from the main thread.
 */
class PhoneCamera(
    private val files: VaultFileSystem,
    private val permission: CameraPermission,
    private val launcher: PhoneCameraLauncher,
    /** Takes a [com.cairnlabs.core.session.GraceKind.CAMERA] token; returns its release. */
    private val beginGrace: () -> (() -> Unit),
    private val openVault: () -> UnlockedVaultV2?,
    /** Stores the photo, worker thread. Wipes the bytes it is given, whatever happens. */
    private val save: (UnlockedVaultV2, ByteArray) -> ItemV2,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    private val newName: () -> String = ::randomName,
    /**
     * Takes the [com.cairnlabs.core.session.GraceKind.PHONE_CAMERA_VIDEO] token,
     * the one with no time limit; returns its release. Left out, a video gets
     * the ordinary 60 s like a photo: the unlimited kind is never a default.
     */
    private val beginVideoGrace: () -> (() -> Unit) = beginGrace,
    /**
     * Stores the video at this `capture/` path straight from its file, worker
     * thread, reporting 0..1, and deletes the file whatever happens
     * ([VideoSaver.savePhoneCameraVideo]). Null where videos are not offered.
     */
    private val saveVideo: ((UnlockedVaultV2, String, (Float) -> Unit) -> ItemV2)? = null,
    /** Pauses the idle lock while a video is saved; returns its release. */
    private val holdIdle: () -> (() -> Unit) = { {} },
    /** Keeps the screen on while a video is saved: a screen that times out would lock the vault and lose it. */
    private val keepScreenOn: (Boolean) -> Unit = {},
    /** The side that took a photo, or null if it cannot be told; worker thread. It must not change or keep the bytes. */
    private val lensOf: (ByteArray) -> Lens? = { null },
) {
    private class Pending(
        val path: String,
        val video: Boolean,
        val releaseGrace: () -> Unit,
        val onProgress: (Float) -> Unit,
        val onDone: (PhoneCameraOutcome) -> Unit,
    )

    /** True from a request until its outcome is reported. */
    var busy: Boolean = false
        private set

    private var pending: Pending? = null

    /**
     * P36.20: the side that took the last phone-camera photo since the vault was unlocked, for the next one, because the
     * camera app forgets a switch made while it is open for another app. A lock forgets it: after that the owner may have
     * used the camera app itself, which opens on the side it was left on. A video does not say which side took it.
     */
    private var lastLens: Lens? = null

    /** A result came for a request this process never made (P21.16, F7). Memory only. */
    private var resultLost = false

    /** True once, after such a result: Android ended the app while the phone's camera was open; false otherwise. */
    fun takeResultLost(): Boolean = resultLost.also { resultLost = false }

    /** Takes one photo with the phone's camera app. [onDone] runs on the main thread, once. */
    fun take(onDone: (PhoneCameraOutcome) -> Unit) = request(video = false, onProgress = {}, onDone = onDone)

    /**
     * Records one video with the phone's camera app (P8.7). [onProgress] gets
     * 0..1 on the main thread while the video is encrypted after the camera
     * comes back; [onDone] runs on the main thread, once.
     */
    fun record(onProgress: (Float) -> Unit, onDone: (PhoneCameraOutcome) -> Unit) = request(video = true, onProgress = onProgress, onDone = onDone)

    private fun request(video: Boolean, onProgress: (Float) -> Unit, onDone: (PhoneCameraOutcome) -> Unit) {
        if (busy) return onDone(PhoneCameraOutcome.BUSY)
        busy = true
        if (video && saveVideo == null) return finish(onDone, PhoneCameraOutcome.NO_CAMERA_APP)
        if (permission.granted()) return start(video, onProgress, onDone)
        // The app declares CAMERA, so Android refuses to start the camera app until it is granted.
        permission.request { granted ->
            when {
                openVault() == null -> finish(onDone, PhoneCameraOutcome.LOCKED)
                !granted -> finish(onDone, PhoneCameraOutcome.NO_PERMISSION)
                else -> start(video, onProgress, onDone)
            }
        }
    }

    private fun start(video: Boolean, onProgress: (Float) -> Unit, onDone: (PhoneCameraOutcome) -> Unit) {
        var maxBytes = 0L
        if (video) {
            // The plaintext temp file and its encrypted copy must both fit, as for the vault's own recorder.
            maxBytes = (runCatching { files.usableSpace() }.getOrDefault(0L) - VIDEO_STORAGE_MARGIN) / 2
            if (maxBytes < MIN_VIDEO_BYTES) return finish(onDone, PhoneCameraOutcome.NO_SPACE)
        }
        val path = "${VaultPaths.CAPTURE}/${newName()}${if (video) ".mp4" else ".jpg"}"
        // Rule 5: taken just before the camera app covers the vault.
        val release = if (video) beginVideoGrace() else beginGrace()
        val request = Pending(path, video, release, onProgress, onDone)
        pending = request
        val started = try {
            files.createDirectories(VaultPaths.CAPTURE)
            if (video) launcher.launchVideo(path, maxBytes, lastLens) else launcher.launch(path, lastLens)
        } catch (e: Exception) {
            null
        }
        if (started == true) return
        pending = null
        release()
        launcher.revokeAll()
        worker { sweep() }
        finish(onDone, if (started == false) PhoneCameraOutcome.NO_CAMERA_APP else PhoneCameraOutcome.FAILED)
    }

    /**
     * The camera app came back: [ok] when it said it took a photo or video
     * (`RESULT_OK`). Called for every result the Activity receives, including
     * one meant for a process that has since been killed.
     */
    fun onResult(ok: Boolean) {
        launcher.revokeAll()
        val request = pending
        pending = null
        if (request == null) {
            // Not ours to save: this process never asked (it was restarted), or it was already settled. Every way
            // this class settles a request keeps it until its result, or ends it with no result to come, so this is
            // a restart, and the next unlock says so. The camera app may have written nothing before the restart.
            resultLost = true
            worker { sweep() }
            return
        }
        request.releaseGrace()
        val vault = openVault()
        if (!ok || vault == null) {
            worker { sweep() }
            finish(request.onDone, if (vault == null) PhoneCameraOutcome.LOCKED else PhoneCameraOutcome.CANCELLED)
            return
        }
        if (request.video) return storeVideo(request, vault)
        worker {
            val photo = read(request.path)
            // The temp file goes before anything is done with what it held (rule 6).
            sweep()
            val lens = photo?.takeIf { it.isNotEmpty() }?.let { runCatching { lensOf(it) }.getOrNull() }
            val outcome = when {
                photo == null -> PhoneCameraOutcome.FAILED
                photo.isEmpty() -> PhoneCameraOutcome.CANCELLED
                else -> try {
                    save(vault, photo)
                    PhoneCameraOutcome.SAVED
                } catch (e: Exception) {
                    if (vault.isLocked) PhoneCameraOutcome.LOCKED else PhoneCameraOutcome.FAILED
                } finally {
                    VaultCrypto.wipe(photo)
                }
            }
            main {
                if (lens != null && openVault() === vault) lastLens = lens
                finish(request.onDone, outcome)
            }
        }
    }

    /**
     * P8.7: the video is encrypted straight from its temp file, never read
     * whole. The folder is swept when that ends, whatever happened.
     */
    private fun storeVideo(request: Pending, vault: UnlockedVaultV2) {
        val store = saveVideo ?: return run {
            worker { sweep() }
            finish(request.onDone, PhoneCameraOutcome.FAILED)
        }
        val resumeIdle = holdIdle()
        keepScreenOn(true)
        worker {
            val outcome = try {
                if (vault.isLocked) {
                    // Locked since the result came: the lock sweep, which runs on this thread, has had the file.
                    PhoneCameraOutcome.LOCKED
                } else if (!files.exists(request.path) || files.size(request.path) == 0L) {
                    PhoneCameraOutcome.MISSING
                } else {
                    store(vault, request.path) { p -> main { request.onProgress(p) } }
                    PhoneCameraOutcome.SAVED
                }
            } catch (e: Exception) {
                if (vault.isLocked) PhoneCameraOutcome.LOCKED else PhoneCameraOutcome.FAILED
            }
            sweep()
            main {
                keepScreenOn(false)
                resumeIdle()
                finish(request.onDone, outcome)
            }
        }
    }

    /**
     * The vault locked. If the camera app is still open, its access to
     * `capture/` ends now, so it cannot write a photo or video there after the
     * lock sweep (rule 6). A camera still recording keeps writing to a file
     * that is already deleted; its data goes when it stops. The outcome is
     * still reported when it comes back.
     */
    fun onLock() {
        lastLens = null
        if (pending != null) launcher.revokeAll()
    }

    /**
     * The window that started the camera app is gone for good (finished, not recreated), so its result can never
     * arrive: the request ends as cancelled, its grant and grace go, and `capture/` is swept. Without this, [busy]
     * stayed true for the rest of the process and the phone camera never opened again (S25, P15.4 #12, 2026-11-22).
     */
    fun onHostGone() {
        val request = pending ?: return
        pending = null
        launcher.revokeAll()
        request.releaseGrace()
        worker { sweep() }
        finish(request.onDone, PhoneCameraOutcome.CANCELLED)
    }

    private fun finish(onDone: (PhoneCameraOutcome) -> Unit, outcome: PhoneCameraOutcome) {
        busy = false
        onDone(outcome)
    }

    /** The whole photo, or null if it is missing, unreadable or larger than [MAX_BYTES]. Worker thread. */
    private fun read(path: String): ByteArray? = runCatching {
        if (!files.exists(path)) return null
        if (files.size(path) > MAX_BYTES) return null
        files.readBytes(path)
    }.getOrNull()

    /** Empties `capture/`. Worker thread. */
    private fun sweep() {
        runCatching { sweepTemporaryDirectory(files, VaultPaths.CAPTURE) }
    }

    companion object {
        /** Larger than any phone photo (a 200 MP JPEG is about 60 MiB); a file past it is refused, not read. */
        const val MAX_BYTES = 256L * 1024 * 1024

        /** Free space left alone when a video's size limit is worked out, as the vault's recorder does (P7.3). */
        const val VIDEO_STORAGE_MARGIN = 500L * 1024 * 1024

        /** With a size limit under this, the camera is not opened for a video (P7.3's figure). */
        const val MIN_VIDEO_BYTES = 50L * 1024 * 1024

        /** A random file name: no date or count that says how many were taken. */
        fun randomName(): String = VaultCrypto.randomBytes(16).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }
}
