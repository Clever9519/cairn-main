package com.cairnlabs.core.media

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.cairnlabs.core.crypto.VaultCrypto
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Makes thumbnails and reads media details on Android (P4.6), from the
 * original before it is encrypted: a picker's content URI, the camera's
 * bytes or temp file — or, to replace a missing thumbnail, an item decrypted
 * in memory.
 *
 * - **Photos:** `ImageDecoder` on API 28+ (HEIC included, rotation applied);
 *   `BitmapFactory` and the platform `ExifInterface` on 26–27.
 * - **Videos:** a frame from `MediaMetadataRetriever` at 1 s, or the first
 *   frame if the clip is shorter.
 * - **Plaintext stays in memory.** Every bitmap is recycled once compressed,
 *   rejected encodings are wiped ([ThumbnailFit.fit]), the encoder writes into
 *   a buffer that is wiped, and nothing is written to disk. The caller wipes
 *   [MadeThumbnail.jpeg] once it is stored.
 * - **GPS is never read.** Only the orientation and the capture time are taken
 *   from EXIF.
 *
 * No new library: every class used is in the platform.
 */
object AndroidThumbnails {

    private const val VIDEO_FRAME_US = 1_000_000L

    // ---- Photos -------------------------------------------------------------

    private sealed interface ImageInput {
        fun open(): InputStream
    }

    private class UriInput(val resolver: ContentResolver, val uri: Uri) : ImageInput {
        override fun open(): InputStream = requireNotNull(resolver.openInputStream(uri)) { "the provider gave no stream" }
    }

    private class BytesInput(val bytes: ByteArray) : ImageInput {
        override fun open(): InputStream = ByteArrayInputStream(bytes)
    }

    fun imageFromUri(resolver: ContentResolver, uri: Uri): MadeThumbnail = image(UriInput(resolver, uri))

    fun imageFromBytes(bytes: ByteArray): MadeThumbnail = image(BytesInput(bytes))

    private fun image(input: ImageInput): MadeThumbnail {
        val exif = runCatching { input.open().use { ExifInterface(it) } }.getOrNull()
        val rotation = exif?.rotationDegrees ?: 0
        val mirror = exif?.isMirrored ?: false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { input.open().use { BitmapFactory.decodeStream(it, null, bounds) } }

        val bitmap: Bitmap? = if (Build.VERSION.SDK_INT >= 28) {
            decodeWithImageDecoder(input)
        } else {
            decodeWithBitmapFactory(input, bounds.outWidth, bounds.outHeight, rotation, mirror)
        }
        // The header sizes are before rotation; the manifest wants them after it.
        val (w, h) = if (rotation == 90 || rotation == 270) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
        val details = MediaDetails(
            width = w.coerceAtLeast(0).toLong(),
            height = h.coerceAtLeast(0).toLong(),
            durationMs = 0,
            createdAt = exif?.let(::exifTime) ?: 0,
        )
        return MadeThumbnail(bitmap?.let(::squareJpeg), details)
    }

