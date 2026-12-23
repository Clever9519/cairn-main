package com.cairnlabs.core.scan

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P34.3: the corner model on a phone (written with the joins; run in the next phone check). The model lives in the
 * app's assets (androidApp), so the cases that need it are skipped where this test's own package cannot see them.
 */
class AndroidCornerNetDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun netOrSkip(): AndroidCornerNet {
        val net = AndroidCornerNet.open(context)
        assumeTrue("scan/corners.onnx is not in this package's assets", net != null)
        return net!!
    }

    @Test
    fun bytesThatAreNoModelGiveNoNet() {
        assertNull(AndroidCornerNet.create(ByteArray(64) { 7 }))
    }

    @Test
    fun theModelAnswersEightCornersAndAScoreForAFrame() {
        val net = netOrSkip()
        try {
            val input = FloatArray(CornerModel.SIDE * CornerModel.SIDE * 3) { 0.5f }
            val out = assertNotNull(net.run(input))
            assertEquals(9, out.size)
            assertTrue(out.all { it.isFinite() })
        } finally {
            net.close()
        }
    }

    @Test
    fun aClosedNetAnswersNothingAndClosesTwiceQuietly() {
        val net = netOrSkip()
        net.close()
        assertTrue(net.isClosed)
        assertNull(net.run(FloatArray(CornerModel.SIDE * CornerModel.SIDE * 3)))
        net.close()
    }

    @Test
    fun runAndCloseFromTwoThreadsNeverCrash() {
        val net = netOrSkip()
        val input = FloatArray(CornerModel.SIDE * CornerModel.SIDE * 3) { 0.3f }
        val reader = Thread { repeat(20) { net.run(input) } }
        reader.start()
        Thread.sleep(30)
        net.close()
        reader.join(10_000)
        assertNull(net.run(input))
    }

    @Test
    fun theFinderOnThePhoneFindsADrawnPage() {
        val net = netOrSkip()
        val finder = ScanFinder(net)
        try {
            val w = 480
            val h = 640
            val px = IntArray(w * h) { 0xFF2A2420.toInt() }
            for (y in 80 until 560) for (x in 60 until 420) px[y * w + x] = 0xFFF0EEE8.toInt()
            val q = assertNotNull(finder.find(ScanArgb(px, w, h), thorough = true)).quad
            assertTrue(q.topLeft.x in 0.05f..0.2f && q.bottomRight.y in 0.8f..0.95f, "$q")
        } finally {
            finder.close()
        }
    }
}
