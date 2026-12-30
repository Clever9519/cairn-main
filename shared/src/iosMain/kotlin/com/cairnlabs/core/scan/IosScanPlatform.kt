package com.cairnlabs.core.scan

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.media.IosImages
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import org.jetbrains.skia.Bitmap
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorRenderingIntent
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextSetInterpolationQuality
import platform.CoreGraphics.CGDataProviderCreateWithData
import platform.CoreGraphics.CGDataProviderRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageCreate
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrder32Little
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.CoreGraphics.kCGInterpolationHigh
import platform.UIKit.UIImage
import platform.posix.free
import platform.posix.malloc
import platform.posix.memcpy
import platform.posix.memset
import platform.zlib.Z_OK
import platform.zlib.compress2
import platform.zlib.compressBound
import platform.zlib.crc32
import platform.zlib.uLongfVar

/** Opaque 0xAARRGGBB ints, as Core Graphics reads them on an iPhone: B, G, R, A in memory, alpha ignored. */
@OptIn(ExperimentalForeignApi::class)
private val ARGB_INFO: UInt = CGImageAlphaInfo.kCGImageAlphaNoneSkipFirst.value or kCGBitmapByteOrder32Little

/**
 * P33.11: a page picture on iPhone, over pixels this app owns (`malloc`, 0xAARRGGBB ints as Core Graphics reads them),
 * never Core Graphics' own. [wipe] zeroes them at once; the memory is freed when the last `UIImage` and `CGImage` over
 * it are gone (the data provider's release callback), so a SwiftUI view still drawing it draws black, never freed
 * memory. After [wipe] every use gives up ([argb] is null), as the scanner expects of a wiped page.
 */
