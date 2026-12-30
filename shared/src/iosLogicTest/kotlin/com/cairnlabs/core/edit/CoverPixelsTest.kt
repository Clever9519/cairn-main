package com.cairnlabs.core.edit

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Cover tool's pixels on iPhone: nothing of what is under a box is left. */
class CoverPixelsTest {
    private class Picture(val width: Int, val height: Int) {
        /** Every pixel different, no colour byte 0, so what survived can be told apart. */
        val pixels = ByteArray(width * height * 4) { (1 + (it * 7 + it / 13) % 254).toByte() }
        val original = pixels.copyOf()
        val boxes = mutableListOf<ByteArray>()

        fun draw(vararg covers: Cover) = CoverPixels.draw(
            covers.toList(), width, height,
            read = { r ->
                ByteArray(r.width * r.height * 4).also { box ->
                    for (y in 0 until r.height) {
                        val from = ((r.top + y) * width + r.left) * 4
                        pixels.copyInto(box, y * r.width * 4, from, from + r.width * 4)
                    }
                    boxes += box
                }
            },
            write = { r, box ->
                for (y in 0 until r.height) box.copyInto(pixels, ((r.top + y) * width + r.left) * 4, y * r.width * 4, (y + 1) * r.width * 4)
            },
        )

        fun pixel(x: Int, y: Int, from: ByteArray = pixels): List<Int> =
            (0 until 4).map { from[(y * width + x) * 4 + it].toInt() and 0xFF }
    }

    private val box = NormRect(0.25f, 0.25f, 0.75f, 0.5f)

    @Test
    fun aSolidBoxLeavesNothingUnderItAndTouchesNothingElse() {
        val p = Picture(40, 40)
        p.draw(Cover(box, coarse = false))
        for (y in 0 until 40) {
            for (x in 0 until 40) {
                val inside = x in 10 until 30 && y in 10 until 20
                assertEquals(if (inside) listOf(0, 0, 0, 255) else p.pixel(x, y, p.original), p.pixel(x, y), "$x,$y")
            }
        }
        assertTrue(p.boxes.all { b -> b.all { it == 0.toByte() } }, "the copies are zeroed")
    }

    @Test
    fun coarsePixelsAreTheAverageOfWhatWasUnderThem() {
        val p = Picture(40, 40)
        p.draw(Cover(NormRect.FULL, coarse = true))
        val side = CoverMath.blockSide(40, 40)
        assertEquals(8, side)
        for (top in 0 until 40 step side) {
            for (left in 0 until 40 step side) {
                val sums = IntArray(3)
                for (y in top until top + side) for (x in left until left + side) for (c in 0 until 3) sums[c] += p.pixel(x, y, p.original)[c]
                val average = sums.map { it / (side * side) } + 255
                for (y in top until top + side) for (x in left until left + side) assertEquals(average, p.pixel(x, y), "$x,$y")
            }
        }
    }

    @Test
    fun aBlockCutByTheEdgeIsAveragedOverItsOwnPixels() {
        val p = Picture(11, 9)
        p.draw(Cover(NormRect.FULL, coarse = true))
        var red = 0
        for (x in 8 until 11) red += p.pixel(x, 8, p.original)[0]
        for (x in 8 until 11) assertEquals(red / 3, p.pixel(x, 8)[0])
    }

    @Test
    fun coversGoWhereTheyFallInTheCroppedAndTurnedPicture() {
        // A box over the top left of the picture as shown, then cropped to the left half: measured on what is saved.
        val boxes = CoverMath.inCrop(listOf(Cover(NormRect(0f, 0f, 0.25f, 0.5f), coarse = false)), NormRect(0f, 0f, 0.5f, 1f))
        val saved = Picture(20, 20)
        saved.draw(*boxes.toTypedArray())
        assertEquals(listOf(0, 0, 0, 255), saved.pixel(9, 9))
        assertEquals(saved.pixel(10, 0, saved.original), saved.pixel(10, 0))
        assertEquals(saved.pixel(0, 10, saved.original), saved.pixel(0, 10))
    }

    @Test
    fun noCoversChangeNothing() {
        val p = Picture(10, 10)
        p.draw()
        assertContentEquals(p.original, p.pixels)
    }
}
