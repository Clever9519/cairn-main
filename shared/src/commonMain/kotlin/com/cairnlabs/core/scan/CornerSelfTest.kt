package com.cairnlabs.core.scan

import kotlin.math.abs

/**
 * P33.23: two drawn pictures with known answers, shown to a freshly loaded corner model before it is trusted. The
 * iPhone's model is Android's network rewritten for Core ML, which runs it on whichever chip it likes, and only an
 * iPhone can say how that went. The same two pictures are checked against ONNX Runtime in `tools/make_corners_mlmodel.py`.
 */
object CornerSelfTest {
    private const val LEFT = 60
    private const val TOP = 40
    private const val RIGHT = 165
    private const val BOTTOM = 190

    /** How far a corner may be from where it was drawn, in pixels of 224. */
    private const val NEAR = 8f

    /** A sheet of paper with lines of writing on a dark desk, or with [blank] a plain wall. */
    fun picture(blank: Boolean): ScanArgb {
        val side = CornerModel.SIDE
        val px = IntArray(side * side) { i ->
            val x = i % side
            val y = i / side
            when {
                blank -> argb(222, 218, 209)
                x !in LEFT until RIGHT || y !in TOP until BOTTOM -> argb(110, 100, 92)
                x in 70 until 155 && y in 55 until 180 && (y - 55) % 9 < 3 -> argb(90, 90, 90)
                else -> argb(236, 234, 230)
            }
        }
        return ScanArgb(px, side, side)
    }

    /** [net] finds the drawn page where it is, and nothing on the wall. */
    fun passes(net: CornerNet): Boolean {
        val page = CornerModel.guess(net, picture(blank = false), mirror = false) ?: return false
        val drawn = intArrayOf(LEFT, TOP, RIGHT, TOP, RIGHT, BOTTOM, LEFT, BOTTOM)
        if (page.confidence < 0.9f || drawn.indices.any { abs(page.corners[it] - drawn[it]) > NEAR }) return false
        val wall = CornerModel.guess(net, picture(blank = true), mirror = false) ?: return false
        return wall.confidence < 0.1f
    }

    private fun argb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}
