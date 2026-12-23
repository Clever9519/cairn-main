package com.cairnlabs.core.camera

import com.cairnlabs.core.media.IosImages
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVAuthorizationStatusNotDetermined
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.requestAccessForMediaType
import platform.AudioToolbox.AudioServicesPlaySystemSound
import platform.CoreGraphics.CGImageCreateWithImageInRect
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreMotion.CMMotionManager
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * P33.11: the camera's and the microphone's permission on iPhone (P7.1 decision 4: asked when the camera first opens;
 * the microphone when Video is first chosen). Apple's prompts carry the app's words from Info.plist. "Open Settings"
 * leaves the app, which locks the vault, as on Android.
 */
@OptIn(ExperimentalForeignApi::class)
class IosCameraPermission private constructor(private val mediaType: () -> String?) : CameraPermission {
    override fun granted(): Boolean =
        mediaType()?.let { AVCaptureDevice.authorizationStatusForMediaType(it) == AVAuthorizationStatusAuthorized } == true

    override fun request(onResult: (Boolean) -> Unit) {
        val type = mediaType() ?: return onResult(false)
        when (AVCaptureDevice.authorizationStatusForMediaType(type)) {
            AVAuthorizationStatusAuthorized -> onResult(true)
            AVAuthorizationStatusNotDetermined -> AVCaptureDevice.requestAccessForMediaType(type) { granted ->
                dispatch_async(dispatch_get_main_queue()) { onResult(granted) }
            }
            // Refused before, or not allowed on this phone: iOS asks only once, so the screen explains and offers Settings.
            else -> onResult(false)
        }
    }

    override fun openSettings() {
        val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return
        UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any?>(), null)
    }

    companion object {
        val camera = IosCameraPermission { AVMediaTypeVideo }
        val microphone = IosCameraPermission { AVMediaTypeAudio }

        fun microphoneAllowed(): Boolean = microphone.granted()
    }
}

/**
 * The shutter's sound on iPhone (P7.2 decision 3, P8.10): Apple's own camera click, which keeps quiet when the phone is
 * on silent. Played only where iOS let the camera switch its own sound off ([IosCameraEngine.soundSuppressed]); where
 * the law requires the sound, iOS plays it with every photo and nothing here adds a second.
 */
object IosShutterSound {
    private const val CAMERA_CLICK: UInt = 1108u

    fun play() {
        if (IosCameraEngine.soundSuppressed) AudioServicesPlaySystemSound(CAMERA_CLICK)
    }

    /** With camera sounds off: iOS itself plays it where the law requires it. */
    fun playRequired() {}
}

/**
 * The level hint's readings (P8.14) from Core Motion's gravity, at the screen's rate, on the main thread. Android's
 * gravity sensor reports the opposite of gravity in m/s²; Core Motion reports gravity in g, so each axis is turned
 * round and scaled to match what the shared [Level] expects. No permission is needed. Returns its stop.
 */
@OptIn(ExperimentalForeignApi::class)
fun startIosGravity(onReading: (Float, Float, Float) -> Unit): () -> Unit {
    val motion = CMMotionManager()
    if (!motion.deviceMotionAvailable) return {}
    motion.deviceMotionUpdateInterval = 1.0 / 30.0
    motion.startDeviceMotionUpdatesToQueue(NSOperationQueue.mainQueue) { data, _ ->
        data?.gravity?.useContents { onReading((-x * G).toFloat(), (-y * G).toFloat(), (-z * G).toFloat()) }
    }
    return { motion.stopDeviceMotionUpdates() }
}

private const val G = 9.80665

/**
 * P33.11: a 16:9 photo, cut from the camera's 4:3 still (iPhone takes stills at 4:3). The stored picture's short side is
 * trimmed to 16:9 about its middle, which is the same cut however the photo is shown, and its EXIF turn is kept, so the
 * shared model can still mirror a front-camera photo as its preview showed it. Encoded again with no other metadata.
 */
@OptIn(ExperimentalForeignApi::class)
internal object IosPhotoCut {
    /** [jpeg] cut to 16:9; null if it cannot be read. The caller wipes both. */
    fun sixteenNine(jpeg: ByteArray, quality: Int): ByteArray? {
        val turn = IosImages.exifOrientation(jpeg)
        return IosImages.stored(jpeg) { image ->
            val w = CGImageGetWidth(image).toDouble()
            val h = CGImageGetHeight(image).toDouble()
            val long = maxOf(w, h)
            val short = minOf(w, h)
            val keep = minOf(short, kotlin.math.round(long * 9.0 / 16.0))
            val rect = if (w >= h) CGRectMake(0.0, (h - keep) / 2, w, keep) else CGRectMake((w - keep) / 2, 0.0, keep, h)
            val cut = CGImageCreateWithImageInRect(image, rect) ?: return@stored null
            try {
                IosImages.encodeJpeg(cut, quality, orientation = turn)
            } finally {
                CGImageRelease(cut)
            }
        }
    }
}

/** Main-thread timer for the shared models (the self-timer, waits): runs [block] after [delayMs] unless cancelled. */
fun iosSchedule(delayMs: Long, block: () -> Unit): () -> Unit {
    var cancelled = false
    platform.darwin.dispatch_after(
        platform.darwin.dispatch_time(platform.darwin.DISPATCH_TIME_NOW, delayMs * platform.darwin.NSEC_PER_MSEC.toLong()),
        dispatch_get_main_queue(),
    ) { if (!cancelled) block() }
    return { cancelled = true }
}
