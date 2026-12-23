package com.cairnlabs.core.scan

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * A point of a page: in the page's own pixels, or (P34, the page finder and the camera's outline) as a share 0..1 of
 * the picture's width and height.
 */
data class ScanPoint(val x: Float, val y: Float)

/**
 * The four corners of the sheet inside a page (P18.6, F6): top-left, top-right, bottom-right, bottom-left. A page's
 * corners ([ScanPage.quad]) are in page pixels; the page finder, the tracker and the camera's outline (P34, from Sealed
 * Scan) use the same type with values 0..1 of the picture ("normalised"). They meet only through [inPixels] and
 * [normalised].
 */
data class ScanQuad(val topLeft: ScanPoint, val topRight: ScanPoint, val bottomRight: ScanPoint, val bottomLeft: ScanPoint) {
    fun corner(index: Int): ScanPoint = when (index) {
        0 -> topLeft
        1 -> topRight
        2 -> bottomRight
        3 -> bottomLeft
        else -> throw IndexOutOfBoundsException("corner $index")
    }

    fun with(index: Int, point: ScanPoint): ScanQuad = when (index) {
        0 -> copy(topLeft = point)
        1 -> copy(topRight = point)
        2 -> copy(bottomRight = point)
        3 -> copy(bottomLeft = point)
        else -> throw IndexOutOfBoundsException("corner $index")
    }

    /**
     * The same four points with the labels turned a quarter clockwise: what was the bottom-left corner is now the
     * top-left, so the saved page comes out turned 90 degrees clockwise (and upright and on its side swap).
     */
    fun rotated(): ScanQuad = ScanQuad(topLeft = bottomLeft, topRight = topLeft, bottomRight = topRight, bottomLeft = bottomRight)

    /** The four corners in corner order. */
    val points: List<ScanPoint> get() = listOf(topLeft, topRight, bottomRight, bottomLeft)

    /** Every x times [sx] and every y times [sy]. */
    fun scaled(sx: Float, sy: Float): ScanQuad = ScanQuad(
        ScanPoint(topLeft.x * sx, topLeft.y * sy), ScanPoint(topRight.x * sx, topRight.y * sy),
        ScanPoint(bottomRight.x * sx, bottomRight.y * sy), ScanPoint(bottomLeft.x * sx, bottomLeft.y * sy),
    )

    /** A straight blend towards [other]: [t] 0 is this, 1 is [other]. */
    fun lerp(other: ScanQuad, t: Float): ScanQuad = ScanQuad(
        lerp(topLeft, other.topLeft, t), lerp(topRight, other.topRight, t),
        lerp(bottomRight, other.bottomRight, t), lerp(bottomLeft, other.bottomLeft, t),
    )

    /** These pixel corners of a [width] x [height] picture as shares 0..1 of it. */
    fun normalised(width: Int, height: Int): ScanQuad = scaled(1f / width, 1f / height)

    /** These normalised (0..1) corners in the pixels of a [width] x [height] picture. */
    fun inPixels(width: Int, height: Int): ScanQuad = scaled(width.toFloat(), height.toFloat())

    /** x0, y0, x1, y1, ... in corner order: the source points `Matrix.setPolyToPoly` takes. */
    fun toArray(): FloatArray = floatArrayOf(
        topLeft.x, topLeft.y, topRight.x, topRight.y, bottomRight.x, bottomRight.y, bottomLeft.x, bottomLeft.y,
    )

    companion object {
        /** The whole picture in normalised corners (0..1). */
        val UNIT = ScanQuad(ScanPoint(0f, 0f), ScanPoint(1f, 0f), ScanPoint(1f, 1f), ScanPoint(0f, 1f))

        private fun lerp(a: ScanPoint, b: ScanPoint, t: Float) = ScanPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

        /** The whole photo, corner to corner: where a new page's corners start (P32.1), so it is kept as taken. */
        fun full(width: Int, height: Int): ScanQuad = inset(width, height, 0f)

        /** The whole page less a [margin] (a fraction of each side) all round: where the corners start. */
        fun inset(width: Int, height: Int, margin: Float = 0.05f): ScanQuad {
            val l = width * margin
            val t = height * margin
            val r = width - l
            val b = height - t
            return ScanQuad(ScanPoint(l, t), ScanPoint(r, t), ScanPoint(r, b), ScanPoint(l, b))
        }
    }
}

