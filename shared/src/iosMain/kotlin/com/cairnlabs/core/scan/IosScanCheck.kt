package com.cairnlabs.core.scan

import com.cairnlabs.core.crypto.KeyCheckResult
import kotlin.time.TimeSource

/**
 * P33.23: two lines for the debug check page and Codemagic's simulator log, with drawn pictures, never the owner's. The
 * number is milliseconds. Worker only.
 *
 * - **Page corners:** the corner model loads, passes [CornerSelfTest], and how long one look takes. "Failed" means that
 *   Apple's Vision is used in its place.
 * - **Scan page:** one page drawn as the editor draws it (1200 pixels, Clean) from a photo as it is held.
 */
internal object IosScanCheck {
    /** Slower than this on the phone, a change in the editor is felt. */
    private const val PAGE_LIMIT_MS = 1_000

    fun run(): List<KeyCheckResult> = listOf(corners(), page())

    private fun corners(): KeyCheckResult {
        val net = CoreMlCorners.open() ?: return KeyCheckResult("Page corners ms", false, -1)
        try {
            val picture = CornerSelfTest.picture(blank = false)
            val start = TimeSource.Monotonic.markNow()
            repeat(LOOKS) { CornerModel.guess(net, picture, mirror = false) }
            return KeyCheckResult("Page corners ms", true, (start.elapsedNow().inWholeMilliseconds / LOOKS).toInt())
        } finally {
            net.close()
        }
    }

    private fun page(): KeyCheckResult {
        val name = "Scan page 1200 px ms"
        val px = IntArray(WIDTH * HEIGHT) { i -> if ((i / WIDTH) % 60 < 8) 0xFF404040.toInt() else 0xFFE8E6E0.toInt() }
        val photo = IosScanImage.fromArgb(px, WIDTH, HEIGHT) ?: return KeyCheckResult(name, false, -1)
        try {
            val quad = ScanQuad.inset(WIDTH, HEIGHT, 0.05f)
            val start = TimeSource.Monotonic.markNow()
            val out = IosScanPlatform().render(photo, quad, CleanUp.CLEAN, ScanModel.PREVIEW_SIDE, emptyList(), false)
            val ms = start.elapsedNow().inWholeMilliseconds.toInt()
            out?.wipe()
            return KeyCheckResult(name, out != null && ms < PAGE_LIMIT_MS, ms)
        } finally {
            photo.wipe()
        }
    }

    private const val LOOKS = 10
    private const val WIDTH = 1754
    private const val HEIGHT = ScanMath.HIGH_SIDE
}