@OptIn(ExperimentalForeignApi::class)
class IosScanImage private constructor(
    override val width: Int,
    override val height: Int,
    private val pixels: CPointer<ByteVar>,
    /** For SwiftUI (`Image(uiImage:)`); shares the pixels, so it is black after [wipe]. */
    val image: UIImage,
) : ScanImage {
    @kotlin.concurrent.Volatile
    private var wiped = false

    /** The Compose copy, made only if a Compose screen draws this page (the Compose scanner, not the iPhone's own). */
    private var skia: Bitmap? = null

    private val byteSize: Long get() = width.toLong() * height * 4

    val isWiped: Boolean get() = wiped

    /** A copy of the pixels as 0xAARRGGBB ints, which the caller zeroes; null once wiped. */
    fun argb(): IntArray? {
        if (wiped) return null
        val out = IntArray(width * height)
        out.usePinned { memcpy(it.addressOf(0), pixels, byteSize.convert()) }
        if (wiped) {
            out.fill(0)
            return null
        }
        return out
    }

    /** The picture's `CGImage`, while it is not wiped. */
    val cgImage: CGImageRef? get() = if (wiped) null else image.CGImage

    override fun toImageBitmap(): ImageBitmap {
        val made = skia ?: (if (wiped) null else image.CGImage?.let(IosImages::toSkia))?.also { skia = it }
        return (made ?: Bitmap().apply { allocN32Pixels(1, 1) }).asComposeImageBitmap()
    }

    override fun wipe() {
        if (wiped) return
        wiped = true
        memset(pixels, 0, byteSize.convert())
        skia?.let(IosImages::erase)
        skia = null
    }

    companion object {
        private val release = staticCFunction { _: COpaquePointer?, data: COpaquePointer?, _: ULong -> free(data) }

        /** [px] (0xAARRGGBB, [w] x [h]) copied into a new picture; [px] is the caller's to zero. Null if it cannot be made. */
        fun fromArgb(px: IntArray, w: Int, h: Int): IosScanImage? {
            if (w <= 0 || h <= 0 || px.size < w * h) return null
            return make(w, h) { pixels -> px.usePinned { memcpy(pixels, it.addressOf(0), (w.toLong() * h * 4).convert()) }; true }
        }

        /** [image] drawn into a new picture of [w] x [h] (scaled, high quality). Null if it cannot be made. */
        fun drawn(image: CGImageRef, w: Int, h: Int): IosScanImage? = make(w, h) { pixels ->
            val space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB) ?: return@make false
            try {
                val context = CGBitmapContextCreate(pixels, w.convert(), h.convert(), 8u, (w * 4).convert(), space, ARGB_INFO)
                    ?: return@make false
                try {
                    CGContextSetInterpolationQuality(context, kCGInterpolationHigh)
                    CGContextDrawImage(context, CGRectMake(0.0, 0.0, w.toDouble(), h.toDouble()), image)
                } finally {
                    CGContextRelease(context)
                }
                true
            } finally {
                CGColorSpaceRelease(space)
            }
        }

        private fun make(w: Int, h: Int, fill: (CPointer<ByteVar>) -> Boolean): IosScanImage? {
            val size = w.toLong() * h * 4
            val pixels = malloc(size.convert())?.reinterpret<ByteVar>() ?: return null
            memset(pixels, 0, size.convert())
            if (!runCatching { fill(pixels) }.getOrDefault(false)) {
                memset(pixels, 0, size.convert())
                free(pixels)
                return null
            }
            val space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB)
            if (space == null) {
                memset(pixels, 0, size.convert())
                free(pixels)
                return null
            }
            try {
                // From here the provider owns the pixels: its callback frees them.
                val provider = CGDataProviderCreateWithData(null, pixels, size.convert(), release)
                if (provider == null) {
                    memset(pixels, 0, size.convert())
                    free(pixels)
                    return null
                }
                var image: CGImageRef? = null
                val made = try {
                    CGImageCreate(
                        w.convert(), h.convert(), 8u, 32u, (w * 4).convert(), space, ARGB_INFO, provider, null, false,
                        CGColorRenderingIntent.kCGRenderingIntentDefault,
                    )
                        .also { image = it }
                } finally {
                    // Without an image the provider is the pixels' last owner and frees them: zeroed first.
                    if (image == null) memset(pixels, 0, size.convert())
                    CGDataProviderRelease(provider)
                }
                if (made == null) {
                    return null
                }
                return try {
                    IosScanImage(w, h, pixels, UIImage(cGImage = made))
                } finally {
                    CGImageRelease(made)
                }
            } finally {
                CGColorSpaceRelease(space)
            }
        }
    }
}

/**
 * P33.11: the scanner's work on iPhone, all in memory, no library and no file, as `AndroidScanPlatform` does it:
 *
 * - **Decoding:** ImageIO, upright (EXIF orientation applied) and scaled to [ScanMath.HIGH_SIDE] on the long side.
 * - **The sheet:** [ScanWarp.perspective] (pure Kotlin, bilinear) maps the four corners onto a page of the sheet's own
 *   shape; then, as on Android, the edge trim and border clean unless the page is an ID card sheet ([flat]), the look
 *   ([ScanFilters]) and the marks ([PageMarks]). Every pixel array is zeroed after.
 * - **The PDF:** the shared [ScanPdfWriter], one page at a time: a JPEG from ImageIO, or for B&W an 8-bit grey PNG
 *   ([IosScanPng], zlib from iOS), never re-encoded.
 * - **Corners:** Android's corner model through Core ML ([CoreMlCorners], P33.23), else Apple's Vision ([VisionCorners]).
 */
@OptIn(ExperimentalForeignApi::class)
class IosScanPlatform : ScanPlatform {

    override fun openCornerNet(): CornerNet = CoreMlCorners.open() ?: VisionCorners()

    override fun decodeJpeg(jpeg: ByteArray): ScanImage? = try {
        decode(jpeg, ScanMath.HIGH_SIDE)
    } finally {
        VaultCrypto.wipe(jpeg)
    }

