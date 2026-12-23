package com.cairnlabs.core.scan

/**
 * How big the PDF of a scan will be, guessed from its pages before Save (P18.6 fix round, review I1). Since P32.1 our
 * own [ScanPdfWriter] stores a page as a JPEG (under a megabyte) for every look but B&W; since P34 a B&W page is an
 * 8-bit grey PNG (lossless, mostly white, so still well under a colour page, but larger than the one bit a pixel it was
 * before). High quality (P21.34) draws every page with twice the pixels, so about twice the size. The constants are
 * checked against real encodes of drawn pages, for every look at both qualities, by `ScanPdfJvmTest`. The vault's reader opens a
 * PDF only up to 100 MB, and the whole PDF is built in memory, so a scan that would be too large is refused before
 * the work is done, and a large one is asked about.
 */
object ScanEstimate {
    private const val MB = 1L shl 20

    /** High quality: pages with about twice the pixels. */
    private const val HIGH_TIMES = 2

    /**
     * P34, Small (1,240 px, JPEG 70): about 0.56 of Standard's pixels, colour pages at a lower JPEG quality, so half of
     * Standard's guess still stays above the real size (the guesses are already about twice what is measured).
     */
    private const val SMALL_DIVISOR = 2

    /** A page in any look but B&W, at Standard quality: a JPEG, a deliberately high guess (0.9 MB; measured up to 0.35 MB). */
    const val COLOUR_PAGE_BYTES = 900_000L

    /** A B&W page, an 8-bit grey PNG (P34): 0.4 MB, a high guess (measured up to 0.2 MB, a photo in B&W). */
    const val BLACK_WHITE_PAGE_BYTES = 400_000L

    /** From this size the owner is asked first. */
    const val WARN_BYTES = 60 * MB

    /** Over this size the scan is not saved: it would not open in the vault's reader. */
    const val REFUSE_BYTES = 90 * MB

    enum class Verdict { OK, WARN, TOO_LARGE }

    fun bytes(cleanUps: List<CleanUp>, quality: ScanQuality = ScanQuality.STANDARD): Long {
        val standard = cleanUps.sumOf { if (it == CleanUp.BLACK_WHITE) BLACK_WHITE_PAGE_BYTES else COLOUR_PAGE_BYTES }
        return when (quality) {
            ScanQuality.SMALL -> standard / SMALL_DIVISOR
            ScanQuality.STANDARD -> standard
            ScanQuality.HIGH -> standard * HIGH_TIMES
        }
    }

    /** "About 4.3 MB": one decimal under 10 MB, whole megabytes from there, never "0 MB". */
    fun label(bytes: Long): String {
        val tenths = maxOf(1, (bytes * 10 + MB / 2) / MB)
        return if (tenths < 100) "About ${tenths / 10}.${tenths % 10} MB" else "About ${(tenths + 5) / 10} MB"
    }

    fun verdict(bytes: Long): Verdict = when {
        bytes > REFUSE_BYTES -> Verdict.TOO_LARGE
        bytes >= WARN_BYTES -> Verdict.WARN
        else -> Verdict.OK
    }

    /** Whole megabytes, rounded up, for the question. */
    fun megabytes(bytes: Long): Long = (bytes + MB - 1) / MB

    const val TOO_LARGE_TEXT = "This scan is too large to save in one file. Remove some pages or use Black and white."

    /** Why a scan of this [quality] was refused. */
    fun tooLargeText(quality: ScanQuality): String =
        if (quality == ScanQuality.HIGH) {
            "This scan is too large to save in one file. Use Standard quality, remove some pages or use Black and white."
        } else {
            TOO_LARGE_TEXT
        }
}
