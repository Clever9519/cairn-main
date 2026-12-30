package com.cairnlabs.core.camera

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.engine.v2.InboxUnavailableException
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.media.AndroidThumbnails
import com.cairnlabs.core.session.sweepLockedRecordings
import com.cairnlabs.core.ui.LockedCameraStart
import com.cairnlabs.core.ui.LockedPreviews
import com.cairnlabs.core.ui.PreviewLease
import com.cairnlabs.core.viewer.AndroidPhotos
import java.io.File
import java.util.concurrent.Executor

/**
 * The locked camera's Android side (P17.2, "Camera while locked"): a [CameraModel] whose savers seal into
 * the locked inbox ([InboxSavers]) and whose previews are this session's own ([LockedSession], plan E2).
 *
 * **It never touches the session or the lock manager's vault.** It holds no key and opens no index: it
 * reads only `vault.hdr`'s `vault_id` and `inbox.pub` (through [InboxWriterV2]), and the recording it made.
 * Saves run on [worker], the app's vault-io thread, so a locked save and an unlock's fold-in never overlap.
 *
 * The camera uses its defaults (spec §17): the vault's own camera settings are inside the locked index.
 * Changes made in the camera's sheets last only until it closes; nothing is written.
 *
 * Recordings go to `rec/locked/` in `noBackupFilesDir` (rule 6). Each is registered in [LockedRecordings]
 * before the engine creates it and released once sealed or deleted, so the app's sweeps leave exactly the files
 * in use; when the last one is done, `rec/locked/` is swept here (review I1).
 *
 * Main thread, but for the saves.
 */