/** The corner maths of the scanner (P18.6), apart from any bitmap, so the JVM tests reach it. */
object ScanMath {
    /** The longest side of a page saved at Standard quality: A4 at 200 dpi (P18.6 fix round; F6 said 300 dpi, 2,480 px). */
    const val MAX_SIDE = 1654

    /**
     * The longest side of a page saved at High quality (P21.34), about A4 at 283 dpi and twice the pixels of
     * [MAX_SIDE]; also the side a page is held at, since the quality is chosen after the shots.
     */
    const val HIGH_SIDE = 2339

    /** The quadrilateral may not be smaller than this share of the page. */
    const val MIN_AREA_FRACTION = 0.02f

    /** The long side over the short side of an A4 sheet. */
    const val A4_RATIO = 1.41421356f

    /** The size [width] x [height] shrunk to fit [maxSide] on its long side, never enlarged. */
    fun fit(width: Int, height: Int, maxSide: Int = MAX_SIDE): Pair<Int, Int> {
        val long = maxOf(width, height)
        if (long <= maxSide) return width to height
        val scale = maxSide.toFloat() / long
        return maxOf(1, (width * scale).roundToInt()) to maxOf(1, (height * scale).roundToInt())
    }

    /** The shoelace area, always positive. */
    fun area(q: ScanQuad): Float {
        val p = listOf(q.topLeft, q.topRight, q.bottomRight, q.bottomLeft)
        var sum = 0f
        for (i in p.indices) {
            val a = p[i]
            val b = p[(i + 1) % 4]
            sum += a.x * b.y - b.x * a.y
        }
        return abs(sum) / 2f
    }

    /** Whether the four corners, in order, turn the same way at every corner (no bow tie, no dent, no flat corner). */
    fun isConvex(q: ScanQuad): Boolean {
        val p = listOf(q.topLeft, q.topRight, q.bottomRight, q.bottomLeft)
        var sign = 0
        for (i in p.indices) {
            val a = p[i]
            val b = p[(i + 1) % 4]
            val c = p[(i + 2) % 4]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            val s = if (cross > 0f) 1 else if (cross < 0f) -1 else return false
            if (sign == 0) sign = s else if (s != sign) return false
        }
        return true
    }

    /** Convex, inside the [width] x [height] page, and not tiny. */
    fun isUsable(q: ScanQuad, width: Int, height: Int): Boolean {
        for (i in 0..3) {
            val c = q.corner(i)
            if (c.x.isNaN() || c.y.isNaN() || c.x < 0f || c.y < 0f || c.x > width || c.y > height) return false
        }
        return isConvex(q) && area(q) >= MIN_AREA_FRACTION * width * height
    }

    /** Sealed Scan's check for a normalised quad (P34): convex, on the picture (a hair's leeway) and at least [minArea] of it. */
    fun isUsableNormalised(q: ScanQuad, minArea: Float = MIN_AREA_FRACTION): Boolean {
        for (p in q.points) {
            if (p.x.isNaN() || p.y.isNaN() || p.x < -0.001f || p.y < -0.001f || p.x > 1.001f || p.y > 1.001f) return false
        }
        return isConvex(q) && area(q) >= minArea
    }

    /** The middle of side [side] (0 top, 1 right, 2 bottom, 3 left: corner i to corner i + 1). */
    fun sideMid(q: ScanQuad, side: Int): ScanPoint {
        val a = q.corner(side)
        val b = q.corner((side + 1) % 4)
        return ScanPoint((a.x + b.x) / 2f, (a.y + b.y) / 2f)
    }

    /** Four loose points put in corner order: top-left, top-right, bottom-right, bottom-left (from Sealed Scan, P34). */
    fun order(points: List<ScanPoint>): ScanQuad {
        require(points.size == 4)
        val cx = points.sumOf { it.x.toDouble() }.toFloat() / 4
        val cy = points.sumOf { it.y.toDouble() }.toFloat() / 4
        // Sorted by angle round the centre (y grows downwards, so this goes clockwise on screen), from the top-left.
        val sorted = points.sortedBy { atan2((it.y - cy).toDouble(), (it.x - cx).toDouble()) }
        val first = sorted.indices.minBy { sorted[it].x + sorted[it].y }
        val r = List(4) { sorted[(first + it) % 4] }
        return ScanQuad(r[0], r[1], r[2], r[3])
    }

