package com.cairnlabs.core.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.annotation.RequiresApi
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.media.AndroidThumbnails
import com.cairnlabs.core.media.AndroidThumbnails.isMirrored
import com.cairnlabs.core.media.AndroidThumbnails.rotationDegrees
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * A page picture on Android (P18.6): a bitmap in memory. [wipe] erases its pixels at once and frees the memory a
 * moment later (the render thread may still be reading the last frame, the same care as `AndroidThumbnails.erase`).
 * After that [live] is null and every use gives up.
 */
class AndroidScanImage(bitmap: Bitmap) : ScanImage {
    private var held: Bitmap? = bitmap
    override val width: Int = bitmap.width
    override val height: Int = bitmap.height

    /** The bitmap while it has not been wiped. */
    val live: Bitmap? get() = held?.takeIf { !it.isRecycled }

    /** A wiped picture draws as a blank pixel, never as a crash on a late frame. */
    override fun toImageBitmap(): ImageBitmap =
        (live ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)).asImageBitmap()

    override fun wipe() {
        val bitmap = held ?: return
        held = null
        AndroidThumbnails.erase(bitmap)
        Handler(Looper.getMainLooper()).postDelayed({ runCatching { bitmap.recycle() } }, RECYCLE_DELAY_MS)
    }

    private companion object {
        const val RECYCLE_DELAY_MS = 1_000L
    }
}

/**
 * The scanner's work on Android (P18.6, F6), all in memory, no library and no file:
 *
 * - **Decoding:** a JPEG or a vault photo is decoded upright (EXIF orientation applied) at a sample size that keeps
 *   the long side at or above [ScanMath.HIGH_SIDE] where the photo has that many pixels, then shrunk to it exactly.
 * - **The sheet:** `Matrix.setPolyToPoly` maps the four corners onto a rectangle of the sheet's own shape (P20.3; A4 before), and the page is drawn
 *   through it with bilinear filtering.
 * - **Clean-up:** [ScanFilters] (P34, Sealed Scan's five looks), pure Kotlin, on the page's pixels in an `IntArray`
 *   that is zeroed after.
 * - **The PDF:** our own [ScanPdfWriter] (P32.1; `PdfDocument` before, which stored pages without loss), one page per
 *   scan page, 842 points on its long side and the page's own shape (P20.3; an A4 sheet is 595 x 842), written into
 *   the caller's sink a page at a time: a JPEG for most looks, an 8-bit grey PNG for B&W (P34; one bit a pixel
 *   before, which the B&W look's soft edges no longer fit), with the scan's watermark when it has one.
 * - **P34.3:** each page is drawn as Sealed Scan draws it: the warp, then (unless the page is an ID card sheet,
 *   already flat) the edge trim and border clean, the look, then the black-out boxes and signature burned in. Small
 *   copies for the page finder ([pixels]), the ID card sheet ([cardSheet]) and the corner model ([openCornerNet],
 *   [AndroidCornerNet], read from the app's own assets) are made here. A class, for the app context the model is read
 *   with; it keeps nothing of a scan between calls.
 */
class AndroidScanPlatform(context: Context) : ScanPlatform {
    private val appContext = context.applicationContext

    override fun openCornerNet(): CornerNet? = AndroidCornerNet.open(appContext)

    override fun pixels(image: ScanImage, maxSide: Int): ScanArgb? {
        val source = (image as? AndroidScanImage)?.live ?: return null
        var small: Bitmap? = null
        return try {
            val (w, h) = ScanMath.fit(source.width, source.height, maxSide)
            small = Bitmap.createScaledBitmap(source, w, h, true)
            val px = IntArray(w * h)
            small.getPixels(px, 0, w, 0, 0, w, h)
            ScanArgb(px, w, h)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: RuntimeException) {
            null
        } finally {
            small?.let { if (it !== source) AndroidThumbnails.wipe(it) }
        }
    }

