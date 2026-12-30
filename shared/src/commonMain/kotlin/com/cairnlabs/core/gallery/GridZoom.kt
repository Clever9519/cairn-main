package com.cairnlabs.core.gallery

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/*
 * P33.24: the sums of the iPhone grid's pinch zoom (plan 2026-12-24-ios-p33-24-motion.md, section 1). The grid is
 * month headers and square tiles; every place in it follows from the months' tile counts, the width, the header's
 * height and the step. x counts from the grid's left edge, y from the top of the first month header. Steps are 0, 1
 * and 2: 2, 3 and 5 across (twice as many on a wide screen). Plain numbers, so Swift can call it.
 */

/** A tile's place. */
class GridRect(val x: Double, val y: Double, val side: Double)

/** The point that stays under the fingers: tile [index], and where in it, in tile sides (outside 0..1 on a header). */
class GridAnchor(val index: Int, val fx: Double, val fy: Double)

/** What the scroll view was when the pinch began. [gridTop] is the first header's top within the content. */
class GridViewport(
    val startOffset: Double,
    val gridTop: Double,
    val height: Double,
    val insetTop: Double,
    val insetBottom: Double,
    /** The content's height without the months. */
    val restHeight: Double,
)

/** The pair of steps around a wanted tile side: [t] goes from 0 at [from] to 1 at [to], beyond them past the ends. */
class GridBetween(val from: Int, val to: Int, val t: Double, val side: Double)

/** One layer: its origin in the viewport, its scale and how solid it is. */
class GridLayer(val step: Int, val x: Double, val y: Double, val scale: Double, val alpha: Double)

/** Both layers at one moment; [monthsTop] is where the months begin in the viewport. */
class GridPose(val from: GridLayer, val to: GridLayer, val monthsTop: Double)

class GridZoom(counts: IntArray, private val width: Double, private val header: Double, private val wide: Boolean) {
    private val counts: IntArray = counts.copyOf()
    private val starts: IntArray = IntArray(counts.size).also { s ->
        for (i in 1 until counts.size) s[i] = s[i - 1] + counts[i - 1]
    }

    val tileCount: Int = counts.sum()
    val monthCount: Int get() = counts.size

    fun side(step: Int): Double {
        val c = columns(step, wide)
        return (width - GAP * (c - 1)) / c
    }

    private fun rows(month: Int, step: Int): Int {
        val c = columns(step, wide)
        return (counts[month] + c - 1) / c
    }

    fun gridHeight(month: Int, step: Int): Double {
        val rows = rows(month, step)
        return if (rows == 0) 0.0 else rows * side(step) + (rows - 1) * GAP
    }

    /** The top of month [month]'s header. */
    fun monthTop(month: Int, step: Int): Double {
        var y = 0.0
        for (m in 0 until month) y += header + gridHeight(m, step)
        return y
    }

    fun contentHeight(step: Int): Double = monthTop(counts.size, step)

    fun rect(index: Int, step: Int): GridRect {
        var month = 0
        while (month < counts.size - 1 && index >= starts[month] + counts[month]) month++
        val c = columns(step, wide)
        val side = side(step)
        val local = index - starts[month]
        return GridRect(
            x = (local % c) * (side + GAP),
            y = monthTop(month, step) + header + (local / c) * (side + GAP),
            side = side,
        )
    }

    /** The tile at a point, or the nearest one on a header or gap; -1 only with no tiles. */
    fun index(x: Double, y: Double, step: Int): Int {
        val c = columns(step, wide)
        val side = side(step)
        var best = -1
        var bestDistance = Double.MAX_VALUE
        var top = 0.0
        for (month in counts.indices) {
            val tiles = top + header
            val rows = rows(month, step)
            if (rows > 0) {
                val row = floor((y - tiles) / (side + GAP)).toInt().coerceIn(0, rows - 1)
                val rowTop = tiles + row * (side + GAP)
                val distance = max(0.0, max(rowTop - y, y - (rowTop + side)))
                if (distance < bestDistance) {
                    bestDistance = distance
                    val inRow = min(c, counts[month] - row * c)
                    val column = floor(x / (side + GAP)).toInt().coerceIn(0, inRow - 1)
                    best = starts[month] + row * c + column
                }
            }
            top = tiles + gridHeight(month, step)
        }
        return best
    }

    /** The first tile reaching into [top]..[bottom], or -1. */
    fun firstIndex(step: Int, top: Double, bottom: Double): Int {
        val c = columns(step, wide)
        val side = side(step)
        var monthStart = 0.0
        for (month in counts.indices) {
            val tiles = monthStart + header
            val rows = rows(month, step)
            val row = max(0, floor((top - tiles - side) / (side + GAP)).toInt() + 1)
            if (row < rows) return if (tiles + row * (side + GAP) < bottom) starts[month] + row * c else -1
            monthStart = tiles + gridHeight(month, step)
        }
        return -1
    }

