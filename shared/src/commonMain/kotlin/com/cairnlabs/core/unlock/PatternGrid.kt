package com.cairnlabs.core.unlock

/**
 * The 3×3 pattern grid, with the dots numbered as spec §3.2 encodes them:
 *
 * ```
 * 0 1 2
 * 3 4 5
 * 6 7 8
 * ```
 *
 * Pure geometry and rules, kept out of the composable so the JVM tests can
 * reach it.
 */
object PatternGrid {
    const val SIZE = 3
    const val DOTS = SIZE * SIZE

    /** The fewest dots a pattern may have, as on Android's own lock screen. */
    const val MIN_DOTS = 4

    /** A touch counts as a dot when it is within this fraction of a cell from the dot's centre. */
    const val HIT_RADIUS = 0.3f

    fun row(dot: Int): Int = dot / SIZE
    fun column(dot: Int): Int = dot % SIZE
    fun dot(row: Int, column: Int): Int = row * SIZE + column

    /**
     * The dot under ([x], [y]) on a square grid [side] wide, or -1. Each dot
     * sits in the middle of its cell.
     */
    fun hit(x: Float, y: Float, side: Float): Int {
        if (side <= 0f) return -1
        val cell = side / SIZE
        val column = (x / cell).toInt()
        val row = (y / cell).toInt()
        if (x < 0f || y < 0f || row !in 0 until SIZE || column !in 0 until SIZE) return -1
        val dx = x - (column + 0.5f) * cell
        val dy = y - (row + 0.5f) * cell
        val r = HIT_RADIUS * cell
        return if (dx * dx + dy * dy <= r * r) dot(row, column) else -1
    }

    /**
     * The dot exactly halfway between [from] and [to], or -1 if the straight
     * line between them crosses no dot's centre. 0→2 crosses 1; 0→8 crosses 4;
     * 0→5 crosses nothing.
     */
    fun between(from: Int, to: Int): Int {
        val rows = row(from) + row(to)
        val columns = column(from) + column(to)
        if (rows % 2 != 0 || columns % 2 != 0) return -1
        val mid = dot(rows / 2, columns / 2)
        return if (mid == from || mid == to) -1 else mid
    }

    /**
     * Adds [dot] to [entry] the way Android's lock screen does: a dot the
     * finger passes straight over on the way is picked up first, unless it is
     * already in. Returns true if anything was added.
     */
    fun touch(entry: SecretEntry, dot: Int): Boolean {
        if (entry.containsDot(dot) || entry.isFull) return false
        if (!entry.isEmpty) {
            val mid = between(entry.dotAt(entry.length - 1), dot)
            if (mid >= 0 && !entry.containsDot(mid)) entry.appendDot(mid)
        }
        return entry.appendDot(dot)
    }

    /**
     * How many valid patterns of exactly [dots] dots there are, under the
     * pick-up rule above. 26,016 for 6 (spec §3.2). Computed rather than
     * tabled, and checked against the published counts in the tests.
     */
    fun countPatterns(dots: Int): Long {
        require(dots in 1..DOTS)
        var total = 0L
        val used = BooleanArray(DOTS)
        fun walk(last: Int, depth: Int) {
            if (depth == dots) {
                total++
                return
            }
            for (next in 0 until DOTS) {
                if (used[next]) continue
                val mid = between(last, next)
                // A move may jump an unused dot only by picking it up, which
                // makes it a different, shorter move counted elsewhere.
                if (mid >= 0 && !used[mid]) continue
                used[next] = true
                walk(next, depth + 1)
                used[next] = false
            }
        }
        for (start in 0 until DOTS) {
            used[start] = true
            walk(start, 1)
            used[start] = false
        }
        return total
    }
}
