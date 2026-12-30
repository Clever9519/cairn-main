package com.cairnlabs.core.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.cairnlabs.core.engine.ThumbnailLease
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultThumbnails
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.media.AndroidThumbnails
import com.cairnlabs.core.media.AndroidThumbnails.isMirrored
import com.cairnlabs.core.media.AndroidThumbnails.rotationDegrees
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * Full photos for the viewer (P6.3 decision 2).
 *
 * - **Decrypted whole into native memory** (a direct buffer, outside the Java
 *   heap's limit), decoded, and the buffer zeroed at once.
 * - **Decoded to fit [longEdge]** (about twice the screen, at most
 *   [MAX_EDGE]), never enlarged, with EXIF rotation applied: Android's
 *   `ImageDecoder` on API 28+ (which also reads HEIC and DNG), `BitmapFactory`
 *   on 26 and 27.
 * - **Bitmaps are mutable and in software memory**, so a lock can erase their
 *   pixels ([AndroidThumbnails.erase]); they are never recycled while the
 *   screen may still draw them.
 *
 * Nothing touches the disk. What the decoder copies into its own memory
 * cannot be wiped by the app (spec §6.4).
 */
class AndroidPhotos(vault: UnlockedVaultV2, private val longEdge: Int) : PhotoSource<ImageBitmap>, AutoCloseable {

    /** maxBytes 0: nothing is kept once the viewer lets go of a photo; the viewer's leases are the cache. */
    private val cache: VaultThumbnails<Bitmap> = vault.decodedItems(
        maxBytes = 0,
        sizeOf = { it.allocationByteCount.toLong() },
        wipe = AndroidThumbnails::erase,
        load = { v, item -> decode(v, item, longEdge) },
    )

    override fun load(item: ItemV2): PhotoResult<ImageBitmap> {
        if (item.plaintextSize > MAX_BYTES) return PhotoResult.TooLarge
        val lease = cache.lease(item.id) ?: return PhotoResult.Failed
        val image = lease.value.asImageBitmap()
        return PhotoResult.Shown(object : ThumbnailLease<ImageBitmap> {
            override val value = image
            override fun close() = lease.close()
        })
    }

    override fun close() = cache.close()

    companion object {
        /** Larger files show their thumbnail instead (decision 2). */
        const val MAX_BYTES = 128L shl 20

        /** Longest edge of a decoded photo: about 50 MB at 4096 × 3072. */
        const val MAX_EDGE = 4096

        /** About twice the screen's longest edge, at most [MAX_EDGE]. */
        fun longEdgeFor(screenWidth: Int, screenHeight: Int): Int = minOf(2 * maxOf(screenWidth, screenHeight), MAX_EDGE).coerceAtLeast(1)

        /** Decrypts [item] into a direct buffer, decodes it, and zeroes the buffer. Null if it does not decode. */
        fun decode(vault: UnlockedVaultV2, item: ItemV2, longEdge: Int): Bitmap? {
            if (item.plaintextSize > MAX_BYTES) return null
            val buffer = ByteBuffer.allocateDirect(item.plaintextSize.toInt())
            try {
                vault.openItem(item.id).use { opened ->
                    opened.reader.readAll(ByteSink { bytes, offset, length -> buffer.put(bytes, offset, length) })
                }
                buffer.flip()
                return platform(buffer, longEdge) ?: com.cairnlabs.core.media.AndroidAvif.decode(buffer, longEdge)
            } finally {
                zero(buffer)
            }
        }

        /**
         * A JPEG already in memory (the locked camera's own session previews, P17.2), decoded the same way as a
         * photo from the vault: to fit [longEdge], EXIF rotation applied, mutable so it can be erased. Null if it
         * does not decode. [bytes] is read in place, never copied to disk.
         */
        fun decodeBytes(bytes: ByteArray, longEdge: Int): Bitmap? = runCatching {
            platform(ByteBuffer.wrap(bytes), longEdge) ?: com.cairnlabs.core.media.AndroidAvif.decode(bytes, longEdge)
        }.getOrNull()

        /** Android's own decoders. §26.10.1: an AVIF they cannot read (before Android 12) goes to AndroidAvif. */
        private fun platform(buffer: ByteBuffer, longEdge: Int): Bitmap? =
            if (Build.VERSION.SDK_INT >= 28) decodeWithImageDecoder(buffer, longEdge) else decodeWithBitmapFactory(buffer, longEdge)

        /** The scale that fits [width] × [height] inside [longEdge], never above 1. */
        internal fun scale(width: Int, height: Int, longEdge: Int): Double =
            minOf(1.0, longEdge.toDouble() / maxOf(width, height, 1))

        @RequiresApi(28)
        private fun decodeWithImageDecoder(buffer: ByteBuffer, longEdge: Int): Bitmap? = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(buffer)) { decoder, info, _ ->
                val s = scale(info.size.width, info.size.height, longEdge)
                decoder.setTargetSize(
                    (info.size.width * s).toInt().coerceAtLeast(1),
                    (info.size.height * s).toInt().coerceAtLeast(1),
                )
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = true
            }
        }.getOrNull()

        private fun decodeWithBitmapFactory(buffer: ByteBuffer, longEdge: Int): Bitmap? {
            val exif = runCatching { stream(buffer).use { ExifInterface(it) } }.getOrNull()
            val rotation = exif?.rotationDegrees ?: 0
            val mirror = exif?.isMirrored ?: false
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            stream(buffer).use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= longEdge) sample *= 2
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inMutable = true
            }
            val decoded = runCatching { stream(buffer).use { BitmapFactory.decodeStream(it, null, options) } }.getOrNull() ?: return null
            if (rotation == 0 && !mirror) return decoded
            val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, AndroidThumbnails.orientationMatrix(rotation, mirror), true)
            if (rotated !== decoded) AndroidThumbnails.wipe(decoded)
            return if (rotated.isMutable) rotated else rotated.copy(Bitmap.Config.ARGB_8888, true).also { AndroidThumbnails.wipe(rotated) }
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

        private fun zero(buffer: ByteBuffer) {
            buffer.clear()
            val zeros = ByteArray(minOf(64 * 1024, buffer.capacity()).coerceAtLeast(1))
            while (buffer.hasRemaining()) buffer.put(zeros, 0, minOf(zeros.size, buffer.remaining()))
        }
    }
}
