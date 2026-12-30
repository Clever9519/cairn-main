package com.cairnlabs.core.media

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.AVFoundation.AVAssetImageGenerator
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.creationDate
import platform.AVFoundation.dateValue
import platform.AVFoundation.duration
import platform.AVFoundation.naturalSize
import platform.AVFoundation.preferredTransform
import platform.AVFoundation.tracksWithMediaType
import platform.CoreGraphics.CGSizeApplyAffineTransform
import platform.CoreGraphics.CGSizeMake
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.Foundation.NSURL
import platform.Foundation.timeIntervalSince1970
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_SEC
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time
import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.concurrent.AtomicInt
import kotlin.concurrent.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * P33.10b: a picked video's thumbnail and details, read with AVFoundation from the file Apple's picker handed over (in
 * the private capture folder, rule 6 on iPhone), as `AndroidThumbnails.videoFrom` reads one on Android: the first
 * frame, upright (the track's turn applied), as the import's square JPEG; the size as shown, the length and the date
 * the video says it was made. GPS is never read. Worker thread.
 */
@OptIn(ExperimentalForeignApi::class)
internal object IosVideoFacts {
    /** Longest side of the frame asked for: enough for any thumbnail container. */
    private const val FRAME_EDGE = 1024.0

    /** A frame that takes longer than this is left out: the video is still added, with no thumbnail. */
    private const val FRAME_TIMEOUT_S = 20L

    @Suppress("DEPRECATION") // the asset's synchronous properties: this runs on the import's worker, which may wait
    fun thumbnail(path: String): MadeThumbnail {
        val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
        val seconds = CMTimeGetSeconds(asset.duration)
        val durationMs = if (seconds.isFinite() && seconds > 0) (seconds * 1000).roundToLong() else 0L
        var width = 0L
        var height = 0L
        val track = asset.tracksWithMediaType(AVMediaTypeVideo ?: "vide").firstOrNull() as? AVAssetTrack
        if (track != null) {
            CGSizeApplyAffineTransform(track.naturalSize, track.preferredTransform).useContents {
                width = abs(this.width).roundToLong()
                height = abs(this.height).roundToLong()
            }
        }
        val createdAt = asset.creationDate?.dateValue?.let { (it.timeIntervalSince1970 * 1000).roundToLong() } ?: 0L
        return MadeThumbnail(firstFrame(asset), MediaDetails(width, height, durationMs, createdAt))
    }

    /** The first frame, upright, as the import's square JPEG; null if AVFoundation could not make it in time. */
    private fun firstFrame(asset: AVURLAsset): ByteArray? {
        val generator = AVAssetImageGenerator(asset = asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSizeMake(FRAME_EDGE, FRAME_EDGE)
        val made = AtomicReference<ByteArray?>(null)
        // 0 waiting, 1 the frame came in time, 2 given up (a late frame's JPEG is wiped in the block).
        val owner = AtomicInt(0)
        val done = dispatch_semaphore_create(0)
        generator.generateCGImageAsynchronouslyForTime(CMTimeMake(0, 600)) { image, _, _ ->
            // The frame is valid only inside this block, so it is encoded here.
            val jpeg = image?.let(IosImages::squareThumbnail)
            made.value = jpeg
            if (!owner.compareAndSet(0, 1)) {
                made.value = null
                jpeg?.let(VaultCrypto::wipe)
            }
            dispatch_semaphore_signal(done)
        }
        if (dispatch_semaphore_wait(done, dispatch_time(DISPATCH_TIME_NOW, FRAME_TIMEOUT_S * NSEC_PER_SEC.toLong())) != 0L) {
            if (owner.compareAndSet(0, 2)) {
                generator.cancelAllCGImageGeneration()
                return null
            }
        }
        return made.value
    }
}
