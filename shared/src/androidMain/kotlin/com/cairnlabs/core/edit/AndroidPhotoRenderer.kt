package com.cairnlabs.core.edit

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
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

    override fun render(vault: UnlockedVaultV2, item: ItemV2, crop: NormRect, rotation: Int): EditedPhoto =
        renderJpeg(vault, item, crop, rotation, longEdge = null, quality = QUALITY, thumbnail = true)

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

    /** Crop, turn and, with a [longEdge], shrink [item]; a JPEG at [quality]. Worker. */
    fun renderJpeg(
        vault: UnlockedVaultV2,
        item: ItemV2,
        crop: NormRect,
        rotation: Int,
        longEdge: Int?,
        quality: Int,
        thumbnail: Boolean,
    ): EditedPhoto {
        if (item.mediaType != ItemV2.MEDIA_PHOTO) throw EditRefusedException("Only photos can be edited.")
        if (item.plaintextSize > MAX_BYTES) throw EditRefusedException("This photo is too large to edit here.")
        val buffer = ByteBuffer.allocateDirect(item.plaintextSize.toInt())
        try {
            vault.openItem(item.id).use { opened ->
                opened.reader.readAll(ByteSink { bytes, offset, length -> buffer.put(bytes, offset, length) })
            }
            buffer.flip()
            val cropped = decodeRegion(buffer, crop, rotation, longEdge)
                ?: decodeWhole(buffer, crop, rotation, longEdge)
                ?: throw EditRefusedException("This photo could not be opened for editing.")
            return encode(shrink(cropped, longEdge), quality, thumbnail)
        } finally {
            buffer.clear()
            val zeros = ByteArray(minOf(64 * 1024, buffer.capacity()).coerceAtLeast(1))
            while (buffer.hasRemaining()) buffer.put(zeros, 0, minOf(zeros.size, buffer.remaining()))
        }
    }

    /** The region path: only the crop is decoded, then oriented and turned. Null if the format has no region decoder. */
    private fun decodeRegion(buffer: ByteBuffer, crop: NormRect, rotation: Int, longEdge: Int?): Bitmap? {
        val exif = runCatching { stream(buffer).use { ExifInterface(it) } }.getOrNull()
        val exifRotation = exif?.rotationDegrees ?: 0
        val mirror = exif?.isMirrored ?: false
        val decoder = runCatching { newRegionDecoder(buffer) }.getOrNull() ?: return null
        try {
            val raw = CropMath.orientedToRaw(crop, exifRotation, mirror)
            val px = CropMath.toPixels(raw, decoder.width, decoder.height)
            val sample = com.cairnlabs.core.share.ShareSizing.sampleFor(px.width, px.height, longEdge)
            checkSize((px.width / sample).toLong() * (px.height / sample))
            val options = BitmapFactory.Options().apply {
                inMutable = true
                inSampleSize = sample
            }
            val region = runCatching {
                decoder.decodeRegion(Rect(px.left, px.top, px.left + px.width, px.top + px.height), options)
            }.getOrNull() ?: return null
            val matrix = AndroidThumbnails.orientationMatrix(exifRotation, mirror).apply { postRotate(rotation.toFloat()) }
            return turn(region, matrix)
        } finally {
            decoder.recycle()
        }
    }

    @Suppress("DEPRECATION")
    private fun newRegionDecoder(buffer: ByteBuffer): BitmapRegionDecoder? = stream(buffer).use {
        if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(it) else BitmapRegionDecoder.newInstance(it, false)
    }

    /** The whole-photo path (Android 9 and later): decoded oriented, cropped by the decoder, then turned. */
    private fun decodeWhole(buffer: ByteBuffer, crop: NormRect, rotation: Int, longEdge: Int?): Bitmap? {
        if (Build.VERSION.SDK_INT < 28) return null
        val decoded = decodeCropped(buffer, crop, longEdge) ?: return null
        return turn(decoded, Matrix().apply { postRotate(rotation.toFloat()) })
    }

    @RequiresApi(28)
    private fun decodeCropped(buffer: ByteBuffer, crop: NormRect, longEdge: Int?): Bitmap? {
        var refused: EditRefusedException? = null
        val bitmap = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(buffer.duplicate().apply { rewind() })) { decoder, info, _ ->
                val full = CropMath.toPixels(crop, info.size.width, info.size.height)
                val sample = com.cairnlabs.core.share.ShareSizing.sampleFor(full.width, full.height, longEdge)
                val w = info.size.width / sample
                val h = info.size.height / sample
                // The decoder holds the whole photo: refuse what is too large whole, not only cropped.
                if (w.toLong() * h > MAX_PIXELS) {
                    refused = EditRefusedException(TOO_LARGE)
                    throw refused!!
                }
                if (sample > 1) decoder.setTargetSampleSize(sample)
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

    private fun checkSize(pixels: Long) {
        if (pixels > MAX_PIXELS) throw EditRefusedException(TOO_LARGE)
    }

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
