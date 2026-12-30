package com.cairnlabs.core.media

import android.graphics.Bitmap
import android.os.Build
import com.radzivon.bartoshyk.avif.coder.AvSpeed
import com.radzivon.bartoshyk.avif.coder.AvifChromaSubsampling
import com.radzivon.bartoshyk.avif.coder.AvifEncodingOptions
import com.radzivon.bartoshyk.avif.coder.Coder
import com.radzivon.bartoshyk.avif.coder.PreferredColorConfig
import java.nio.ByteBuffer

/**
 * §26.10.1: AVIF through avif-coder (Apache-2.0 or BSD-3, its own libavif, dav1d and aom; no network). Android can
 * decode AVIF from version 12 only and encode it on none, so this makes Saver copies, and reads an AVIF wherever the
 * platform decoder cannot. Everything stays in memory; the caller wipes what it gets.
 *
 * The native library loads on first use; a phone where it does not load gets null from every call here, so its copies
 * stay JPEG and the platform decoder is all it has.
 */
object AndroidAvif {
    private val coder: Coder? by lazy { runCatching { Coder() }.getOrNull() }

    /** True once the library loaded: this phone can make AVIF copies. */
    val available: Boolean get() = coder != null

    /**
     * [bitmap] as an AVIF at [quality] (0 to 100) and medium speed (DECISIONS 2026-12-24), with no metadata; null when
     * it cannot be made. [bitmap] is the caller's.
     */
    fun encode(bitmap: Bitmap, quality: Int): ByteArray? {
        val c = coder ?: return null
        // §26.10.1: 8-bit 4:2:0 and nothing else; an Ultra HDR photo's gain map stays out of the copy.
        if (Build.VERSION.SDK_INT >= 34 && bitmap.hasGainmap()) bitmap.gainmap = null
        val options = AvifEncodingOptions(quality = quality, chromaSubsampling = AvifChromaSubsampling.YUV420, speed = AvSpeed.MEDIUM)
        return runCatching { c.encodeAvif(bitmap, null, options) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /**
     * The most pixels an AVIF may have to be decoded here: the library decodes it whole before scaling, so the size the
     * caller asks for does not bound its memory. As AndroidReencode's limit (about 96 MB as a bitmap).
     */
    const val MAX_PIXELS = 24_000_000L

    /**
     * [bytes], if an AVIF, decoded to fit [longEdge] (never enlarged), mutable so it can be erased; else null. Null too
     * when the file does not say its size or it is above [MAX_PIXELS].
     */
    fun decode(bytes: ByteArray, longEdge: Int): Bitmap? {
        if (!AvifSniff.isAvif(bytes)) return null
        val c = coder ?: return null
        val (w, h) = target(within(AvifSniff.size(bytes)) ?: return null, longEdge)
        return mutable(runCatching { c.decodeSampled(bytes, w, h, PreferredColorConfig.RGBA_8888) }.getOrNull())
    }

    /** As [decode], from a direct [buffer], read from its start without moving it. */
    fun decode(buffer: ByteBuffer, longEdge: Int): Bitmap? {
        val view = buffer.duplicate().apply { rewind() }
        val n = view.limit()
        if (!AvifSniff.isAvif(n) { view.get(it).toInt() and 0xFF }) return null
        val c = coder ?: return null
        val (w, h) = target(within(AvifSniff.size(n) { view.get(it).toInt() and 0xFF }) ?: return null, longEdge)
        val source = if (view.isDirect) view else return null
        return mutable(runCatching { c.decodeSampled(source, w, h, PreferredColorConfig.RGBA_8888) }.getOrNull())
    }

    private fun within(size: Pair<Int, Int>?): Pair<Int, Int>? = size?.takeIf { it.first.toLong() * it.second <= MAX_PIXELS }

    /** The size to decode at: the photo's fitted inside [longEdge], or 0 × 0 (as it is) when it already fits. */
    internal fun target(size: Pair<Int, Int>, longEdge: Int): Pair<Int, Int> {
        val (w, h) = size
        val s = minOf(1.0, longEdge.toDouble() / maxOf(w, h, 1))
        if (s >= 1.0) return 0 to 0
        return (w * s).toInt().coerceAtLeast(1) to (h * s).toInt().coerceAtLeast(1)
    }

    /**
     * A mutable ARGB_8888 bitmap of [bitmap]. When the library hands back an immutable one, its pixels cannot be erased
     * before it is freed: the same gap as its own native buffers (SECURITY_REVIEW 2026-12-24).
     */
    private fun mutable(bitmap: Bitmap?): Bitmap? {
        if (bitmap == null || (bitmap.isMutable && bitmap.config == Bitmap.Config.ARGB_8888)) return bitmap
        val copy = runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull()
        AndroidThumbnails.wipe(bitmap)
        return copy
    }
}
