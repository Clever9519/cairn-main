package com.cairnlabs.core.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P33.23: what the iPhone's corner model must answer before it is trusted. */
class CornerSelfTestTest {

    /** A net that answers the drawn page with [page] and the wall with [wall]; it tells them apart by the dark desk. */
    private fun net(page: FloatArray?, wall: FloatArray?) = CornerNet { input -> if (input[0] < 0.5f) page else wall }

    /** Android's own answer to the drawn page (`tools/make_corners_mlmodel.py`). */
    private val android = floatArrayOf(0.2696f, 0.1806f, 0.7356f, 0.1811f, 0.7355f, 0.8452f, 0.2693f, 0.8409f, 8.745f)
    private val nothing = floatArrayOf(0.49f, 0.5f, 0.55f, 0.5f, 0.6f, 0.51f, 0.48f, 0.52f, -7.944f)

    @Test
    fun androidsAnswersPass() = assertTrue(CornerSelfTest.passes(net(android, nothing)))

    @Test
    fun aWrongModelDoesNot() {
        assertFalse(CornerSelfTest.passes(net(null, null)), "it does not run")
        assertFalse(CornerSelfTest.passes(net(android, android)), "a page on the wall")
        assertFalse(CornerSelfTest.passes(net(nothing, nothing)), "no page on the page")
        assertFalse(CornerSelfTest.passes(net(FloatArray(9) { if (it == 0) 0.4f else android[it] }, nothing)), "a corner far off")
        assertFalse(CornerSelfTest.passes(net(FloatArray(9) { Float.NaN }, nothing)))
    }

    @Test
    fun thePicturesAreThoseOfTheTool() {
        val page = CornerSelfTest.picture(blank = false)
        assertEquals(CornerModel.SIDE, page.width)
        fun at(x: Int, y: Int) = page.px[y * page.width + x] and 0xFFFFFF
        assertEquals(0x6E645C, at(59, 100))
        assertEquals(0xECEAE6, at(60, 40))
        assertEquals(0x5A5A5A, at(70, 55))
        assertEquals(0x5A5A5A, at(154, 174))
        assertEquals(0xECEAE6, at(80, 181))
        assertTrue(CornerSelfTest.picture(blank = true).px.all { it and 0xFFFFFF == 0xDEDAD1 })
    }
}
