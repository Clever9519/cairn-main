package com.cairnlabs.core.media

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.DoubleVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.interpretCPointer
import kotlinx.cinterop.plus
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFMutableDataRef
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberDoubleType
import platform.CoreFoundation.kCFNumberIntType
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGBitmapContextGetData
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextAddPath
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextFillPath
import platform.CoreGraphics.CGPathCreateWithRoundedRect
import platform.CoreGraphics.CGPathRelease
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGContextRef
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextRotateCTM
import platform.CoreGraphics.CGContextTranslateCTM
import platform.CoreGraphics.CGContextSetInterpolationQuality
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageCreateWithImageInRect
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.kCGInterpolationHigh
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrder32Big
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import kotlin.math.PI
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDictionary
import platform.Foundation.NSLocale
import platform.Foundation.NSMakeRange
import platform.Foundation.NSMutableData
import platform.Foundation.NSNumber
import platform.Foundation.dataWithBytesNoCopy
import platform.Foundation.resetBytesInRange
import platform.Foundation.timeIntervalSince1970
import platform.ImageIO.CGImageDestinationAddImage
import platform.ImageIO.CGImageDestinationCreateWithData
import platform.ImageIO.CGImageDestinationFinalize
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateImageAtIndex
import platform.ImageIO.CGImageSourceCreateThumbnailAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.ImageIO.CGImageSourceRef
import platform.ImageIO.kCGImageDestinationLossyCompressionQuality
import platform.ImageIO.kCGImagePropertyOrientation
import platform.ImageIO.kCGImageSourceCreateThumbnailFromImageAlways
import platform.ImageIO.kCGImageSourceCreateThumbnailWithTransform
import platform.ImageIO.kCGImageSourceShouldCache
import platform.ImageIO.kCGImageSourceShouldCacheImmediately
import platform.ImageIO.kCGImageSourceThumbnailMaxPixelSize
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time
import platform.posix.memcpy
import platform.posix.memset

