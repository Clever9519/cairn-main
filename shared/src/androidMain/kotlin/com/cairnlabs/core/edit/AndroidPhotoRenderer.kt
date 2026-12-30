package com.cairnlabs.core.edit

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.ExifInterface
import android.os.Build
import androidx.annotation.RequiresApi
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.media.AndroidThumbnails
import com.cairnlabs.core.media.AndroidThumbnails.isMirrored
import com.cairnlabs.core.media.AndroidThumbnails.rotationDegrees
import com.cairnlabs.core.media.WipingBuffer
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * Crop and rotate on Android (P16.7, decision 8), all in memory.
 *
 * - The photo is decrypted whole into native memory (a direct buffer), as the
 *   viewer does, and the buffer is zeroed at the end.
 * - **Only the cropped part is decoded** where the format allows
 *   (`BitmapRegionDecoder`: JPEG, PNG, WebP, and HEIF from Android 9). The
 *   crop is mapped from the photo as shown back to the stored pixels through
 *   the EXIF orientation. Otherwise `ImageDecoder` decodes the whole photo.
 * - **Nothing is shrunk without saying:** a crop larger than
 *   [MAX_PIXELS] (24 megapixels, as P9.1's limit) is refused with a reason.
 * - The result is a JPEG at quality [QUALITY] with no metadata at all, and a
 *   square thumbnail. Every bitmap is erased once used.
 */
object AndroidPhotoRenderer : PhotoRenderer {

    const val MAX_PIXELS = 24_000_000L

    /** The most an encoded photo may be to be decrypted here, as for the viewer. */
    const val MAX_BYTES = 128L shl 20

    const val QUALITY = 95

    override fun render(vault: UnlockedVaultV2, item: ItemV2, crop: NormRect, rotation: Int, covers: List<com.cairnlabs.core.edit.Cover>): EditedPhoto =
        renderJpeg(vault, item, crop, rotation, longEdge = null, quality = QUALITY, thumbnail = true, covers = covers)

    /**
     * P9.3: a smaller or cropped copy for sharing, written into [sink]: the
     * same path as an edit, decoded at a reduced step where the size allows
     * and scaled to the longest side asked for. A fresh JPEG, so it carries
     * no metadata at all. Refusals become [NotCleanedException]s, as P9.1's.
     */
    fun shareCopy(vault: UnlockedVaultV2, item: ItemV2, options: com.cairnlabs.core.share.ShareOptions, sink: ByteSink) {
        val photo = try {
            renderJpeg(
                vault, item, options.crop ?: NormRect.FULL, options.rotation,
                longEdge = options.size.longEdge,
                quality = if (options.size.longEdge == null) QUALITY else options.size.quality,
                thumbnail = false,
                covers = options.covers,
            )
        } catch (e: EditRefusedException) {
            throw com.cairnlabs.core.media.NotCleanedException("it is too large to change here")
        }
        try {
            sink.write(photo.jpeg, 0, photo.jpeg.size)
        } finally {
            com.cairnlabs.core.crypto.VaultCrypto.wipe(photo.jpeg)
        }
    }

    /**
     * P36.18, §26.10: [item] as a smaller JPEG for Drive. Refused, so that it goes as it is, unless its bytes say that it is a
     * still picture ([com.cairnlabs.core.quality.PhotoBytes]) and none of its pixels is see-through. Never more than
     * [com.cairnlabs.core.quality.PhotoQuality.HIGH_MAX_PIXELS], also when the vault does not know the photo's size.
     */
    fun driveCopy(vault: UnlockedVaultV2, item: ItemV2, crop: NormRect, longEdge: Int?, quality: Int): EditedPhoto =
        renderJpeg(vault, item, crop, 0, longEdge, quality, thumbnail = false, forDrive = true)

    private fun refuseForDrive(buffer: ByteBuffer) {
        val answer = com.cairnlabs.core.quality.PhotoBytes.answerFor(buffer.limit().toLong()) { at, length ->
            val view = buffer.duplicate().apply { position(at.toInt().coerceAtMost(buffer.limit())) }
            ByteArray(minOf(length, view.remaining())).also { view.get(it) }
        }
        when (answer) {
            com.cairnlabs.core.quality.CopyAnswer.COPY -> {}
            com.cairnlabs.core.quality.CopyAnswer.AS_IT_IS -> throw EditRefusedException(AS_IT_IS)
            com.cairnlabs.core.quality.CopyAnswer.LOOK_AT_PIXELS -> if (!isOpaque(buffer)) throw EditRefusedException(AS_IT_IS)
        }
    }

    /** Looks at every pixel, in bands of the whole picture. False when one is see-through, or when they cannot be read. */
    private fun isOpaque(buffer: ByteBuffer): Boolean {
        val decoder = runCatching { newRegionDecoder(buffer) }.getOrNull() ?: return false
        try {
            val rows = (BAND_PIXELS / decoder.width.coerceAtLeast(1)).toInt().coerceIn(1, decoder.height.coerceAtLeast(1))
            val row = IntArray(decoder.width)
            for (top in 0 until decoder.height step rows) {
                val options = BitmapFactory.Options().apply { inMutable = true }
                val band = decoder.decodeRegion(Rect(0, top, decoder.width, minOf(decoder.height, top + rows)), options) ?: return false
                try {
                    if (!band.hasAlpha()) continue
                    for (y in 0 until band.height) {
                        band.getPixels(row, 0, band.width, 0, y, band.width, 1)
                        for (x in 0 until band.width) if (row[x] ushr 24 != 0xFF) return false
                    }
                } finally {
                    AndroidThumbnails.wipe(band)
                    row.fill(0)
                }
            }
            return true
        } finally {
            decoder.recycle()
        }
    }

    /** Crop, turn and, with a [longEdge], shrink [item]; a JPEG at [quality]. Worker. */
    fun renderJpeg(
        vault: UnlockedVaultV2,
        item: ItemV2,
        crop: NormRect,
        rotation: Int,
        longEdge: Int?,
        quality: Int,
        thumbnail: Boolean,
        covers: List<com.cairnlabs.core.edit.Cover> = emptyList(),
        forDrive: Boolean = false,
    ): EditedPhoto = encode(renderBitmap(vault, item, crop, rotation, longEdge, covers, forDrive), quality, thumbnail)

    /** What [renderJpeg] encodes: mutable, the caller's to wipe. [forDrive] as in [driveCopy]. */
    private fun renderBitmap(
        vault: UnlockedVaultV2,
        item: ItemV2,
        crop: NormRect,
        rotation: Int,
        longEdge: Int?,
        covers: List<com.cairnlabs.core.edit.Cover>,
        forDrive: Boolean,
    ): Bitmap {
        if (item.mediaType != ItemV2.MEDIA_PHOTO) throw EditRefusedException("Only photos can be edited.")
        if (item.plaintextSize > MAX_BYTES) throw EditRefusedException("This photo is too large to edit here.")
        val buffer = ByteBuffer.allocateDirect(item.plaintextSize.toInt())
        try {
            vault.openItem(item.id).use { opened ->
                opened.reader.readAll(ByteSink { bytes, offset, length -> buffer.put(bytes, offset, length) })
            }
            buffer.flip()
            if (forDrive) refuseForDrive(buffer)
            val most = if (forDrive) com.cairnlabs.core.quality.PhotoQuality.HIGH_MAX_PIXELS else null
            val cropped = decodeRegion(buffer, crop, rotation, longEdge, most)
                ?: decodeWhole(buffer, crop, rotation, longEdge, most)
                ?: decodeAvif(buffer, crop, rotation, longEdge)
                ?: throw EditRefusedException("This photo could not be opened for editing.")
            // Covers go on at full size, before any shrink, so a coarse pixel is as coarse in every copy.
            return shrink(cover(cropped, covers), edgeWithin(cropped.width, cropped.height, longEdge, most))
        } finally {
            buffer.clear()
            val zeros = ByteArray(minOf(64 * 1024, buffer.capacity()).coerceAtLeast(1))
            while (buffer.hasRemaining()) buffer.put(zeros, 0, minOf(zeros.size, buffer.remaining()))
        }
    }

    /**
     * §26.10.1: a Saver copy of the whole photo as an AVIF at [quality], with no metadata; null when this phone cannot
     * make one (the library did not load, or it would not encode). Worker. Refused as in [driveCopy].
     */
    fun renderAvif(vault: UnlockedVaultV2, item: ItemV2, longEdge: Int?, quality: Int): EditedPhoto? {
        if (!com.cairnlabs.core.media.AndroidAvif.available) return null
        val bitmap = renderBitmap(vault, item, NormRect.FULL, 0, longEdge, emptyList(), forDrive = true)
        try {
            val avif = com.cairnlabs.core.media.AndroidAvif.encode(bitmap, quality) ?: return null
            return EditedPhoto(avif, null, bitmap.width, bitmap.height)
        } finally {
            AndroidThumbnails.wipe(bitmap)
        }
    }

    /** §26.10.1: an AVIF that Android cannot decode (before Android 12), whole, then cropped and turned. */
    private fun decodeAvif(buffer: ByteBuffer, crop: NormRect, rotation: Int, longEdge: Int?): Bitmap? {
        val view = buffer.duplicate().apply { rewind() }
        val n = view.limit()
        if (!com.cairnlabs.core.media.AvifSniff.isAvif(n) { view.get(it).toInt() and 0xFF }) return null
        val size = com.cairnlabs.core.media.AvifSniff.size(n) { view.get(it).toInt() and 0xFF } ?: return null
        checkSize(size.first.toLong() * size.second)
        val whole = com.cairnlabs.core.media.AndroidAvif.decode(buffer, maxOf(size.first, size.second)) ?: return null
        val px = CropMath.toPixels(crop, whole.width, whole.height)
        val cropped = if (px.left == 0 && px.top == 0 && px.width == whole.width && px.height == whole.height) whole else {
            // Drawn into a mutable bitmap of its own, so it can be erased (createBitmap's crop can be immutable).
            Bitmap.createBitmap(px.width, px.height, Bitmap.Config.ARGB_8888).also { out ->
                android.graphics.Canvas(out).drawBitmap(whole, Rect(px.left, px.top, px.left + px.width, px.top + px.height), Rect(0, 0, px.width, px.height), null)
                AndroidThumbnails.wipe(whole)
            }
        }
        return turn(cropped, Matrix().apply { postRotate(rotation.toFloat()) })
    }

    /** The region path: only the crop is decoded, then oriented and turned. Null if the format has no region decoder. */
    private fun decodeRegion(buffer: ByteBuffer, crop: NormRect, rotation: Int, longEdge: Int?, most: Long?): Bitmap? {
        val exif = runCatching { stream(buffer).use { ExifInterface(it) } }.getOrNull()
        val exifRotation = exif?.rotationDegrees ?: 0
        val mirror = exif?.isMirrored ?: false
        val decoder = runCatching { newRegionDecoder(buffer) }.getOrNull() ?: return null
        try {
            val raw = CropMath.orientedToRaw(crop, exifRotation, mirror)
            val px = CropMath.toPixels(raw, decoder.width, decoder.height)
            val edge = edgeWithin(px.width, px.height, longEdge, most)
            val sample = com.cairnlabs.core.share.ShareSizing.sampleFor(px.width, px.height, edge)
            val pixels = (px.width / sample).toLong() * (px.height / sample)
            val region = if (edge != null && pixels > MAX_PIXELS) {
                // P36.18: 48 to 200 megapixels: too large to hold decoded, but what comes of it is not.
                runCatching { decodeInBands(decoder, px, edge, sample) }.getOrNull() ?: return null
            } else {
                checkSize(pixels)
                val options = BitmapFactory.Options().apply {
                    inMutable = true
                    inSampleSize = sample
                }
                runCatching {
                    decoder.decodeRegion(Rect(px.left, px.top, px.left + px.width, px.top + px.height), options)
                }.getOrNull() ?: return null
            }
            val matrix = AndroidThumbnails.orientationMatrix(exifRotation, mirror).apply { postRotate(rotation.toFloat()) }
            return turn(region, matrix)
        } finally {
            decoder.recycle()
        }
    }

    /** [longEdge], or a shorter one that keeps a [width] × [height] picture within [most] pixels. */
    private fun edgeWithin(width: Int, height: Int, longEdge: Int?, most: Long?): Int? {
        if (most == null) return longEdge
        val (w, h) = com.cairnlabs.core.share.ShareSizing.fit(width, height, longEdge)
        if (w.toLong() * h <= most) return longEdge
        return com.cairnlabs.core.quality.PhotoQuality.HIGH.longEdgeFor(w, h)
    }

    /** [px] of the photo shrunk to [longEdge], band by band ([com.cairnlabs.core.share.ShareSizing.bands]); not turned. Each band is erased. */
    private fun decodeInBands(decoder: BitmapRegionDecoder, px: PixelRect, longEdge: Int, sample: Int): Bitmap {
        val (w, h) = com.cairnlabs.core.share.ShareSizing.fit(px.width, px.height, longEdge)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(out)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            val toOut = h.toDouble() / px.height
            for (band in com.cairnlabs.core.share.ShareSizing.bands(px.width, px.height, w, h, sample, BAND_PIXELS)) {
                val options = BitmapFactory.Options().apply {
                    inMutable = true
                    inSampleSize = sample
                }
                val part = decoder.decodeRegion(Rect(px.left, px.top + band.srcTop, px.left + px.width, px.top + band.srcBottom), options)
                    ?: throw EditRefusedException("This photo could not be opened for editing.")
                try {
                    canvas.save()
                    canvas.clipRect(0, band.dstTop, w, band.dstBottom)
                    val into = RectF(0f, (band.srcTop * toOut).toFloat(), w.toFloat(), (band.srcBottom * toOut).toFloat())
                    canvas.drawBitmap(part, null, into, paint)
                    canvas.restore()
                } finally {
                    AndroidThumbnails.wipe(part)
                }
            }
            return out
        } catch (e: Throwable) {
            AndroidThumbnails.wipe(out)
            throw e
        }
    }

    @Suppress("DEPRECATION")
    private fun newRegionDecoder(buffer: ByteBuffer): BitmapRegionDecoder? = stream(buffer).use {
        if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(it) else BitmapRegionDecoder.newInstance(it, false)
    }

    /** The whole-photo path (Android 9 and later): decoded oriented, cropped by the decoder, then turned. */
    private fun decodeWhole(buffer: ByteBuffer, crop: NormRect, rotation: Int, longEdge: Int?, most: Long?): Bitmap? {
        if (Build.VERSION.SDK_INT < 28) return null
        val decoded = decodeCropped(buffer, crop, longEdge, most) ?: return null
        return turn(decoded, Matrix().apply { postRotate(rotation.toFloat()) })
    }

    @RequiresApi(28)
    private fun decodeCropped(buffer: ByteBuffer, crop: NormRect, longEdge: Int?, most: Long?): Bitmap? {
        var refused: EditRefusedException? = null
        val bitmap = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(buffer.duplicate().apply { rewind() })) { decoder, info, _ ->
                val full = CropMath.toPixels(crop, info.size.width, info.size.height)
                val edge = edgeWithin(full.width, full.height, longEdge, most)
                val sample = com.cairnlabs.core.share.ShareSizing.sampleFor(full.width, full.height, edge)
                var w = info.size.width / sample
                var h = info.size.height / sample
                // P36.18: the decoder shrinks it on the way, where halving alone leaves too much.
                val direct = most != null && edge != null && w.toLong() * h > MAX_PIXELS
                if (direct) {
                    val scale = edge.toDouble() / maxOf(full.width, full.height)
                    w = (info.size.width * scale).toInt().coerceAtLeast(1)
                    h = (info.size.height * scale).toInt().coerceAtLeast(1)
                }
                // The decoder holds the whole photo: refuse what is too large whole, not only cropped.
                if (w.toLong() * h > MAX_PIXELS) {
                    refused = EditRefusedException(TOO_LARGE)
                    throw refused!!
                }
                if (direct) decoder.setTargetSize(w, h) else if (sample > 1) decoder.setTargetSampleSize(sample)
                val px = CropMath.toPixels(crop, w, h)
                decoder.crop = Rect(px.left, px.top, px.left + px.width, px.top + px.height)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = true
            }
        }.getOrNull()
        refused?.let { throw it }
        return bitmap
    }

    /** [source] turned by [matrix]; [source] is erased. A turn of nothing returns [source] itself. */
    private fun turn(source: Bitmap, matrix: Matrix): Bitmap {
        if (matrix.isIdentity) return source
        val turned = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        if (turned !== source) AndroidThumbnails.wipe(source)
        return turned
    }

    /**
     * Draws [covers] (measured on [bitmap] itself) into its pixels: a solid block, or coarse pixels, each the average of
     * the pixels under it. The pixels change for good: nothing of what was covered is kept. Erases [bitmap] if a copy is
     * needed to draw on.
     */
    private fun cover(bitmap: Bitmap, covers: List<com.cairnlabs.core.edit.Cover>): Bitmap {
        if (covers.isEmpty()) return bitmap
        val target = if (bitmap.isMutable) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, true).also { AndroidThumbnails.wipe(bitmap) }
        val w = target.width
        val h = target.height
        for (c in covers) {
            val px = CropMath.toPixels(c.rect, w, h)
            val row = IntArray(px.width * px.height)
            try {
                target.getPixels(row, 0, px.width, px.left, px.top, px.width, px.height)
                if (!c.coarse) {
                    row.fill(0xFF000000.toInt())
                } else {
                    val side = com.cairnlabs.core.edit.CoverMath.blockSide(px.width, px.height)
                    var by = 0
                    while (by < px.height) {
                        var bx = 0
                        while (bx < px.width) {
                            val ex = minOf(bx + side, px.width)
                            val ey = minOf(by + side, px.height)
                            var r = 0L; var g = 0L; var b = 0L
                            for (y in by until ey) for (x in bx until ex) {
                                val v = row[y * px.width + x]
                                r += (v shr 16) and 0xFF; g += (v shr 8) and 0xFF; b += v and 0xFF
                            }
                            val n = ((ex - bx) * (ey - by)).toLong()
                            val avg = (0xFF shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
                            for (y in by until ey) for (x in bx until ex) row[y * px.width + x] = avg
                            bx += side
                        }
                        by += side
                    }
                }
                target.setPixels(row, 0, px.width, px.left, px.top, px.width, px.height)
            } finally {
                row.fill(0)
            }
        }
        return target
    }

    private fun checkSize(pixels: Long) {
        if (pixels > MAX_PIXELS) throw EditRefusedException(TOO_LARGE)
    }

    /** How much of a photo is decoded at a time where the whole is too much: 32 MB. */
    private const val BAND_PIXELS = 8_000_000L

    private const val AS_IT_IS = "This photo goes to Drive as it is."

    private const val TOO_LARGE = "This part of the photo is too large to edit here (over 24 megapixels). Crop it smaller."

    /** [bitmap] scaled down to [longEdge] on its longest side, never up; [bitmap] is erased if a new one is made. */
    private fun shrink(bitmap: Bitmap, longEdge: Int?): Bitmap {
        val (w, h) = com.cairnlabs.core.share.ShareSizing.fit(bitmap.width, bitmap.height, longEdge)
        if (w == bitmap.width && h == bitmap.height) return bitmap
        val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
        if (scaled !== bitmap) AndroidThumbnails.wipe(bitmap)
        return scaled
    }

    /** The JPEG and, if asked, its thumbnail; erases [bitmap]. */
    private fun encode(bitmap: Bitmap, quality: Int, withThumbnail: Boolean): EditedPhoto {
        try {
            val width = bitmap.width
            val height = bitmap.height
            val jpeg = WipingBuffer(256 * 1024).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) throw EditRefusedException("The edited photo could not be made.")
                out.toByteArray()
            }
            // squareJpeg erases and frees what it is given, so it gets a copy.
            val thumbnail = if (withThumbnail) bitmap.copy(Bitmap.Config.ARGB_8888, true)?.let { AndroidThumbnails.squareJpeg(it) } else null
            return EditedPhoto(jpeg, thumbnail, width, height)
        } finally {
            AndroidThumbnails.wipe(bitmap)
        }
    }

    /** Reads [buffer] from its start, without moving it. */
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