    override fun cardSheet(front: ScanPageSpec, back: ScanPageSpec): ScanImage? {
        val a = sideArgb(front) ?: return null
        val b = sideArgb(back)
        if (b == null) {
            a.wipe()
            return null
        }
        var sheet: ScanArgb? = null
        return try {
            sheet = CardSheet.combine(a, b)
            val out = Bitmap.createBitmap(sheet.width, sheet.height, Bitmap.Config.ARGB_8888)
            out.setPixels(sheet.px, 0, sheet.width, 0, 0, sheet.width, sheet.height)
            AndroidScanImage(out)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: RuntimeException) {
            null
        } finally {
            a.wipe()
            b.wipe()
            sheet?.wipe()
        }
    }

    /** One side of a card, drawn from its corners and look at the sheet's size, as pixels; the caller zeroes them. */
    private fun sideArgb(spec: ScanPageSpec): ScanArgb? {
        val out = render(spec.image, spec.quad, spec.cleanUp, CardSheet.HEIGHT, spec.marks, spec.flat) as? AndroidScanImage ?: return null
        return try {
            val bitmap = out.live ?: return null
            val w = bitmap.width
            val h = bitmap.height
            val px = IntArray(w * h)
            bitmap.getPixels(px, 0, w, 0, 0, w, h)
            ScanArgb(px, w, h)
        } catch (_: OutOfMemoryError) {
            null
        } finally {
            out.wipe()
        }
    }

    private companion object {
        /** The most an encoded vault photo may be to be decrypted here, as the editor's limit. */
        const val MAX_BYTES = 128L shl 20

        const val PAGE_LONG_PT = 842

        const val PHOTO_QUALITY = 92
    }

    /**
     * A page's size in points: [PAGE_LONG_PT] (A4's long side) on the long side and the bitmap's own shape (P20.3), so
     * an A4 sheet is 595 x 842 as before and a receipt is a long, narrow page at the same scale.
     */
    internal fun pagePoints(width: Int, height: Int): Pair<Int, Int> {
        val long = maxOf(width, height).coerceAtLeast(1)
        val short = maxOf(1, Math.round(PAGE_LONG_PT.toFloat() * minOf(width, height) / long))
        return if (width > height) PAGE_LONG_PT to short else short to PAGE_LONG_PT
    }

    override fun decodeJpeg(jpeg: ByteArray): ScanImage? = try {
        decodeBuffer(ByteBuffer.wrap(jpeg))?.let(::AndroidScanImage)
    } catch (_: OutOfMemoryError) {
        null
    } finally {
        VaultCrypto.wipe(jpeg)
    }

    override fun decodePhoto(vault: UnlockedVaultV2, item: ItemV2): ScanImage? = decodePhotoAt(vault, item, ScanMath.HIGH_SIDE)

    /** [decodePhoto] at a smaller long side: the incident report's small pictures (P18.7) are decoded at a sample that leaves [maxSide] or more. */
    fun decodePhotoAt(vault: UnlockedVaultV2, item: ItemV2, maxSide: Int): ScanImage? {
        if (item.mediaType != ItemV2.MEDIA_PHOTO || item.plaintextSize > MAX_BYTES) return null
        val buffer = try {
            ByteBuffer.allocateDirect(item.plaintextSize.toInt())
        } catch (_: OutOfMemoryError) {
            return null
        }
        try {
            vault.openItem(item.id).use { opened ->
                opened.reader.readAll(ByteSink { bytes, offset, length -> buffer.put(bytes, offset, length) })
            }
            buffer.flip()
            return decodeBuffer(buffer, maxSide)?.let(::AndroidScanImage)
        } catch (_: OutOfMemoryError) {
            return null
        } finally {
            buffer.clear()
            val zeros = ByteArray(minOf(64 * 1024, buffer.capacity()).coerceAtLeast(1))
            while (buffer.hasRemaining()) buffer.put(zeros, 0, minOf(zeros.size, buffer.remaining()))
        }
    }

    /** The sample size to decode at: the largest power of two that leaves the long side at least [maxSide]. */
    internal fun sampleFor(width: Int, height: Int, maxSide: Int = ScanMath.HIGH_SIDE): Int {
        var sample = 1
        val long = maxOf(width, height)
        while (long / (sample * 2) >= maxSide) sample *= 2
        return sample
    }