/**
 * Pictures on iPhone (P33.6), with Apple's ImageIO, as `AndroidThumbnails` and `AndroidPhotos` do with Android's
 * decoders: the import's square thumbnail and details, and a picture decoded for the grid or the viewer.
 *
 * - **Everything is in memory.** The bytes are read in place (pinned, never copied by us); the decoded pixels are
 *   drawn straight into the Skia bitmap's own memory, which [erase] zeroes. What ImageIO copies into its own memory, and the copy Skia may make of a bitmap
 *   it draws, cannot be wiped by the app (spec §6.4), as on Android.
 * - **The picture's orientation is applied** (`kCGImageSourceCreateThumbnailWithTransform`), so the details' width
 *   and height are after rotation, as the manifest wants.
 * - **GPS is never read** (spec §6.3): only the size, the orientation and the EXIF capture time are.
 *
 * Any thread: ImageIO and Core Graphics bitmap contexts are safe off the main thread.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal object IosImages {

    /** What the picture says about itself: its size after rotation, and when it was taken (0: unknown). */
    class Facts(val width: Int, val height: Int, val createdAt: Long)

    /** The import's thumbnail and details for the picture in [bytes] (ImportSource.thumbnail); null if ImageIO cannot read it. */
    fun thumbnail(bytes: ByteArray): MadeThumbnail? = withSource(bytes) { source ->
        val facts = facts(source) ?: return@withSource null
        val longEdge = if (facts.width > 0 && facts.height > 0) {
            ThumbnailFit.decodeSize(facts.width, facts.height).let { (w, h) -> maxOf(w, h) }
        } else {
            ThumbnailFit.EDGE
        }
        val jpeg = orientedImage(source, longEdge)?.let { image ->
            try {
                squareJpeg(image)
            } finally {
                CGImageRelease(image)
            }
        }
        MadeThumbnail(jpeg, MediaDetails(facts.width.toLong(), facts.height.toLong(), durationMs = 0, createdAt = facts.createdAt))
    }

    /**
     * The picture in [bytes] decoded to fit [longEdge] (never enlarged), rotation applied, as a Skia bitmap whose
     * pixels can be erased (`Bitmap.erase`). Null if it does not decode.
     */
    fun decode(bytes: ByteArray, longEdge: Int): Bitmap? = withSource(bytes) { source ->
        val image = orientedImage(source, longEdge.coerceAtLeast(1)) ?: return@withSource null
        try {
            toSkia(image)
        } finally {
            CGImageRelease(image)
        }
    }

    /**
     * Smart features' reading (colours): the picture in [bytes] fitted to [maxSide] (never enlarged), rotation applied,
     * as 0xAARRGGBB pixels. One decode by ImageIO, drawn into a buffer Core Graphics owns, copied out and zeroed: in
     * memory only, never a file (rule 6 on iPhone). The caller wipes the result. Null if it does not decode.
     */
    fun argb(bytes: ByteArray, maxSide: Int): com.cairnlabs.core.scan.ScanArgb? = withSource(bytes) { source ->
        val image = orientedImage(source, maxSide.coerceAtLeast(1)) ?: return@withSource null
        try {
            val width = CGImageGetWidth(image).toInt()
            val height = CGImageGetHeight(image).toInt()
            if (width <= 0 || height <= 0) return@withSource null
            val rowBytes = width * 4
            drawn(width, height, rowBytes, premultipliedAlpha = true) { context ->
                val data = CGBitmapContextGetData(context) ?: return@drawn null
                // Cleared first: a picture with transparency must not count old memory.
                memset(data, 0, (rowBytes.toLong() * height).convert())
                CGContextDrawImage(context, CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()), image)
                val rgba = copyOut(data, rowBytes * height)
                try {
                    com.cairnlabs.core.smart.IosPixels.fromPremultipliedRgba(rgba, width, height, rowBytes)
                } finally {
                    rgba.fill(0)
                }
            }
        } finally {
            CGImageRelease(image)
        }
    }

    /**
     * P33.10: the picture in [bytes] decoded to fit [longEdge] (never enlarged), rotation applied, for SwiftUI: a
     * `UIImage` over pixels this app owns, so [ErasableImage.erase] can zero them when the vault locks or lets go of it,
     * as [erase] does for Skia. Null if it does not decode.
     */
    fun decodeUi(bytes: ByteArray, longEdge: Int): ErasableImage? = withSource(bytes) { source ->
        val image = orientedImage(source, longEdge.coerceAtLeast(1)) ?: return@withSource null
        try {
            ErasableImage.drawn(image)
        } finally {
            CGImageRelease(image)
        }
    }

    /**
     * Erases a bitmap that may still be on screen (as `AndroidThumbnails.erase`), then frees its memory [CLOSE_AFTER_MS]
     * later on the main thread, where it is drawn: Skia's memory is outside the Kotlin heap, so the garbage collector
     * alone would keep a viewer's ~50 MB photos far too long. By then the screen has moved on.
     */
    fun erase(bitmap: Bitmap) {
        runCatching { if (!bitmap.isClosed) bitmap.erase(0) }
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, CLOSE_AFTER_MS * NSEC_PER_MSEC.toLong()), dispatch_get_main_queue()) {
            runCatching { if (!bitmap.isClosed) bitmap.close() }
        }
    }

    private const val CLOSE_AFTER_MS = 2_000L

    // ---- ImageIO --------------------------------------------------------------------------

    /** Runs [block] with an image source reading [bytes] in place; the bytes stay pinned until it returns. */
    private fun <T> withSource(bytes: ByteArray, block: (CGImageSourceRef) -> T?): T? {
        if (bytes.isEmpty()) return null
        return autoreleasepool { bytes.usePinned { pin ->
            val data = NSData.dataWithBytesNoCopy(pin.addressOf(0), bytes.size.convert(), freeWhenDone = false)
            val cfData: CFDataRef? = CFBridgingRetain(data)?.reinterpret()
            try {
                // No cache of the full picture: only what is asked for below is decoded.
                val options = dictionary { put(kCGImageSourceShouldCache, kCFBooleanFalse) }
                val source = CGImageSourceCreateWithData(cfData, options)
                options?.let(::CFRelease)
                if (source == null) {
                    null
                } else {
                    try {
                        block(source)
                    } finally {
                        CFRelease(source)
                    }
                }
            } finally {
                cfData?.let(::CFRelease)
            }
        } }
    }

    /** The first picture's size after rotation, and its EXIF capture time. Null if ImageIO cannot read its header. */
    private fun facts(source: CGImageSourceRef): Facts? {
        val properties = CGImageSourceCopyPropertiesAtIndex(source, 0u, null) ?: return null
        val dict = CFBridgingRelease(properties) as? NSDictionary ?: return null
        val width = (dict.objectForKey("PixelWidth") as? NSNumber)?.intValue ?: 0
        val height = (dict.objectForKey("PixelHeight") as? NSNumber)?.intValue ?: 0
        val orientation = (dict.objectForKey("Orientation") as? NSNumber)?.intValue ?: 1
        val exif = dict.objectForKey("{Exif}") as? NSDictionary
        val createdAt = exifTime(exif?.objectForKey("DateTimeOriginal") as? String, exif?.objectForKey("OffsetTimeOriginal") as? String)
        // EXIF orientations 5 to 8 turn the picture a quarter: its width and height swap.
        val turned = orientation in 5..8
        return Facts(if (turned) height else width, if (turned) width else height, createdAt)
    }

    /** The first picture, rotated upright and scaled to fit [maxPixels] on its longer side, decoded now. */
    private fun orientedImage(source: CGImageSourceRef, maxPixels: Int): CGImageRef? {
        val options = dictionary {
            put(kCGImageSourceCreateThumbnailFromImageAlways, kCFBooleanTrue)
            put(kCGImageSourceCreateThumbnailWithTransform, kCFBooleanTrue)
            put(kCGImageSourceShouldCacheImmediately, kCFBooleanTrue)
            putInt(kCGImageSourceThumbnailMaxPixelSize, maxPixels)
        }
        return try {
            CGImageSourceCreateThumbnailAtIndex(source, 0u, options)
        } finally {
            options?.let(::CFRelease)
        }
    }

    /**
     * P33.11: the first picture in [bytes], rotated upright and scaled to fit [maxSide] (never enlarged), handed to
     * [block] while it lives; null if it does not decode. The image is released after [block] returns.
     */
    fun <T> oriented(bytes: ByteArray, maxSide: Int, block: (CGImageRef) -> T?): T? = withSource(bytes) { source ->
        val image = orientedImage(source, maxSide.coerceAtLeast(1)) ?: return@withSource null
        try {
            block(image)
        } finally {
            CGImageRelease(image)
        }
    }

    /** P33.11: the EXIF orientation (1 to 8) of the picture in [bytes]; 1 when it has none or cannot be read. */
    fun exifOrientation(bytes: ByteArray): Int = withSource(bytes) { source ->
        val properties = CGImageSourceCopyPropertiesAtIndex(source, 0u, null) ?: return@withSource null
        val dict = CFBridgingRelease(properties) as? NSDictionary ?: return@withSource null
        (dict.objectForKey("Orientation") as? NSNumber)?.intValue
    }?.takeIf { it in 1..8 } ?: 1

    /** P33.11: the first picture in [bytes] as stored (not turned, full size), handed to [block] while it lives. */
    fun <T> stored(bytes: ByteArray, block: (CGImageRef) -> T?): T? = withSource(bytes) { source ->
        val options = dictionary { put(kCGImageSourceShouldCache, kCFBooleanFalse) }
        val image = try {
            CGImageSourceCreateImageAtIndex(source, 0u, options)
        } finally {
            options?.let(::CFRelease)
        } ?: return@withSource null
        try {
            block(image)
        } finally {
            CGImageRelease(image)
        }
    }

    /** EXIF `DateTimeOriginal`, with `OffsetTimeOriginal` if present, else the phone's time zone (as on Android). */
    private fun exifTime(text: String?, offset: String?): Long {
        if (text.isNullOrBlank()) return 0
        val formatter = NSDateFormatter()
        formatter.locale = NSLocale(localeIdentifier = "en_US_POSIX")
        formatter.dateFormat = if (offset != null) "yyyy:MM:dd HH:mm:ssXXX" else "yyyy:MM:dd HH:mm:ss"
        val date = formatter.dateFromString(text + (offset ?: "")) ?: return 0
        return (date.timeIntervalSince1970 * 1000.0).toLong()
    }

    // ---- Pixels ---------------------------------------------------------------------------

    /**
     * [image] drawn straight into the pixels of a new Skia bitmap: no buffer of Core Graphics' own and no copy in the
     * Kotlin heap. The pixels used to go through a Kotlin array copied byte by byte (`readBytes`), which in a Debug
     * build took seconds for a 12 MP photo, so the viewer showed its square thumbnail long before the photo (iPhone 12,
     * builds 5 and 6). Immutable once drawn, so Skia draws these pixels in place; [erase] still zeroes them.
     */
    fun toSkia(image: CGImageRef): Bitmap? {
        val width = CGImageGetWidth(image).toInt()
        val height = CGImageGetHeight(image).toInt()
        if (width <= 0 || height <= 0) return null
        val bitmap = Bitmap()
        val drawn = try {
            bitmap.allocPixels(ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.PREMUL)) && drawInto(bitmap, image, width, height)
        } catch (e: Throwable) {
            false
        }
        if (!drawn) {
            bitmap.close()
            return null
        }
        bitmap.setImmutable()
        return bitmap
    }

    /**
     * The People page's face picture (2026-12-25): [argb] ([size] × [size], 0xAARRGGBB, opaque) as a Skia bitmap that
     * [erase] can zero, copied row by row through one RGBA row that is zeroed after. Null if it cannot be made.
     */
    fun fromArgb(argb: IntArray, size: Int): Bitmap? {
        if (size <= 0 || argb.size != size * size) return null
        val bitmap = Bitmap()
        val made = try {
            bitmap.allocPixels(ImageInfo(size, size, ColorType.RGBA_8888, ColorAlphaType.PREMUL)) && fillRows(bitmap, argb, size)
        } catch (e: Throwable) {
            false
        }
        if (!made) {
            bitmap.close()
            return null
        }
        bitmap.setImmutable()
        return bitmap
    }

    private fun fillRows(bitmap: Bitmap, argb: IntArray, size: Int): Boolean {
        val pixmap = bitmap.peekPixels() ?: return false
        val row = ByteArray(size * 4)
        try {
            val pixels = interpretCPointer<ByteVar>(pixmap.addr) ?: return false
            val rowBytes = bitmap.rowBytes
            for (y in 0 until size) {
                for (x in 0 until size) {
                    val p = argb[y * size + x]
                    row[x * 4] = (p shr 16).toByte()
                    row[x * 4 + 1] = (p shr 8).toByte()
                    row[x * 4 + 2] = p.toByte()
                    row[x * 4 + 3] = 0xFF.toByte()
                }
                row.usePinned { memcpy(pixels + y * rowBytes, it.addressOf(0), row.size.convert()) }
            }
            return true
        } finally {
            row.fill(0)
            pixmap.close()
        }
    }

    /** Draws [image] over [bitmap]'s pixels, cleared first (a picture with transparency must not show old memory). */
    private fun drawInto(bitmap: Bitmap, image: CGImageRef, width: Int, height: Int): Boolean {
        bitmap.erase(0)
        val pixmap = bitmap.peekPixels() ?: return false
        try {
            val pixels = interpretCPointer<ByteVar>(pixmap.addr) ?: return false
            val space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB) ?: return false
            val context = CGBitmapContextCreate(
                pixels, width.convert(), height.convert(), 8u, bitmap.rowBytes.convert(), space,
                CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big,
            )
            CGColorSpaceRelease(space)
            context ?: return false
            try {
                CGContextDrawImage(context, CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()), image)
            } finally {
                CGContextRelease(context)
            }
            return true
        } finally {
            pixmap.close()
        }
    }

    /** The most pixels an edit decodes at once (48 MP): beyond, the editor says the photo is too large. */
    const val EDIT_MAX_PIXELS = 48L * 1000 * 1000

    /**
     * P33.10b: the edited JPEG of the photo in [bytes] (P16.7's renderer on iPhone): decoded whole and upright, cut to
     * [crop] (fractions of the upright picture), turned [rotation] clockwise, [covers] (measured on that result) written
     * over its pixels, encoded as a new JPEG with no metadata at all, and its square thumbnail, both from the covered
     * pixels. Every buffer Core Graphics drew into is zeroed after. Null if it cannot be made;
     * throws [com.cairnlabs.core.edit.EditRefusedException] when it is too large.
     */
    fun edit(
        bytes: ByteArray,
        crop: com.cairnlabs.core.edit.NormRect,
        rotation: Int,
        covers: List<com.cairnlabs.core.edit.Cover> = emptyList(),
    ): com.cairnlabs.core.edit.EditedPhoto? = withSource(bytes) { source ->
        val facts = facts(source) ?: return@withSource null
        if (facts.width <= 0 || facts.height <= 0) return@withSource null
        if (facts.width.toLong() * facts.height > EDIT_MAX_PIXELS) {
            throw com.cairnlabs.core.edit.EditRefusedException("This photo is too large to edit on this phone.")
        }
        val upright = orientedImage(source, maxOf(facts.width, facts.height)) ?: return@withSource null
        try {
            val w = CGImageGetWidth(upright).toInt()
            val h = CGImageGetHeight(upright).toInt()
            val px = com.cairnlabs.core.edit.CropMath.toPixels(crop, w, h)
            val cut = CGImageCreateWithImageInRect(
                upright,
                CGRectMake(px.left.toDouble(), px.top.toDouble(), px.width.toDouble(), px.height.toDouble()),
            ) ?: return@withSource null
            try {
                val turn = ((rotation % 360) + 360) % 360
                val outW = if (turn % 180 == 0) px.width else px.height
                val outH = if (turn % 180 == 0) px.height else px.width
                drawn(outW, outH, outW * 4, premultipliedAlpha = false) { context ->
                    CGContextSetInterpolationQuality(context, kCGInterpolationHigh)
                    // Core Graphics counts up from the bottom: a clockwise turn on screen is a negative angle here.
                    when (turn) {
                        90 -> { CGContextTranslateCTM(context, 0.0, outH.toDouble()); CGContextRotateCTM(context, -PI / 2) }
                        180 -> { CGContextTranslateCTM(context, outW.toDouble(), outH.toDouble()); CGContextRotateCTM(context, PI) }
                        270 -> { CGContextTranslateCTM(context, outW.toDouble(), 0.0); CGContextRotateCTM(context, PI / 2) }
                        else -> {}
                    }
                    CGContextDrawImage(context, CGRectMake(0.0, 0.0, px.width.toDouble(), px.height.toDouble()), cut)
                    // Into the drawn pixels, before the image and its thumbnail are made of them.
                    if (covers.isNotEmpty()) cover(context, outW, outH, covers)
                    val result = CGBitmapContextCreateImage(context) ?: return@drawn null
                    try {
                        val jpeg = encodeJpeg(result, EDIT_QUALITY) ?: return@drawn null
                        com.cairnlabs.core.edit.EditedPhoto(jpeg, squareJpeg(result), outW, outH)
                    } finally {
                        CGImageRelease(result)
                    }
                }
            } finally {
                CGImageRelease(cut)
            }
        } finally {
            CGImageRelease(upright)
        }
    }

    private const val EDIT_QUALITY = 92

    /**
     * [covers] written over [context]'s pixels ([drawn]'s: [width] x 4 bytes a row, the picture's top row first).
     * Throws if the pixels cannot be reached, so a photo is never stored without its covers.
     */
    private fun cover(context: CGContextRef, width: Int, height: Int, covers: List<com.cairnlabs.core.edit.Cover>) {
        val pixels: CPointer<ByteVar> = checkNotNull(CGBitmapContextGetData(context)) { "no pixels" }.reinterpret()
        val rowBytes = width * 4
        fun rowAt(rect: com.cairnlabs.core.edit.PixelRect, row: Int) = pixels + (rect.top + row) * rowBytes + rect.left * 4
        com.cairnlabs.core.edit.CoverPixels.draw(
            covers, width, height,
            read = { rect ->
                val box = ByteArray(rect.width * rect.height * 4)
                box.usePinned { pin ->
                    for (row in 0 until rect.height) memcpy(pin.addressOf(row * rect.width * 4), rowAt(rect, row), (rect.width * 4).convert())
                }
                box
            },
            write = { rect, box ->
                box.usePinned { pin ->
                    for (row in 0 until rect.height) memcpy(rowAt(rect, row), pin.addressOf(row * rect.width * 4), (rect.width * 4).convert())
                }
            },
        )
    }

    /** P33.10b: a video's first frame as the import's square thumbnail JPEG ([squareJpeg]); the caller wipes it. */
    fun squareThumbnail(image: CGImageRef): ByteArray? = squareJpeg(image)

    /**
     * A centre square of [image], scaled and encoded as a JPEG that fits one thumbnail container ([ThumbnailFit]).
     * Null if it cannot be made.
     */
    private fun squareJpeg(image: CGImageRef): ByteArray? {
        val width = CGImageGetWidth(image).toInt()
        val height = CGImageGetHeight(image).toInt()
        val side = minOf(width, height)
        if (side <= 0) return null
        val square = CGImageCreateWithImageInRect(
            image,
            CGRectMake(((width - side) / 2).toDouble(), ((height - side) / 2).toDouble(), side.toDouble(), side.toDouble()),
        ) ?: return null
        return try {
            runCatching {
                ThumbnailFit.fit { edge, quality ->
                    checkNotNull(jpeg(square, minOf(edge, side), quality)) { "the thumbnail could not be encoded" }
                }
            }.getOrNull()
        } finally {
            CGImageRelease(square)
        }
    }

    /** [square] scaled to [edge] × [edge] and encoded as a JPEG at [quality] (0 to 100), with no metadata. */
    private fun jpeg(square: CGImageRef, edge: Int, quality: Int): ByteArray? =
        drawn(edge, edge, edge * 4, premultipliedAlpha = false) { context ->
            CGContextSetInterpolationQuality(context, kCGInterpolationHigh)
            CGContextDrawImage(context, CGRectMake(0.0, 0.0, edge.toDouble(), edge.toDouble()), square)
            val scaled = CGBitmapContextCreateImage(context) ?: return@drawn null
            try {
                encodeJpeg(scaled, quality)
            } finally {
                CGImageRelease(scaled)
            }
        }

    /** [image] as a JPEG at [quality] (0 to 100), with no metadata; ImageIO's own buffer is zeroed after. The caller wipes it. */
    fun encodeJpeg(image: CGImageRef, quality: Int, orientation: Int = 0): ByteArray? {
        val data = NSMutableData()
        val cfData: CFMutableDataRef? = CFBridgingRetain(data)?.reinterpret()
        val type: CFStringRef? = CFBridgingRetain(JPEG_TYPE)?.reinterpret()
        try {
            val destination = CGImageDestinationCreateWithData(cfData, type, 1u, null) ?: return null
            try {
                val options = dictionary {
                    putDouble(kCGImageDestinationLossyCompressionQuality, quality / 100.0)
                    // P33.11: a cut camera photo keeps its EXIF turn (1 to 8); nothing else is written.
                    if (orientation in 1..8) putInt(kCGImagePropertyOrientation, orientation)
                }
                CGImageDestinationAddImage(destination, image, options)
                options?.let(::CFRelease)
                if (!CGImageDestinationFinalize(destination)) return null
            } finally {
                CFRelease(destination)
            }
            val length = data.length.toInt()
            if (length <= 0) return null
            return data.bytes?.let { copyOut(it, length) }
        } finally {
            // The encoded thumbnail is plaintext: the copy above is the caller's to wipe; this one is zeroed here.
            if (data.length > 0u) data.resetBytesInRange(NSMakeRange(0u, data.length))
            type?.let(::CFRelease)
            cfData?.let(::CFRelease)
        }
    }

    /**
     * A [width] × [height] RGBA bitmap context whose buffer Core Graphics owns, handed to [draw]; afterwards the buffer
     * is zeroed and the context released.
     */
    private fun <T> drawn(width: Int, height: Int, rowBytes: Int, premultipliedAlpha: Boolean, draw: (CGContextRef) -> T?): T? {
        val space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB) ?: return null
        val alpha = if (premultipliedAlpha) CGImageAlphaInfo.kCGImageAlphaPremultipliedLast else CGImageAlphaInfo.kCGImageAlphaNoneSkipLast
        val context = CGBitmapContextCreate(null, width.convert(), height.convert(), 8u, rowBytes.convert(), space, alpha.value or kCGBitmapByteOrder32Big)
        CGColorSpaceRelease(space)
        context ?: return null
        try {
            return draw(context)
        } finally {
            CGBitmapContextGetData(context)?.let { memset(it, 0, (rowBytes.toLong() * height).convert()) }
            CGContextRelease(context)
        }
    }

    /**
     * P33.12: a recording's thumbnail (VAULT_FORMAT §4), as `AndroidWaveform`: its loudness as white bars on black, 480 × 120.
     * Null if there is nothing to draw. The caller wipes it.
     */
    fun waveformJpeg(levels: FloatArray): ByteArray? {
        if (levels.isEmpty()) return null
        val bars = com.cairnlabs.core.audio.WaveformBars.of(levels)
        val width = 480
        val height = 120
        return drawn(width, height, width * 4, premultipliedAlpha = false) { context ->
            CGContextSetRGBFillColor(context, 0.0, 0.0, 0.0, 1.0)
            CGContextFillRect(context, CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()))
            CGContextSetRGBFillColor(context, 1.0, 1.0, 1.0, 1.0)
            val slot = width.toDouble() / bars.size
            val wide = slot * 0.6
            for ((i, level) in bars.withIndex()) {
                val tall = maxOf(wide, level * height * 0.9)
                val path = CGPathCreateWithRoundedRect(CGRectMake(i * slot + (slot - wide) / 2, (height - tall) / 2, wide, tall), wide / 2, wide / 2, null)
                CGContextAddPath(context, path)
                CGContextFillPath(context)
                CGPathRelease(path)
            }
            val image = CGBitmapContextCreateImage(context) ?: return@drawn null
            try {
                encodeJpeg(image, 85)
            } finally {
                CGImageRelease(image)
            }
        }
    }

    /**
     * A plain [width] × [height] JPEG made in memory, for the debug check's timing of [decode] (Codemagic's simulator
     * run): no photo of the owner's is read. Null if it cannot be made.
     */
    fun sampleJpeg(width: Int, height: Int): ByteArray? =
        drawn(width, height, width * 4, premultipliedAlpha = false) { context ->
            CGContextSetRGBFillColor(context, 0.2, 0.5, 0.8, 1.0)
            CGContextFillRect(context, CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()))
            CGContextSetRGBFillColor(context, 0.9, 0.7, 0.1, 1.0)
            CGContextFillRect(context, CGRectMake(width / 4.0, height / 4.0, width / 2.0, height / 2.0))
            val image = CGBitmapContextCreateImage(context) ?: return@drawn null
            try {
                encodeJpeg(image, 90)
            } finally {
                CGImageRelease(image)
            }
        }

    /**
     * [length] bytes at [from] in a new array, with one `memcpy`. Kotlin's `readBytes` copies byte by byte, which in a
     * Debug build is very slow for a photo-sized buffer.
     */
    fun copyOut(from: COpaquePointer, length: Int): ByteArray {
        val out = ByteArray(length)
        if (length > 0) out.usePinned { memcpy(it.addressOf(0), from, length.convert()) }
        return out
    }

    // ---- Core Foundation dictionaries -------------------------------------------------------

    private class DictionaryBuilder(val dict: CFMutableDictionaryRef) {
        fun put(key: CFStringRef?, value: CFTypeRef?) {
            if (key != null && value != null) CFDictionarySetValue(dict, key, value)
        }

        fun putInt(key: CFStringRef?, value: Int) = memScoped {
            val n = alloc<IntVar>().apply { this.value = value }
            val number = CFNumberCreate(null, kCFNumberIntType, n.ptr) ?: return@memScoped
            put(key, number)
            CFRelease(number)
        }

        fun putDouble(key: CFStringRef?, value: Double) = memScoped {
            val n = alloc<DoubleVar>().apply { this.value = value }
            val number = CFNumberCreate(null, kCFNumberDoubleType, n.ptr) ?: return@memScoped
            put(key, number)
            CFRelease(number)
        }
    }

    /** A Core Foundation dictionary the caller releases; null if it could not be made. */
    private fun dictionary(fill: DictionaryBuilder.() -> Unit): CFDictionaryRef? {
        val dict = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr) ?: return null
        DictionaryBuilder(dict).fill()
        return dict
    }

    private const val JPEG_TYPE = "public.jpeg"
}
