package com.cairnlabs.core.scan

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.useContents
import kotlinx.cinterop.value
import platform.CoreVideo.CVPixelBufferCreateWithBytes
import platform.CoreVideo.CVPixelBufferRefVar
import platform.CoreVideo.CVPixelBufferRelease
import platform.CoreVideo.kCVPixelFormatType_32BGRA
import platform.CoreVideo.kCVReturnSuccess
import platform.Vision.VNDetectDocumentSegmentationRequest
import platform.Vision.VNDetectRectanglesRequest
import platform.Vision.VNImageRequestHandler
import platform.Vision.VNRectangleObservation
import platform.posix.free
import platform.posix.malloc
import platform.posix.memcpy
import platform.posix.memset

/**
 * P33.11: Apple's Vision finds the page on iPhone where the corner model ([CoreMlCorners], P33.23) cannot be used. Vision
 * is part of iOS: no library, no download, nothing leaves the phone (rule 3). It takes a plain wall for a page at times
 * (Owner, build 19), so two of the sides it draws must lie on a real edge ([sidesNeeded]).
 *
 * - **What it looks at:** the finder's own small copy of a camera frame or a photo ([ScanArgb], 0xAARRGGBB). It is
 *   copied into memory this class owns, handed to Vision as a pixel buffer, and zeroed as soon as Vision has answered;
 *   the memory is freed when Vision lets the buffer go. Vision's own working copies are its memory, freed but not
 *   zeroed by us: the same platform limit as ONNX Runtime's on Android (SECURITY_REVIEW, P34).
 * - **What it says:** the four corners in the copy's pixels, in reading order, and Vision's confidence. The shared
 *   [ScanFinder] then snaps each side onto the paper's real edge ([ScanEdgeSnap]), exactly as after the corner model.
 * - **Two looks on a photo** ([guess] with `mirror`): document segmentation first, then Vision's rectangle finder if no
 *   page was seen. Live frames get only the first, which is quick.
 * - [run] never answers: the corner model does not exist here. [close] stops later looks.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class VisionCorners : CornerNet {
    @kotlin.concurrent.Volatile
    private var closed = false

    override val noPageIsFinal: Boolean get() = true

    override val sidesNeeded: Int get() = 2

    override fun run(input: FloatArray): FloatArray? = null

    override fun close() {
        closed = true
    }

    override fun guess(img: ScanArgb, mirror: Boolean): CornerModel.Guess? {
        if (closed || img.width < 16 || img.height < 16) return null
        return try {
            look(img, thorough = mirror)
        } catch (_: Throwable) {
            null
        }
    }

    private fun look(img: ScanArgb, thorough: Boolean): CornerModel.Guess? {
        val w = img.width
        val h = img.height
        val rowBytes = w * 4
        val size = rowBytes.toLong() * h
        val pixels = malloc(size.convert())?.reinterpret<ByteVar>() ?: return null
        // 0xAARRGGBB ints are B, G, R, A in memory on an iPhone (little-endian): Core Video's 32BGRA.
        img.px.usePinned { pinned -> memcpy(pixels, pinned.addressOf(0), size.convert()) }
        var handed = false
        try {
            return memScoped {
                val out = alloc<CVPixelBufferRefVar>()
                val made = CVPixelBufferCreateWithBytes(
                    null, w.convert(), h.convert(), kCVPixelFormatType_32BGRA, pixels, rowBytes.convert(),
                    freePixels, null, null, out.ptr,
                )
                if (made != kCVReturnSuccess) return@memScoped null
                handed = true // from here the buffer's release callback frees the pixels
                val buffer = out.value ?: return@memScoped null
                try {
                    autoreleasepool {
                        segment(buffer, w, h) ?: (if (thorough) rectangle(buffer, w, h) else null) ?: NOTHING
                    }
                } finally {
                    memset(pixels, 0, size.convert())
                    CVPixelBufferRelease(buffer)
                }
            }
        } finally {
            if (!handed) {
                memset(pixels, 0, size.convert())
                free(pixels)
            }
        }
    }

    /** Vision's document segmentation (iOS 15 and up): the most likely sheet of paper in view. */
    private fun segment(buffer: platform.CoreVideo.CVPixelBufferRef, w: Int, h: Int): CornerModel.Guess? {
        val request = VNDetectDocumentSegmentationRequest()
        val handler = VNImageRequestHandler(cVPixelBuffer = buffer, options = emptyMap<Any?, Any?>())
        if (!handler.performRequests(listOf(request), null)) return null
        val best = request.results?.filterIsInstance<VNRectangleObservation>()?.maxByOrNull { it.confidence } ?: return null
        return corners(best, w, h)
    }

    /** Vision's rectangle finder, for a photo where segmentation saw nothing: any four-sided shape that fills enough. */
    private fun rectangle(buffer: platform.CoreVideo.CVPixelBufferRef, w: Int, h: Int): CornerModel.Guess? {
        val request = VNDetectRectanglesRequest().apply {
            maximumObservations = 1u
            minimumSize = 0.2f
            minimumConfidence = 0.5f
            quadratureTolerance = 30f
            minimumAspectRatio = 0.2f
        }
        val handler = VNImageRequestHandler(cVPixelBuffer = buffer, options = emptyMap<Any?, Any?>())
        if (!handler.performRequests(listOf(request), null)) return null
        val best = request.results?.filterIsInstance<VNRectangleObservation>()?.maxByOrNull { it.confidence } ?: return null
        // A rectangle with no page behind it is less sure than a segmented sheet.
        return corners(best, w, h)?.let { CornerModel.Guess(it.corners, it.confidence * 0.8f) }
    }

    /** Vision's corners (0..1, origin bottom left) in the copy's pixels (origin top left), in reading order. */
    private fun corners(o: VNRectangleObservation, w: Int, h: Int): CornerModel.Guess? {
        val points = listOf(o.topLeft, o.topRight, o.bottomRight, o.bottomLeft).map { p ->
            p.useContents { ScanPoint((x * w).toFloat(), ((1.0 - y) * h).toFloat()) }
        }
        val ordered = ScanMath.order(points)
        val corners = ordered.toArray()
        if (corners.any { it.isNaN() }) return null
        return CornerModel.Guess(corners, o.confidence.coerceIn(0f, 1f))
    }

    private companion object {
        /** Vision looked and saw no page. */
        val NOTHING = CornerModel.Guess(FloatArray(8), 0f)

        /** Frees the copy once Core Video lets the buffer go; it was zeroed before. */
        val freePixels = staticCFunction { _: COpaquePointer?, base: COpaquePointer? -> free(base) }
    }
}
