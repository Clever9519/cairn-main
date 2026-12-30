package com.cairnlabs.core.smart.text

/**
 * Where a PDF page goes in the picture text reading looks at, as Android's PdfRenderer places it: the whole crop box,
 * turned as the page says, its longest side [longSide]. [a] to [ty] turn page points into pixels, y upwards from the
 * bottom left as Core Graphics draws: x' = a x + c y + tx, y' = b x + d y + ty. Plain Kotlin, tested on the PC.
 */
class PdfPagePlace private constructor(
    val width: Int,
    val height: Int,
    val a: Double,
    val b: Double,
    val c: Double,
    val d: Double,
    val tx: Double,
    val ty: Double,
) {
    companion object {
        /** [x], [y], [w], [h]: the crop box in points. [turn]: the page's own turn, clockwise in degrees. Null: nothing to draw. */
        fun of(x: Double, y: Double, w: Double, h: Double, turn: Int, longSide: Int): PdfPagePlace? {
            if (longSide <= 0 || !(w > 0) || !(h > 0) || w.isInfinite() || h.isInfinite() || !x.isFinite() || !y.isFinite()) return null
            val quarter = ((turn / 90) % 4 + 4) % 4
            val pw = if (quarter % 2 == 0) w else h
            val ph = if (quarter % 2 == 0) h else w
            val s = longSide / maxOf(pw, ph)
            val width = (pw * s).toInt().coerceIn(1, longSide)
            val height = (ph * s).toInt().coerceIn(1, longSide)
            return when (quarter) {
                0 -> PdfPagePlace(width, height, s, 0.0, 0.0, s, -x * s, -y * s)
                1 -> PdfPagePlace(width, height, 0.0, -s, s, 0.0, -y * s, (w + x) * s)
                2 -> PdfPagePlace(width, height, -s, 0.0, 0.0, -s, (w + x) * s, (h + y) * s)
                else -> PdfPagePlace(width, height, 0.0, s, -s, 0.0, (h + y) * s, -x * s)
            }
        }
    }
}