    override fun decodePhoto(vault: UnlockedVaultV2, item: ItemV2): ScanImage? {
        if (item.mediaType != ItemV2.MEDIA_PHOTO || item.plaintextSize > MAX_BYTES) return null
        val bytes = runCatching { com.cairnlabs.core.media.decryptWhole(vault, item) }.getOrNull() ?: return null
        return try {
            decode(bytes, ScanMath.HIGH_SIDE)
        } finally {
            VaultCrypto.wipe(bytes)
        }
    }

    private fun decode(bytes: ByteArray, maxSide: Int): IosScanImage? = IosImages.oriented(bytes, maxSide) { image ->
        val w = CGImageGetWidth(image).toInt()
        val h = CGImageGetHeight(image).toInt()
        val (fw, fh) = ScanMath.fit(w, h, maxSide)
        IosScanImage.drawn(image, fw, fh)
    }

    override fun thumbnail(image: ScanImage, maxSide: Int): ScanImage? {
        val source = (image as? IosScanImage)?.cgImage ?: return null
        val (w, h) = ScanMath.fit(image.width, image.height, maxSide)
        return IosScanImage.drawn(source, w, h)
    }

    override fun pixels(image: ScanImage, maxSide: Int): ScanArgb? {
        val source = image as? IosScanImage ?: return null
        val (w, h) = ScanMath.fit(source.width, source.height, maxSide)
        if (w == source.width && h == source.height) return source.argb()?.let { ScanArgb(it, w, h) }
        val small = source.cgImage?.let { IosScanImage.drawn(it, w, h) } ?: return null
        return try {
            small.argb()?.let { ScanArgb(it, w, h) }
        } finally {
            small.wipe()
        }
    }

    override fun render(image: ScanImage, quad: ScanQuad, cleanUp: CleanUp, longSide: Int, marks: List<PageMark>, flat: Boolean): ScanImage? {
        val page = renderArgb(image, quad, cleanUp, longSide, marks, flat) ?: return null
        return try {
            IosScanImage.fromArgb(page.px, page.width, page.height)
        } finally {
            page.wipe()
        }
    }

    /** The page drawn as Android draws it, as pixels the caller zeroes; null if the picture is gone or too large. */
    private fun renderArgb(image: ScanImage, quad: ScanQuad, cleanUp: CleanUp, longSide: Int, marks: List<PageMark>, flat: Boolean): ScanArgb? {
        val source = image as? IosScanImage ?: return null
        val (w, h) = ScanMath.outputSize(quad, longSide)
        if (w <= 0 || h <= 0) return null
        val src = source.argb() ?: return null
        val out = try {
            ScanWarp.perspective(src, source.width, source.height, quad.normalised(source.width, source.height), w, h)
        } catch (_: Throwable) {
            return null
        } finally {
            src.fill(0)
        }
        try {
            if (!flat) {
                ScanRender.trimEdges(out, w, h)
                ScanRender.cleanBorder(out, w, h)
            }
            ScanFilters.apply(cleanUp, out, w, h)
            if (marks.isNotEmpty()) PageMarks.draw(ScanArgb(out, w, h), marks)
            return ScanArgb(out, w, h)
        } catch (t: Throwable) {
            out.fill(0)
            return null
        }
    }