    /**
     * Corner [index] dragged to ([x], [y]), kept on the page. A move that would leave the shape crossed over or tiny
     * is not made: the corner stays where it was, and [q] comes back unchanged.
     */
    fun dragCorner(q: ScanQuad, index: Int, x: Float, y: Float, width: Int, height: Int): ScanQuad {
        if (x.isNaN() || y.isNaN()) return q
        val moved = q.with(index, ScanPoint(x.coerceIn(0f, width.toFloat()), y.coerceIn(0f, height.toFloat())))
        return if (isUsable(moved, width, height)) moved else q
    }

    /**
     * Edge [edge] of [q] (edge i joins corner i and corner (i + 1) % 4: top, right, bottom, left) moved by the finger
     * movement ([dx], [dy]) in page pixels (P32.8). Only the part of the movement across the edge counts: it is
     * projected on the edge's normal, so both ends of the edge move the same distance, the edge stays straight and
     * keeps its angle, and a movement along it does nothing. A shift that would take either end off the page is cut
     * short so both stay on it. A move that would leave the shape crossed over or tiny is not made: [q] comes back
     * unchanged (use [shiftEdge] to tell that from a move of nothing).
     */
    fun dragEdge(q: ScanQuad, edge: Int, dx: Float, dy: Float, width: Int, height: Int): ScanQuad =
        shiftEdge(q, edge, dx, dy, width, height) ?: q

    /** [dragEdge], but null when the move is refused (not a number, no room on the page, crossed over or tiny). */
    fun shiftEdge(q: ScanQuad, edge: Int, dx: Float, dy: Float, width: Int, height: Int): ScanQuad? {
        if (dx.isNaN() || dy.isNaN() || edge !in 0..3) return null
        val next = (edge + 1) % 4
        val a = q.corner(edge)
        val b = q.corner(next)
        val length = dist(a, b)
        if (!(length > 0f)) return null
        // The unit normal; its sign does not matter, the projection is the same either way.
        val nx = -(b.y - a.y) / length
        val ny = (b.x - a.x) / length
        // The range of shifts along the normal that keep both ends on the page.
        var lo = -Float.MAX_VALUE
        var hi = Float.MAX_VALUE
        for (p in listOf(a, b)) {
            if (nx != 0f) {
                val s0 = (0f - p.x) / nx
                val s1 = (width - p.x) / nx
                lo = maxOf(lo, minOf(s0, s1))
                hi = minOf(hi, maxOf(s0, s1))
            }
            if (ny != 0f) {
                val s0 = (0f - p.y) / ny
                val s1 = (height - p.y) / ny
                lo = maxOf(lo, minOf(s0, s1))
                hi = minOf(hi, maxOf(s0, s1))
            }
        }
        if (lo > hi) return null
        val shift = (dx * nx + dy * ny).coerceIn(lo, hi)
        fun onPage(p: ScanPoint) = ScanPoint((p.x + shift * nx).coerceIn(0f, width.toFloat()), (p.y + shift * ny).coerceIn(0f, height.toFloat()))
        val moved = q.with(edge, onPage(a)).with(next, onPage(b))
        // Shifted past the opposite edge the sheet would be turned inside out (still convex, but mirrored): not made.
        val turnedInsideOut = signedArea(moved) * signedArea(q) <= 0f
        return if (!turnedInsideOut && isUsable(moved, width, height)) moved else null
    }

    private fun signedArea(q: ScanQuad): Float {
        val p = listOf(q.topLeft, q.topRight, q.bottomRight, q.bottomLeft)
        var sum = 0f
        for (i in p.indices) sum += p[i].x * p[(i + 1) % 4].y - p[(i + 1) % 4].x * p[i].y
        return sum
    }

    /** The distance from [a] to [b]. */
    fun dist(a: ScanPoint, b: ScanPoint): Float = hypot(a.x - b.x, a.y - b.y)

    /** Whether the sheet in [q] is wider than tall, going by the mean of its two pairs of opposite sides. */
    fun isLandscape(q: ScanQuad): Boolean {
        val across = (dist(q.topLeft, q.topRight) + dist(q.bottomLeft, q.bottomRight)) / 2f
        val down = (dist(q.topLeft, q.bottomLeft) + dist(q.topRight, q.bottomRight)) / 2f
        return across > down
    }

