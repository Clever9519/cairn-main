package com.cairnlabs.core.edit

/**
 * The pixels under the Cover tool's boxes on iPhone, as Android's `AndroidPhotoRenderer.cover`: in plain Kotlin, so the
 * JVM tests prove what is left. A picture is 4 bytes a pixel, red, green, blue and one spare byte (alpha). A solid box
 * is black; coarse pixels are each the average of the pixels under them ([CoverMath.blockSide]). The pixels are written
 * over: nothing of what was covered is kept.
 */
object CoverPixels {
    /**
     * Draws [covers], measured on a [width] x [height] picture, in their order. [read] copies one rectangle of the
     * picture, row after row with no gap; [write] puts it back. Each copy is zeroed after. [read] and [write] must
     * throw if they cannot: a box is never skipped.
     */
    fun draw(covers: List<Cover>, width: Int, height: Int, read: (PixelRect) -> ByteArray, write: (PixelRect, ByteArray) -> Unit) {
        for (c in covers) {
            val rect = CropMath.toPixels(c.rect, width, height)
            val box = read(rect)
            try {
                require(box.size == rect.width * rect.height * 4) { "wrong box" }
                if (c.coarse) coarse(box, rect.width, rect.height) else solid(box)
                write(rect, box)
            } finally {
                box.fill(0)
            }
        }
    }

    private fun solid(box: ByteArray) {
        var i = 0
        while (i < box.size) {
            box[i] = 0
            box[i + 1] = 0
            box[i + 2] = 0
            box[i + 3] = -1
            i += 4
        }
    }

    private fun coarse(box: ByteArray, width: Int, height: Int) {
        val side = CoverMath.blockSide(width, height)
        var top = 0
        while (top < height) {
            var left = 0
            while (left < width) {
                val endX = minOf(left + side, width)
                val endY = minOf(top + side, height)
                var r = 0L
                var g = 0L
                var b = 0L
                for (y in top until endY) {
                    for (x in left until endX) {
                        val at = (y * width + x) * 4
                        r += box[at].toInt() and 0xFF
                        g += box[at + 1].toInt() and 0xFF
                        b += box[at + 2].toInt() and 0xFF
                    }
                }
                val n = ((endX - left) * (endY - top)).toLong()
                val red = (r / n).toByte()
                val green = (g / n).toByte()
                val blue = (b / n).toByte()
                for (y in top until endY) {
                    for (x in left until endX) {
                        val at = (y * width + x) * 4
                        box[at] = red
                        box[at + 1] = green
                        box[at + 2] = blue
                        box[at + 3] = -1
                    }
                }
                left += side
            }
            top += side
        }
    }
}