    override fun writePdf(
        pages: List<ScanPageSpec>,
        longSide: Int,
        sink: ByteSink,
        jpegQuality: Int,
        watermark: String?,
        stopped: () -> Boolean,
    ): Boolean {
        if (pages.isEmpty()) return false
        return try {
            val writer = ScanPdfWriter(sink, pages.size, watermark)
            writer.begin()
            for (spec in pages) {
                if (stopped()) return false
                val page = renderArgb(spec.image, spec.quad, spec.cleanUp, longSide, spec.marks, spec.flat) ?: return false
                var encoded: ScanPdfImage? = null
                try {
                    encoded = encode(page, spec.cleanUp, jpegQuality) ?: return false
                    val (pageW, pageH) = pagePoints(page.width, page.height)
                    writer.addPage(encoded, pageW, pageH)
                } finally {
                    encoded?.data?.fill(0)
                    page.wipe()
                }
            }
            if (stopped()) return false
            writer.finish()
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** A rendered page as the PDF stores it; the caller wipes the result's data. */
    private fun encode(page: ScanArgb, cleanUp: CleanUp, jpegQuality: Int): ScanPdfImage? {
        if (cleanUp == CleanUp.BLACK_WHITE) {
            return IosScanPng.encode(page.px, page.width, page.height)?.let {
                ScanPdfImage(ScanPdfImage.Kind.GRAY8_PNG, page.width, page.height, it)
            }
        }
        val jpeg = jpeg(page, jpegQuality) ?: return null
        return ScanPdfImage(ScanPdfImage.Kind.JPEG_RGB, page.width, page.height, jpeg)
    }

    /** [page] as a JPEG with no metadata, through ImageIO; the caller wipes it. */
    private fun jpeg(page: ScanArgb, quality: Int): ByteArray? = withImage(page) { IosImages.encodeJpeg(it, quality) }

    /** A `CGImage` over [page]'s own pixels (no copy) for the length of [block]. */
    private fun <T> withImage(page: ScanArgb, block: (CGImageRef) -> T?): T? = page.px.usePinned { pinned ->
        val size = page.width.toLong() * page.height * 4
        val space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB) ?: return@usePinned null
        try {
            val provider = CGDataProviderCreateWithData(null, pinned.addressOf(0), size.convert(), null) ?: return@usePinned null
            val image = try {
                CGImageCreate(
                    page.width.convert(), page.height.convert(), 8u, 32u, (page.width * 4).convert(), space, ARGB_INFO, provider,
                    null, false, CGColorRenderingIntent.kCGRenderingIntentDefault,
                )
            } finally {
                CGDataProviderRelease(provider)
            } ?: return@usePinned null
            try {
                block(image)
            } finally {
                CGImageRelease(image)
            }
        } finally {
            CGColorSpaceRelease(space)
        }
    }

    override fun photo(page: ScanPageSpec, longSide: Int): ScanPhoto? {
        val out = renderArgb(page.image, page.quad, page.cleanUp, longSide, page.marks, page.flat) ?: return null
        try {
            val png = page.cleanUp == CleanUp.BLACK_WHITE
            val data = (if (png) IosScanPng.encode(out.px, out.width, out.height) else jpeg(out, PHOTO_QUALITY)) ?: return null
            val thumbnail = withImage(out) { IosImages.squareThumbnail(it) }
            return ScanPhoto(data, thumbnail, out.width.toLong(), out.height.toLong(), if (png) ScanModel.PNG_MIME else ScanModel.JPEG_MIME)
        } finally {
            out.wipe()
        }
    }

    override fun cardSheet(front: ScanPageSpec, back: ScanPageSpec): ScanImage? {
        val a = renderArgb(front.image, front.quad, front.cleanUp, CardSheet.HEIGHT, front.marks, front.flat) ?: return null
        val b = renderArgb(back.image, back.quad, back.cleanUp, CardSheet.HEIGHT, back.marks, back.flat)
        if (b == null) {
            a.wipe()
            return null
        }
        var sheet: ScanArgb? = null
        return try {
            sheet = CardSheet.combine(a, b)
            IosScanImage.fromArgb(sheet.px, sheet.width, sheet.height)
        } catch (_: Throwable) {
            null
        } finally {
            a.wipe()
            b.wipe()
            sheet?.wipe()
        }
    }

    /** A page's size in points: A4's long side (842) on the long side and the picture's own shape, as on Android. */
    internal fun pagePoints(width: Int, height: Int): Pair<Int, Int> {
        val long = maxOf(width, height).coerceAtLeast(1)
        val short = maxOf(1, kotlin.math.round(PAGE_LONG_PT.toFloat() * minOf(width, height) / long).toInt())
        return if (width > height) PAGE_LONG_PT to short else short to PAGE_LONG_PT
    }

    private companion object {
        /** The most an encoded vault photo may be to be decrypted here, as on Android. */
        const val MAX_BYTES = 128L shl 20
        const val PAGE_LONG_PT = 842
        const val PHOTO_QUALITY = 92
    }
}

/**
 * B&W pages as 8-bit grey PNG on iPhone (P34's `ScanPng`, which uses `java.util.zip`): the same one plain form (grey,
 * 8 bits, not interlaced, every row with the "Up" filter, one IDAT), so [ScanPdfWriter] can copy the rows into the PDF
 * ([ScanPdfImage.Kind.GRAY8_PNG]) and the same bytes can be saved as a photo. zlib is iOS's own. Every working buffer
 * is zeroed here; the caller wipes the PNG.
 */
@OptIn(ExperimentalForeignApi::class)
object IosScanPng {
    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    /** The brightness (the blue byte) of each 0xAARRGGBB pixel, which the B&W look leaves grey, as a PNG; null if it fails. */
    fun encode(px: IntArray, w: Int, h: Int): ByteArray? {
        if (w <= 0 || h <= 0 || px.size < w * h) return null
        val raw = ByteArray((w + 1) * h)
        val packed = ByteArray(compressBound(raw.size.convert()).toInt())
        try {
            for (y in 0 until h) {
                val o = y * (w + 1)
                raw[o] = 2
                for (x in 0 until w) {
                    val v = px[y * w + x] and 0xFF
                    val up = if (y == 0) 0 else px[(y - 1) * w + x] and 0xFF
                    raw[o + 1 + x] = (v - up).toByte()
                }
            }
            val length = memScoped {
                val outLength = alloc<uLongfVar>().apply { value = packed.size.convert() }
                val result = packed.usePinned { out ->
                    raw.usePinned { input ->
                        compress2(
                            out.addressOf(0).reinterpret<UByteVar>(), outLength.ptr,
                            input.addressOf(0).reinterpret<UByteVar>(), raw.size.convert(), 6,
                        )
                    }
                }
                if (result != Z_OK) -1 else outLength.value.toInt()
            }
            if (length <= 0) return null
            return png(w, h, packed, length)
        } finally {
            raw.fill(0)
            packed.fill(0)
        }
    }