    /** The last tile reaching into [top]..[bottom], or -1. */
    fun lastIndex(step: Int, top: Double, bottom: Double): Int {
        val c = columns(step, wide)
        val side = side(step)
        var monthStart = contentHeight(step)
        for (month in counts.indices.reversed()) {
            monthStart -= header + gridHeight(month, step)
            val tiles = monthStart + header
            val rows = rows(month, step)
            val row = min(rows - 1, ceil((bottom - tiles) / (side + GAP)).toInt() - 1)
            if (row >= 0) {
                if (tiles + row * (side + GAP) + side <= top) return -1
                return starts[month] + min(counts[month], (row + 1) * c) - 1
            }
        }
        return -1
    }

    fun between(wanted: Double): GridBetween {
        val largest = side(0)
        val smallest = side(LAST)
        val side = when {
            wanted > largest -> largest + (wanted - largest) / 3
            wanted < smallest -> smallest - (smallest - wanted) / 3
            else -> wanted
        }
        var from = 0
        while (from < LAST - 1 && side < side(from + 1)) from++
        val t = (side(from) - side) / (side(from) - side(from + 1))
        return GridBetween(from, from + 1, t, side)
    }

    /** The step to settle on: the nearest to where the pinch is heading. [velocity] is in points of side a second. */
    fun nearestStep(wanted: Double, velocity: Double): Int {
        val heading = (wanted + velocity * LOOK_AHEAD).coerceIn(side(LAST), side(0))
        return (0..LAST).minBy { abs(ln(heading / side(it))) }
    }

    fun anchor(x: Double, y: Double, step: Int): GridAnchor {
        val index = index(x, y, step)
        if (index < 0) return GridAnchor(-1, 0.0, 0.0)
        val r = rect(index, step)
        return GridAnchor(index, (x - r.x) / r.side, (y - r.y) / r.side)
    }

    fun anchorX(anchor: GridAnchor, step: Int): Double = rect(anchor.index, step).let { it.x + anchor.fx * it.side }

    fun anchorY(anchor: GridAnchor, step: Int): Double = rect(anchor.index, step).let { it.y + anchor.fy * it.side }

    /**
     * Where the scroll view stands once on [step]: the anchor at [fingerY] (from the viewport's top), or unchanged when
     * something above the months was in view at the start; always within the content.
     */
    fun offset(step: Int, anchor: GridAnchor, fingerY: Double, view: GridViewport): Double {
        val above = view.startOffset + view.insetTop < view.gridTop - 0.5
        val wanted = if (above) view.startOffset else view.gridTop + anchorY(anchor, step) - fingerY
        val lowest = -view.insetTop
        val highest = max(lowest, view.restHeight + contentHeight(step) - view.height + view.insetBottom)
        return wanted.coerceIn(lowest, highest)
    }

    /** The two layers for a wanted tile side. */
    fun pose(wanted: Double, anchor: GridAnchor, fingerY: Double, view: GridViewport): GridPose {
        val pair = between(wanted)
        val t = pair.t.coerceIn(0.0, 1.0)
        fun mix(a: Double, b: Double) = a + (b - a) * t
        val topA = view.gridTop - offset(pair.from, anchor, fingerY, view)
        val topB = view.gridTop - offset(pair.to, anchor, fingerY, view)
        val x = mix(anchorX(anchor, pair.from), anchorX(anchor, pair.to))
        val y = mix(topA + anchorY(anchor, pair.from), topB + anchorY(anchor, pair.to))
        fun layer(step: Int, alpha: Double): GridLayer {
            val scale = pair.side / side(step)
            return GridLayer(step, x - anchorX(anchor, step) * scale, y - anchorY(anchor, step) * scale, scale, alpha)
        }
        return GridPose(
            from = layer(pair.from, 1.0 - ((t - 0.75) / 0.25).coerceIn(0.0, 1.0)),
            to = layer(pair.to, ((t - 0.15) / 0.6).coerceIn(0.0, 1.0)),
            monthsTop = mix(topA, topB),
        )
    }

    companion object {
        const val GAP = 2.0
        const val LAST = 2
        private const val LOOK_AHEAD = 0.15
        private val STEPS = intArrayOf(2, 3, 5)

        fun columns(step: Int, wide: Boolean): Int = STEPS[step.coerceIn(0, LAST)] * (if (wide) 2 else 1)
    }
}
