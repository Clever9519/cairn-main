package com.cairnlabs.core.camera

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.cairnlabs.core.engine.VaultPaths
import java.io.File

/**
 * [PhoneCameraLauncher] on Android (P8.6): `ACTION_IMAGE_CAPTURE` with
 * `EXTRA_OUTPUT` set to a `content://` URI for the temp file. [start] is
 * `Main`'s activity-result launcher while the Activity exists; its
 * result goes to [PhoneCamera.onResult].
 */
class AndroidPhoneCameraLauncher(
    context: Context,
    private val start: () -> ((Intent) -> Unit)?,
) : PhoneCameraLauncher {

    private val appContext = context.applicationContext

    override fun launch(path: String, lens: Lens?): Boolean = startCamera(intentFor(uriFor(appContext, path)).openOn(lens))

    override fun launchVideo(path: String, maxBytes: Long, lens: Lens?): Boolean =
        startCamera(videoIntentFor(uriFor(appContext, path), maxBytes).openOn(lens))

    private fun startCamera(intent: Intent): Boolean {
        val launch = start() ?: throw IllegalStateException("no activity to start the camera app from")
        return try {
            launch(intent)
            true
        } catch (e: ActivityNotFoundException) {
            revokeAll()
            false
        }
    }

    override fun revokeAll() {
        runCatching { appContext.revokeUriPermission(folderUri(appContext), GRANTS) }
    }

    companion object {
        /**
         * Write, to save the photo, and read: Android grants both when it fills
         * in this intent's grant itself, and some camera apps open the file
         * read-write. Both end with [revokeAll].
         */
        const val GRANTS = Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION

        fun authority(context: Context): String = context.packageName + ".capture"

        /** The `content://` URI the camera app gets for [path] (relative to `filesDir`). */
        fun uriFor(context: Context, path: String): Uri =
            FileProvider.getUriForFile(context, authority(context), File(context.filesDir, path))

        /** Every URI in `capture/` has this as a prefix, so revoking it revokes them all. */
        fun folderUri(context: Context): Uri =
            Uri.Builder().scheme("content").authority(authority(context)).appendPath(VaultPaths.CAPTURE).build()

        /**
         * The grant is on the intent's flags and, for camera apps that read
         * only `ClipData` (Android's own migration of `EXTRA_OUTPUT` is skipped
         * once `ClipData` is set), on its `ClipData` too.
         */
        fun intentFor(uri: Uri): Intent =
            Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                .putExtra(MediaStore.EXTRA_OUTPUT, uri)
                .addFlags(GRANTS)
                .apply { clipData = ClipData.newRawUri("", uri) }

        /**
         * P36.20: asks the camera app to open on [lens]. Android has no official way to ask: these are the names that
         * the open-source, Google and Samsung camera apps are known by, and an app that knows none opens as it likes.
         * Samsung goes by `camerafacing`. Never `previous_mode`: with it Samsung opens a video in Photo mode, where the
         * shutter does nothing (seen on the S25, 2026-12-25).
         */
        fun Intent.openOn(lens: Lens?): Intent = apply {
            if (lens == null) return@apply
            val front = lens == Lens.FRONT
            putExtra("android.intent.extras.CAMERA_FACING", if (front) 1 else 0)
            putExtra(if (front) "android.intent.extras.LENS_FACING_FRONT" else "android.intent.extras.LENS_FACING_BACK", 1)
            putExtra("android.intent.extra.USE_FRONT_CAMERA", front)
            putExtra("com.google.assistant.extra.USE_FRONT_CAMERA", front)
            putExtra("camerafacing", if (front) "front" else "rear")
        }

        /** [lensOfPhoto] for the photo in [photo], read in memory. */
        fun lensOf(context: Context, photo: ByteArray): Lens? {
            val taken = photo.inputStream().use { ExifInterface(it) }.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0)
            val manager = context.getSystemService(CameraManager::class.java) ?: return null
            val lengths = manager.cameraIdList.map { manager.getCameraCharacteristics(it) }.groupBy(
                { it.get(CameraCharacteristics.LENS_FACING) },
                { it.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList().orEmpty() },
            )
            return lensOfPhoto(
                taken,
                front = lengths[CameraCharacteristics.LENS_FACING_FRONT].orEmpty().flatten(),
                back = lengths[CameraCharacteristics.LENS_FACING_BACK].orEmpty().flatten(),
            )
        }

        /**
         * The same for a video (P8.7): `ACTION_VIDEO_CAPTURE`, asked to stop
         * at [maxBytes] so the recording and its encrypted copy both fit, and
         * for the camera's high quality rather than its small "for a message"
         * one. **No `EXTRA_DURATION_LIMIT`**: Owner's decision of 2026-11-13
         * is that a video has no time limit.
         */
        fun videoIntentFor(uri: Uri, maxBytes: Long): Intent =
            Intent(MediaStore.ACTION_VIDEO_CAPTURE)
                .putExtra(MediaStore.EXTRA_OUTPUT, uri)
                .putExtra(MediaStore.EXTRA_SIZE_LIMIT, maxBytes)
                .putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 1)
                .addFlags(GRANTS)
                .apply { clipData = ClipData.newRawUri("", uri) }
    }
}