    /** Rotation is applied by ImageDecoder itself. Mutable, so [wipe] can erase it. */
    @RequiresApi(28)
    private fun decodeWithImageDecoder(input: ImageInput): Bitmap? = runCatching {
        val source = when (input) {
            is UriInput -> ImageDecoder.createSource(input.resolver, input.uri)
            is BytesInput -> ImageDecoder.createSource(ByteBuffer.wrap(input.bytes))
        }
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val (tw, th) = ThumbnailFit.decodeSize(info.size.width, info.size.height)
            decoder.setTargetSize(tw, th)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
        }
    }.getOrNull()

    private fun decodeWithBitmapFactory(input: ImageInput, width: Int, height: Int, rotation: Int, mirror: Boolean): Bitmap? {
        if (width <= 0 || height <= 0) return null
        var sample = 1
        while (minOf(width, height) / (sample * 2) >= ThumbnailFit.EDGE) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inMutable = true
        }
        val decoded = runCatching { input.open().use { BitmapFactory.decodeStream(it, null, options) } }.getOrNull() ?: return null
        if (rotation == 0 && !mirror) return decoded
        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, orientationMatrix(rotation, mirror), true)
        if (rotated !== decoded) wipe(decoded)
        return rotated
    }

    // ---- Videos -------------------------------------------------------------

    fun videoFromUri(resolver: ContentResolver, uri: Uri): MadeThumbnail =
        requireNotNull(resolver.openFileDescriptor(uri, "r")) { "the provider gave no file" }.use { pfd ->
            video { it.setDataSource(pfd.fileDescriptor) }
        }

    fun videoFromFile(file: File): MadeThumbnail = video { it.setDataSource(file.path) }

    /** For an item already in the vault: [source] decrypts on demand (P4.6b). */
    fun videoFrom(source: MediaDataSource): MadeThumbnail = video { it.setDataSource(source) }

    private fun video(setSource: (MediaMetadataRetriever) -> Unit): MadeThumbnail {
        val retriever = MediaMetadataRetriever()
        try {
            setSource(retriever)
            fun long(key: Int) = retriever.extractMetadata(key)?.toLongOrNull() ?: 0L
            val duration = long(MediaMetadataRetriever.METADATA_KEY_DURATION)
            val rotation = long(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION).toInt()
            var w = long(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            var h = long(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            if (rotation == 90 || rotation == 270) w = h.also { h = w }
            val details = MediaDetails(w, h, duration, videoTime(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)))

            val at = if (duration * 1000 > VIDEO_FRAME_US) VIDEO_FRAME_US else 0L
            val frame = runCatching {
                if (Build.VERSION.SDK_INT >= 27 && w > 0 && h > 0) {
                    val (tw, th) = ThumbnailFit.decodeSize(w.toInt(), h.toInt())
                    retriever.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, th)
                } else {
                    retriever.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
            }.getOrNull()
            return MadeThumbnail(frame?.let(::squareJpeg), details)
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** [bitmap] whole, as a JPEG held in memory only (a scanned page saved as a photo, P23.2). Null if it fails. */
    internal fun jpeg(bitmap: Bitmap, quality: Int): ByteArray? = WipingBuffer().use { out ->
        if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) out.toByteArray() else null
    }

    // ---- The square JPEG --------------------------------------------------------

    /** Centre-crops [bitmap] to a square, scales it, and encodes it to fit one chunk. Recycles [bitmap]. */
    internal fun squareJpeg(bitmap: Bitmap): ByteArray? {
        try {
            val side = minOf(bitmap.width, bitmap.height)
            if (side <= 0) return null
            return ThumbnailFit.fit { edge, quality ->
                val target = minOf(edge, side)
                val square = Bitmap.createBitmap(bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side)
                val scaled = if (side == target) square else Bitmap.createScaledBitmap(square, target, target, true)
                if (square !== scaled && square !== bitmap) wipe(square)
                try {
                    WipingBuffer().use { out ->
                        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                        out.toByteArray()
                    }
                } finally {
                    if (scaled !== bitmap) wipe(scaled)
                }
            }
        } finally {
            wipe(bitmap)
        }
    }

    /** Overwrites a bitmap's pixels and frees them. Decoded pixels are plaintext. */
    /**
     * Erases a bitmap that may still be on screen, without recycling it (P6.1
     * decision 1). The pixels are gone at once; the memory goes back when the
     * garbage collector frees the object. `recycle()` would free memory that
     * Android's render thread may still be reading for the last frame.
     */
    internal fun erase(bitmap: Bitmap) {
        if (bitmap.isRecycled) return
        runCatching { if (bitmap.isMutable) bitmap.eraseColor(0) }
    }

    internal fun wipe(bitmap: Bitmap) {
        if (bitmap.isRecycled) return
        runCatching { if (bitmap.isMutable) bitmap.eraseColor(0) }
        bitmap.recycle()
    }

    // ---- Dates ------------------------------------------------------------------

    /** EXIF `DateTimeOriginal`, with `OffsetTimeOriginal` if present, else the phone's time zone. */
    private fun exifTime(exif: ExifInterface): Long {
        val text = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: return 0
        val offset = exif.getAttribute("OffsetTimeOriginal") // read by the platform from API 29; null before
        return try {
            if (offset != null) {
                SimpleDateFormat("yyyy:MM:dd HH:mm:ssXXX", Locale.US).parse(text + offset)?.time ?: 0
            } else {
                SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(text)?.time ?: 0
            }
        } catch (e: ParseException) {
            0
        }
    }

    /** `MediaMetadataRetriever`'s date, `yyyyMMdd'T'HHmmss.SSS'Z'` in UTC; 0 for the 1904/1970 placeholders. */
    private fun videoTime(text: String?): Long {
        if (text.isNullOrBlank()) return 0
        val time = try {
            SimpleDateFormat("yyyyMMdd'T'HHmmss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(text)?.time ?: 0
        } catch (e: ParseException) {
            0
        }
        return if (time <= 86_400_000L) 0 else time
    }

    internal val ExifInterface.rotationDegrees: Int
        get() = when (getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
            ExifInterface.ORIENTATION_ROTATE_180, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180
            ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
            else -> 0
        }

    /**
     * Mirrored left to right after [rotationDegrees] (P8.10: the front camera's
     * photos, as previewed). `ImageDecoder` applies this itself; the
     * `BitmapFactory` paths on API 26–27 flip with a matrix.
     */
    internal val ExifInterface.isMirrored: Boolean
        get() = when (getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL, ExifInterface.ORIENTATION_FLIP_VERTICAL,
            ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE -> true
            else -> false
        }

    /** Turns [rotation] degrees, then mirrors if [mirror]: what EXIF's orientation asks. */
    internal fun orientationMatrix(rotation: Int, mirror: Boolean): Matrix = Matrix().apply {
        postRotate(rotation.toFloat())
        if (mirror) postScale(-1f, 1f)
    }
}

/**
 * An `OutputStream` whose buffer is wiped when closed, unlike
 * `ByteArrayOutputStream`, whose old buffers are left for the garbage
 * collector each time it grows. [toByteArray] returns an exact-size copy the
 * caller owns.
 */
internal class WipingBuffer(initial: Int = 32 * 1024) : OutputStream() {
    private var buffer = ByteArray(initial)
    private var size = 0

    override fun write(b: Int) {
        ensure(1)
        buffer[size++] = b.toByte()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        ensure(len)
        b.copyInto(buffer, size, off, off + len)
        size += len
    }

    private fun ensure(extra: Int) {
        if (size + extra <= buffer.size) return
        val grown = buffer.copyOf(maxOf(buffer.size * 2, size + extra))
        VaultCrypto.wipe(buffer)
        buffer = grown
    }

    fun toByteArray(): ByteArray = buffer.copyOf(size)

    override fun close() = VaultCrypto.wipe(buffer)
}
