package com.cairnlabs.core.scan

import kotlin.test.Test
import kotlin.test.assertEquals

/** P18.6 fix round (review I1): the PDF's size is guessed before Save. P32.1: JPEG pages; P34: B&W as grey PNG. */
class ScanEstimateTest {

    @Test
    fun aPageInOriginalOrGreyIsMuchBiggerThanOneInBlackAndWhite() {
        assertEquals(ScanEstimate.COLOUR_PAGE_BYTES, ScanEstimate.bytes(listOf(CleanUp.ORIGINAL)))
        assertEquals(ScanEstimate.COLOUR_PAGE_BYTES, ScanEstimate.bytes(listOf(CleanUp.GREY)), "Grey is a JPEG as colour is")
        assertEquals(ScanEstimate.BLACK_WHITE_PAGE_BYTES, ScanEstimate.bytes(listOf(CleanUp.BLACK_WHITE)))
        assertEquals(
            2 * ScanEstimate.COLOUR_PAGE_BYTES + ScanEstimate.BLACK_WHITE_PAGE_BYTES,
            ScanEstimate.bytes(listOf(CleanUp.ORIGINAL, CleanUp.BLACK_WHITE, CleanUp.GREY)),
        )
        assertEquals(0, ScanEstimate.bytes(emptyList()))
    }

    @Test
    fun theVerdictChangesAtSixtyAndNinetyMegabytes() {
        val mb = 1L shl 20
        assertEquals(ScanEstimate.Verdict.OK, ScanEstimate.verdict(0))
        assertEquals(ScanEstimate.Verdict.OK, ScanEstimate.verdict(60 * mb - 1))
        assertEquals(ScanEstimate.Verdict.WARN, ScanEstimate.verdict(60 * mb))
        assertEquals(ScanEstimate.Verdict.WARN, ScanEstimate.verdict(90 * mb))
        assertEquals(ScanEstimate.Verdict.TOO_LARGE, ScanEstimate.verdict(90 * mb + 1))
    }

    @Test
    fun theLimitsOfASessionStayInsideWhatTheReaderOpens() {
        // The most a scan can hold, in the worst clean-up for each case, never passes the reader's 100 MB.
        val thirtyColour = ScanEstimate.bytes(List(ScanSession.MAX_PAGES) { CleanUp.ORIGINAL })
        assertEquals(ScanEstimate.Verdict.OK, ScanEstimate.verdict(thirtyColour), "P32.2: 30 colour pages save without a question")
        val thirtyHigh = ScanEstimate.bytes(List(ScanSession.MAX_PAGES) { CleanUp.ORIGINAL }, ScanQuality.HIGH)
        assertEquals(ScanEstimate.Verdict.OK, ScanEstimate.verdict(thirtyHigh), "even at High")
        assertEquals(30, ScanSession.MAX_PAGES)
    }

    @Test
    fun highQualityIsAboutTwiceTheSizeAndCleanWeighsAsColourDoes() {
        val pages = listOf(CleanUp.CLEAN, CleanUp.BLACK_WHITE)
        assertEquals(ScanEstimate.COLOUR_PAGE_BYTES + ScanEstimate.BLACK_WHITE_PAGE_BYTES, ScanEstimate.bytes(pages))
        assertEquals(2 * ScanEstimate.bytes(pages), ScanEstimate.bytes(pages, ScanQuality.HIGH))
        // High is twice the pixels of Standard, near enough.
        val times = ScanMath.HIGH_SIDE.toDouble() * ScanMath.HIGH_SIDE / (ScanMath.MAX_SIDE.toDouble() * ScanMath.MAX_SIDE)
        assertEquals(2.0, times, 0.01)
    }

    @Test
    fun theSizeOnTheSavePageReadsAsAboutSoManyMegabytes() {
        val mb = 1L shl 20
        assertEquals("About 0.1 MB", ScanEstimate.label(0))
        assertEquals("About 0.4 MB", ScanEstimate.label(ScanEstimate.BLACK_WHITE_PAGE_BYTES))
        assertEquals("About 0.9 MB", ScanEstimate.label(ScanEstimate.COLOUR_PAGE_BYTES))
        assertEquals("About 1.7 MB", ScanEstimate.label(2 * ScanEstimate.COLOUR_PAGE_BYTES))
        assertEquals("About 10 MB", ScanEstimate.label(10 * mb))
        assertEquals("About 13 MB", ScanEstimate.label(15 * ScanEstimate.COLOUR_PAGE_BYTES))
    }

    @Test
    fun megabytesRoundUp() {
        assertEquals(1, ScanEstimate.megabytes(1))
        assertEquals(13, ScanEstimate.megabytes(15 * ScanEstimate.COLOUR_PAGE_BYTES))
    }
}