class AndroidLockedCamera(
    context: Context,
    /** Rooted at `filesDir`, where `vault/` is. */
    files: VaultFileSystem,
    private val worker: Executor,
    private val session: LockedSession,
    /** Shows the system prompt for one runtime permission; the answer comes back on the main thread. */
    private val askPermission: (String, (Boolean) -> Unit) -> Unit,
    /** True while the phone's own lock screen is up: a permission prompt cannot show there. */
    private val phoneLocked: () -> Boolean,
    private val keepScreenOn: (Boolean) -> Unit,
    private val fullBrightness: (Boolean) -> Unit,
    /** `inbox.pub` went away mid-session (review M5): the camera is to stop. Main thread. */
    private val onCannotSave: () -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val writer = InboxWriterV2(files)
    private val recRoot = File(appContext.noBackupFilesDir, VaultPaths.REC)
    private val noBackup = JavaVaultFileSystem(appContext.noBackupFilesDir, OsDirectorySync)
    private val sounds = ShutterSounds(appContext)
    private val recordings = LockedRecordings.process

    private val savers = InboxSavers(
        describePhoto = { jpeg ->
            val made = AndroidThumbnails.imageFromBytes(jpeg)
            PhotoFacts(made.jpeg, made.details.width, made.details.height)
        },
        // Rooted at rec/: the engine names a finished recording "locked/<name>.mp4", relative to its folder's parent.
        temp = JavaVaultFileSystem(recRoot, OsDirectorySync),
        describeVideo = { path ->
            val made = AndroidThumbnails.videoFromFile(File(recRoot, path))
            VideoFacts(made.jpeg, made.details.width, made.details.height, made.details.durationMs)
        },
        now = System::currentTimeMillis,
    )

    /**
     * Whether there is a vault to save into (P17.2): "Set up the vault first" otherwise, and nothing is taken. P24.5:
     * [proEnded] asks for Pro instead, and nothing is taken either ([lockedStart]).
     */
    fun start(proEnded: Boolean = false): LockedCameraStart =
        com.cairnlabs.core.ui.lockedStart(vaultExists = writer.vaultExists(), proEnded = proEnded, available = writer.available())

    /** A save met no `inbox.pub` (review M5): the screen says "Can't save right now…", and nothing more is taken. */
    var cannotSave by mutableStateOf(false)
        private set

    private fun inboxGone() {
        if (cannotSave) return
        cannotSave = true
        onCannotSave()
    }

    /**
     * Decoded previews (review I2): at most 3 full-size pictures and 3 thumbnails held, each erased as soon as
     * nothing shows it; whatever is left is erased at [end].
     */
    private val fullImages = PreviewBitmaps<Bitmap>(PREVIEWS_HELD, { b, edge -> AndroidPhotos.decodeBytes(b, edge) }, AndroidThumbnails::erase)
    private val thumbImages = PreviewBitmaps<Bitmap>(PREVIEWS_HELD, { b, edge -> AndroidPhotos.decodeBytes(b, edge) }, AndroidThumbnails::erase)

    private fun cacheFor(key: String) = if (key.startsWith(LockedPreviews.FULL)) fullImages else thumbImages

    /**
     * A hold on a preview's JPEG decoded to fit [longEdge], EXIF rotation applied, while [key] is shown; null if it
     * will not decode. Any thread. Closing the hold lets the bitmap be erased.
     */
    fun image(key: String, jpeg: ByteArray, longEdge: Int): PreviewLease? {
        val lease = cacheFor(key).acquire(key, jpeg, longEdge) ?: return null
        val shown = lease.image.asImageBitmap()
        return object : PreviewLease {
            override val image: ImageBitmap = shown
            override fun close() = lease.close()
        }
    }

    /** The session ended (close, leaving, screen off): its previews are wiped, its bitmaps erased. */
    fun end() {
        session.end()
        fullImages.close()
        thumbImages.close()
    }

    /** Registers each recording file before it exists, and lets go of one the engine deleted itself. */
    private val recordingFiles = object : RecordingFiles {
        override fun opening(path: String) = recordings.opening(path)

        override fun dropped(path: String) = recordingDone(path)
    }

    /** [path] is sealed or deleted: released, and with none left in flight, `rec/locked/` is swept (review I1). */
    private fun recordingDone(path: String) {
        if (recordings.done(path)) worker.execute { runCatching { sweepLockedRecordings(noBackup, recordings::inUse) } }
    }

    private inner class Permission(private val name: String) : CameraPermission {
        override fun granted(): Boolean =
            ContextCompat.checkSelfPermission(appContext, name) == PackageManager.PERMISSION_GRANTED

        override fun request(onResult: (Boolean) -> Unit) {
            // Over the phone's lock screen the system prompt would wait behind it; the screen says to unlock first.
            if (phoneLocked()) return onResult(false)
            runCatching { askPermission(name, onResult) }.onFailure { onResult(false) }
        }

        override fun openSettings() {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", appContext.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { appContext.startActivity(intent) }
        }
    }

    /** The camera; with [scan] (the locked scanner, P23.3) it offers Scan, whose shots become that scan's pages in memory. */
    fun newModel(scan: ScanTarget? = null): CameraModel = CameraModel(
        permission = Permission(android.Manifest.permission.CAMERA),
        hasLens = { CameraXEngine.hasLens(appContext, it) },
        newEngine = { lens, events ->
            CameraXEngine(appContext, lens, events, File(appContext.noBackupFilesDir, VaultPaths.REC_LOCKED), recordingFiles)
        },
        save = { jpeg, done ->
            // In order, on vault-io. A failure (no inbox.pub any more, a full disk) loses the photo and wipes it.
            worker.execute {
                val result = runCatching { savers.savePhotoLocked(writer, jpeg, keepPreview = true) }
                main.post {
                    val saved = result.getOrNull()
                    if (saved == null) {
                        done(null)
                        if (result.exceptionOrNull() is InboxUnavailableException) inboxGone()
                    } else {
                        session.addPhoto(saved.jpeg, saved.thumbnail)
                        done(CameraSaved.InInbox)
                    }
                }
            }
        },
        shutterSound = sounds::play,
        requiredShutterSound = sounds::playRequired,
        microphone = Permission(android.Manifest.permission.RECORD_AUDIO),
        saveVideo = { path, startedAt, progress, done ->
            if (path == null) {
                // The engine already deleted the file and released it ([recordingFiles]).
                done(null)
            } else {
                worker.execute {
                    val result = runCatching {
                        savers.saveVideoLocked(writer, path, startedAt) { p -> main.post { progress(p) } }
                    }
                    // Sealed or not, the file is gone now (withRecording deletes it).
                    recordingDone(path)
                    main.post {
                        val saved = result.getOrNull()
                        if (saved == null) {
                            done(null)
                            if (result.exceptionOrNull() is InboxUnavailableException) inboxGone()
                        } else {
                            session.addVideo(saved.thumbnail)
                            done(CameraSaved.InInbox)
                        }
                    }
                }
            }
        },
        // Review M1: a recording that started and left nothing usable is a loss the screen says.
        emptyRecordingIsLost = true,
        // No vault is open, so there is no idle lock to hold off.
        holdIdle = { {} },
        keepScreenOn = keepScreenOn,
        clock = System::currentTimeMillis,
        choices = CameraChoices(),
        onChoices = {},
        schedule = { delayMs, block ->
            val run = Runnable(block)
            main.postDelayed(run, delayMs)
            ({ main.removeCallbacks(run) })
        },
        fullBrightness = fullBrightness,
        gravity = { onReading -> startGravity(appContext, main, onReading) },
        scan = scan,
    )

    private companion object {
        /** Review I2: the page on screen and its neighbours. */
        const val PREVIEWS_HELD = 3
    }
}