    private fun decodeBuffer(buffer: ByteBuffer, maxSide: Int = ScanMath.HIGH_SIDE): Bitmap? {
        val upright = if (Build.VERSION.SDK_INT >= 28) decodeWithImageDecoder(buffer, maxSide) else decodeWithBitmapFactory(buffer, maxSide)
        return upright?.let { shrunk(it, maxSide) }
    }

    @RequiresApi(28)
    private fun decodeWithImageDecoder(buffer: ByteBuffer, maxSide: Int): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(buffer.duplicate().apply { rewind() })) { decoder, info, _ ->
            val sample = sampleFor(info.size.width, info.size.height, maxSide)
            if (sample > 1) decoder.setTargetSampleSize(sample)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
        }
    }.getOrNull()

    private fun decodeWithBitmapFactory(buffer: ByteBuffer, maxSide: Int): Bitmap? {
        val exif = runCatching { stream(buffer).use { ExifInterface(it) } }.getOrNull()
        val rotation = exif?.rotationDegrees ?: 0
        val mirror = exif?.isMirrored ?: false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { stream(buffer).use { BitmapFactory.decodeStream(it, null, bounds) } }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight, maxSide)
            inMutable = true
        }
        val decoded = runCatching { stream(buffer).use { BitmapFactory.decodeStream(it, null, options) } }.getOrNull() ?: return null
        if (rotation == 0 && !mirror) return decoded
        val turned = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, AndroidThumbnails.orientationMatrix(rotation, mirror), true)
        if (turned !== decoded) AndroidThumbnails.wipe(decoded)
        return turned
    }

    /** [bitmap] shrunk to at most [maxSide] on its long side; [bitmap] is erased if a new one is made. */
    private fun shrunk(bitmap: Bitmap, maxSide: Int = ScanMath.HIGH_SIDE): Bitmap {
        val (w, h) = ScanMath.fit(bitmap.width, bitmap.height, maxSide)
        if (w == bitmap.width && h == bitmap.height) return bitmap
        val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
        if (scaled !== bitmap) AndroidThumbnails.wipe(bitmap)
        return scaled
    }

    override fun thumbnail(image: ScanImage, maxSide: Int): ScanImage? {
        val source = (image as? AndroidScanImage)?.live ?: return null
        return try {
            val (w, h) = ScanMath.fit(source.width, source.height, maxSide)
            val small = Bitmap.createScaledBitmap(source, w, h, true)
            // The same bitmap comes back when no resize was needed; copy it so the thumbnail can be wiped alone.
            val own = if (small === source) source.copy(Bitmap.Config.ARGB_8888, true) ?: return null else small
            AndroidScanImage(own)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    override fun render(image: ScanImage, quad: ScanQuad, cleanUp: CleanUp, longSide: Int, marks: List<PageMark>, flat: Boolean): ScanImage? {
        val source = (image as? AndroidScanImage)?.live ?: return null
        return try {
            renderBitmap(source, quad, cleanUp, longSide, marks, flat)?.let(::AndroidScanImage)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: IllegalStateException) {
            null // wiped under us: the scan ended
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun renderBitmap(source: Bitmap, quad: ScanQuad, cleanUp: CleanUp, longSide: Int, marks: List<PageMark>, flat: Boolean): Bitmap? {
        val (w, h) = ScanMath.outputSize(quad, longSide)
        val matrix = Matrix()
        if (!matrix.setPolyToPoly(quad.toArray(), 0, ScanMath.rectPoints(w, h), 0, 4)) return null
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(out)
            canvas.drawColor(Color.WHITE)
            canvas.drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            // P34 (plan §2.4): trim and border clean unless flat, the look, then the marks; the pixels are zeroed after.
            if (!flat || cleanUp != CleanUp.ORIGINAL || marks.isNotEmpty()) {
                val pixels = IntArray(w * h)
                try {
                    out.getPixels(pixels, 0, w, 0, 0, w, h)
                    if (!flat) {
                        ScanRender.trimEdges(pixels, w, h)
                        ScanRender.cleanBorder(pixels, w, h)
                    }
                    ScanFilters.apply(cleanUp, pixels, w, h)
                    if (marks.isNotEmpty()) PageMarks.draw(ScanArgb(pixels, w, h), marks)
                    out.setPixels(pixels, 0, w, 0, 0, w, h)
                } finally {
                    pixels.fill(0)
                }
            }
            return out
        } catch (t: Throwable) {
            AndroidThumbnails.wipe(out)
            throw t
        }
    }

    /**
     * P32.1: our own [ScanPdfWriter], page by page: each page is rendered, encoded (a JPEG, or for B&W an 8-bit grey
     * PNG, P34), written into [sink] and wiped before the next is rendered, so only one page is held.
     */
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
                val out = render(spec.image, spec.quad, spec.cleanUp, longSide, spec.marks, spec.flat) as? AndroidScanImage ?: return false
                var encoded: ScanPdfImage? = null
                try {
                    val bitmap = out.live ?: return false
                    encoded = encode(bitmap, spec.cleanUp, jpegQuality) ?: return false
                    val (pageW, pageH) = pagePoints(bitmap.width, bitmap.height)
                    writer.addPage(encoded, pageW, pageH)
                } finally {
                    encoded?.data?.fill(0)
                    out.wipe()
                }
            }
            if (stopped()) return false
            writer.finish()
            true
        } catch (_: OutOfMemoryError) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    /** A rendered page as the PDF stores it; the caller wipes the result's data. */
    private fun encode(bitmap: Bitmap, cleanUp: CleanUp, jpegQuality: Int): ScanPdfImage? {
        if (cleanUp != CleanUp.BLACK_WHITE) {
            val jpeg = AndroidThumbnails.jpeg(bitmap, jpegQuality) ?: return null
            return ScanPdfImage(ScanPdfImage.Kind.JPEG_RGB, bitmap.width, bitmap.height, jpeg)
        }
        // P34: the B&W look has soft, anti-aliased edges, so the page is kept as 8-bit grey, losslessly.
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        try {
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            return ScanPng.gray8(pixels, w, h)
        } finally {
            pixels.fill(0)
        }
    }

    /**
     * P23.2: the page as a JPEG, compressed into a wiping buffer, with the vault's usual square thumbnail. P34: a B&W
     * page is a lossless 8-bit grey PNG instead (its soft edges blotch in JPEG); the thumbnail stays a JPEG.
     */
    override fun photo(page: ScanPageSpec, longSide: Int): ScanPhoto? {
        val out = render(page.image, page.quad, page.cleanUp, longSide, page.marks, page.flat) as? AndroidScanImage ?: return null
        return try {
            val bitmap = out.live ?: return null
            val png = page.cleanUp == CleanUp.BLACK_WHITE
            val data = (if (png) grayPng(bitmap) else AndroidThumbnails.jpeg(bitmap, PHOTO_QUALITY)) ?: return null
            // squareJpeg recycles the bitmap: its size is read first.
            val width = bitmap.width.toLong()
            val height = bitmap.height.toLong()
            val thumbnail = runCatching { AndroidThumbnails.squareJpeg(bitmap) }.getOrNull()
            ScanPhoto(data, thumbnail, width, height, if (png) ScanModel.PNG_MIME else ScanModel.JPEG_MIME)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: RuntimeException) {
            null
        } finally {
            out.wipe()
        }
    }

    /** A B&W page as a grey PNG ([ScanPng]); its pixels are zeroed after. */
    private fun grayPng(bitmap: Bitmap): ByteArray? {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        try {
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            return ScanPng.encode(pixels, w, h)
        } finally {
            pixels.fill(0)
        }
    }

    private fun stream(buffer: ByteBuffer): InputStream {
        val view = buffer.duplicate().apply { rewind() }
        return object : InputStream() {
            override fun read(): Int = if (view.hasRemaining()) view.get().toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (!view.hasRemaining()) return -1
                val n = minOf(len, view.remaining())
                view.get(b, off, n)
                return n
            }
            override fun available(): Int = view.remaining()
        }
    }
}
