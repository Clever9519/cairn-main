package com.cairnlabs.core.media

import com.cairnlabs.core.crypto.KeyCheckResult
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import platform.posix.free
import platform.posix.malloc
import platform.posix.memset
import kotlin.time.TimeSource

/**
 * Two timings for the debug check page and Codemagic's simulator log (P33.6, build 7), with a made-up picture, never
 * the owner's: the viewer's decode of a 12 MP photo, and the byte-by-byte copy of 48 MB that it used to make. Each
 * line is a [KeyCheckResult] whose number is milliseconds. Worker only.
 */
@OptIn(ExperimentalForeignApi::class)
internal object IosPhotoTiming {
    /** The size of an iPhone 12 photo. */
    private const val WIDTH = 4032
    private const val HEIGHT = 3024

    /** Slower than this, the viewer would show the square thumbnail first (decision in docs/ios/CHECKS.md). */
    private const val DECODE_LIMIT_MS = 1_000

    fun run(): List<KeyCheckResult> = listOf(decode(), oldCopy())

    private fun decode(): KeyCheckResult {
        val jpeg = IosImages.sampleJpeg(WIDTH, HEIGHT) ?: return KeyCheckResult("Photo decode 4032x3024 ms", false, -1)
        val start = TimeSource.Monotonic.markNow()
        val bitmap = IosImages.decode(jpeg, IosPhotos.MAX_EDGE)
        val ms = start.elapsedNow().inWholeMilliseconds.toInt()
        val right = bitmap != null && bitmap.width == WIDTH && bitmap.height == HEIGHT
        bitmap?.close()
        return KeyCheckResult("Photo decode 4032x3024 ms", right && ms < DECODE_LIMIT_MS, ms)
    }

    /** The old way, for comparison: `readBytes` of the same 48 MB. Always "passed": it only reports the time. */
    private fun oldCopy(): KeyCheckResult {
        val size = WIDTH * HEIGHT * 4
        val buffer = malloc(size.convert()) ?: return KeyCheckResult("Old byte copy 48 MB ms", false, -1)
        try {
            memset(buffer, 0, size.convert())
            val start = TimeSource.Monotonic.markNow()
            val copy = buffer.reinterpret<ByteVar>().readBytes(size)
            val ms = start.elapsedNow().inWholeMilliseconds.toInt()
            return KeyCheckResult("Old byte copy 48 MB ms", copy.size == size, ms)
        } finally {
            free(buffer)
        }
    }
}