    private fun png(w: Int, h: Int, idat: ByteArray, idatLength: Int): ByteArray {
        val out = ByteArray(8 + 25 + 12 + idatLength + 12)
        SIGNATURE.copyInto(out, 0)
        val ihdr = ByteArray(13)
        put32(ihdr, 0, w)
        put32(ihdr, 4, h)
        ihdr[8] = 8 // bits per sample
        ihdr[9] = 0 // grey
        var at = chunk(out, 8, "IHDR", ihdr, 13)
        at = chunk(out, at, "IDAT", idat, idatLength)
        chunk(out, at, "IEND", ByteArray(0), 0)
        return out
    }

    private fun chunk(out: ByteArray, at: Int, type: String, body: ByteArray, length: Int): Int {
        put32(out, at, length)
        for (i in 0 until 4) out[at + 4 + i] = type[i].code.toByte()
        body.copyInto(out, at + 8, 0, length)
        val crc = out.usePinned { crc32(0u, it.addressOf(at + 4).reinterpret<UByteVar>(), (4 + length).convert()) }
        put32(out, at + 8 + length, crc.toInt())
        return at + 12 + length
    }

    private fun put32(b: ByteArray, at: Int, v: Int) {
        b[at] = (v ushr 24).toByte()
        b[at + 1] = (v ushr 16).toByte()
        b[at + 2] = (v ushr 8).toByte()
        b[at + 3] = v.toByte()
    }
}