    /**
     * A sheet this close to A4's short-over-long (0.707) is taken as A4, so a sheet of A4 photographed a little
     * slanted comes out exactly A4 (P20.3).
     */
    const val A4_SNAP = 0.04f

    /** The narrowest page kept, short side over long side: a strip thinner than this is widened to it (P20.3). */
    const val MIN_SHAPE = 0.1f

    /**
     * The short side over the long side of the sheet in [q], from the mean of each pair of opposite sides (P20.3):
     * a receipt stays long and narrow, a card stays card-shaped. Near A4 it is A4 ([A4_SNAP]).
     */
    fun shapeOf(q: ScanQuad): Float {
        val across = (dist(q.topLeft, q.topRight) + dist(q.bottomLeft, q.bottomRight)) / 2f
        val down = (dist(q.topLeft, q.bottomLeft) + dist(q.topRight, q.bottomRight)) / 2f
        val long = maxOf(across, down)
        if (!(long > 0f)) return 1f / A4_RATIO
        val shape = (minOf(across, down) / long).coerceIn(MIN_SHAPE, 1f)
        return if (abs(shape - 1f / A4_RATIO) <= A4_SNAP) 1f / A4_RATIO else shape
    }

    /**
     * The saved page's size: the sheet's own shape ([shapeOf]), upright or on its side as [q] is, with [longSide] on
     * the long side. Until P20.3 every page was made A4-shaped, which squashed a receipt.
     */
    fun outputSize(q: ScanQuad, longSide: Int = MAX_SIDE): Pair<Int, Int> {
        val long = longSide.coerceAtLeast(2)
        val short = maxOf(1, (long * shapeOf(q)).roundToInt())
        return if (isLandscape(q)) long to short else short to long
    }

    /** The corners of a [width] x [height] rectangle in corner order: the destination points for the polygon map. */
    fun rectPoints(width: Int, height: Int): FloatArray =
        floatArrayOf(0f, 0f, width.toFloat(), 0f, width.toFloat(), height.toFloat(), 0f, height.toFloat())

    /**
     * The projective map that takes the four [src] points onto the four [dst] points (x0, y0, x1, y1, ...): what
     * `Matrix.setPolyToPoly` makes on the phone. Nine numbers, row by row, the last one 1. Null if the points are
     * degenerate. Used by the tests as the reference for the points the renderer hands to Android.
     */
    fun homography(src: FloatArray, dst: FloatArray): DoubleArray? {
        require(src.size == 8 && dst.size == 8) { "four points each" }
        val a = Array(8) { DoubleArray(9) }
        for (i in 0..3) {
            val x = src[2 * i].toDouble()
            val y = src[2 * i + 1].toDouble()
            val u = dst[2 * i].toDouble()
            val v = dst[2 * i + 1].toDouble()
            a[2 * i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
            a[2 * i + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
        }
        for (col in 0 until 8) {
            var pivot = col
            for (r in col + 1 until 8) if (abs(a[r][col]) > abs(a[pivot][col])) pivot = r
            if (abs(a[pivot][col]) < 1e-9) return null
            val t = a[col]
            a[col] = a[pivot]
            a[pivot] = t
            for (r in 0 until 8) {
                if (r == col) continue
                val f = a[r][col] / a[col][col]
                if (f == 0.0) continue
                for (c in col until 9) a[r][c] -= f * a[col][c]
            }
        }
        return DoubleArray(9) { if (it == 8) 1.0 else a[it][8] / a[it][it] }
    }

    /** ([x], [y]) through [h] (from [homography]). */
    fun map(h: DoubleArray, x: Float, y: Float): ScanPoint {
        val w = h[6] * x + h[7] * y + h[8]
        return ScanPoint(((h[0] * x + h[1] * y + h[2]) / w).toFloat(), ((h[3] * x + h[4] * y + h[5]) / w).toFloat())
    }

    /** The magnifier's source square: [size] page pixels wide, centred on [p] and moved to stay inside the page. */
    fun magnifierOrigin(p: ScanPoint, size: Float, width: Int, height: Int): ScanPoint {
        val half = size / 2f
        val x = (p.x - half).coerceIn(0f, maxOf(0f, width - size))
        val y = (p.y - half).coerceIn(0f, maxOf(0f, height - size))
        return ScanPoint(x, y)
    }
}
