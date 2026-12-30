package com.cairnlabs.core.media

import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThumbnailFitTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun theFirstAttemptThatFitsIsKeptAndTheOthersAreWiped() {
        val tried = mutableListOf<Pair<Int, Int>>()
        val rejected = mutableListOf<ByteArray>()
        val result = ThumbnailFit.fit { edge, quality ->
            tried += edge to quality
            // Too big until quality 60 at 384.
            val size = if (quality > 60) ThumbnailFit.MAX_BYTES + 1 else 30_000
            ByteArray(size) { 7 }.also { if (size > ThumbnailFit.MAX_BYTES) rejected += it }
        }
        assertEquals(listOf(384 to 80, 384 to 70, 384 to 60), tried)
        assertEquals(30_000, result!!.size)
        assertTrue(rejected.all { bytes -> bytes.all { it == 0.toByte() } }, "rejected plaintext is wiped")
    }

    @Test
    fun theSizeStepsDownAfterTheQuality() {
        val tried = mutableListOf<Pair<Int, Int>>()
        ThumbnailFit.fit { edge, quality ->
            tried += edge to quality
            ByteArray(if (edge > 256) ThumbnailFit.MAX_BYTES + 1 else 100)
        }
        assertEquals(ThumbnailFit.ATTEMPTS, tried)
    }

    @Test
    fun nothingFitsGivesNull() {
        assertNull(ThumbnailFit.fit { _, _ -> ByteArray(ThumbnailFit.MAX_BYTES + 1) })
    }

    @Test
    fun exactlyOneChunkFits() {
        assertEquals(ThumbnailFit.MAX_BYTES, ThumbnailFit.fit { _, _ -> ByteArray(ThumbnailFit.MAX_BYTES) }!!.size)
    }

    @Test
    fun decodeSizeKeepsTheShortSideAtTheEdgeAndNeverEnlarges() {
        assertEquals(512 to 384, ThumbnailFit.decodeSize(4000, 3000))
        assertEquals(384 to 682, ThumbnailFit.decodeSize(3024, 5376))
        assertEquals(200 to 100, ThumbnailFit.decodeSize(200, 100))
        assertEquals(384 to 384, ThumbnailFit.decodeSize(1000, 1000))
    }
}
