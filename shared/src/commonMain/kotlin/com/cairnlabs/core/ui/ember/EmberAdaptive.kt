package com.cairnlabs.core.ui.ember

import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Ember's window width classes (devices.md, principles.md "Adaptive layout"), read from the app's window, never the
 * device: a tablet in split screen is Compact, a foldable changes class as it opens.
 */
enum class EmberWidthClass {
    /** Under 360 dp: small phones, cover screens, narrow split screen. */
    Small,

    /** 360 to 599 dp: phones, folded foldables. The reference layout. */
    Compact,

    /** 600 to 839 dp: open foldables, small tablets, split screen. */
    Medium,

    /** 840 dp and wider: tablets, open foldables in landscape. */
    Expanded;

    val wide: Boolean get() = this >= Medium

    companion object {
        fun of(width: Dp): EmberWidthClass = when {
            width < 360.dp -> Small
            width < 600.dp -> Compact
            width < 840.dp -> Medium
            else -> Expanded
        }
    }
}

object EmberAdaptive {
    /** The bottom nav stops growing here on Medium and wider windows, and stays centred (components.md 2). */
    val NavMax = 520.dp

    /** Sheets float centred at this width on Medium and wider windows (components.md, "Every bottom sheet"). */
    val SheetMax = 560.dp

    /** The tabs' rail on Medium and wider windows (P36.13), with the space around it. */
    val RailWidth = 88.dp

    /** Text and rows are never wider than this. */
    val ReadMax = 640.dp

    /** A one-step page with its buttons at the bottom is no taller than this on a wide window, and stands in the middle. */
    val StepMaxHeight = 800.dp

    /** List and page side by side: from this much room beside the rail (at normal text), with a list between these widths. */
    val TwoSidesFrom = 560.dp
    val ListMin = 264.dp
    val ListMax = 400.dp

    /** Under this a list beside its page has one card across, and a row's value under its title. */
    val NarrowList = 360.dp

    /** The hairline between them. */
    val SideLine = 1.dp

    /** A display whose shorter side is this or more (a tablet, an open foldable) may be used sideways. */
    const val TURNS_FROM_DP = 600f

    fun mayTurn(shorterSideDp: Float, keepUpright: Boolean): Boolean = !keepUpright && shorterSideDp >= TURNS_FROM_DP
}

/** The width class of the window the app is drawn in. */
@Composable
fun emberWidthClass(): EmberWidthClass {
    return EmberWidthClass.of(emberWindowWidth())
}

/**
 * Grid columns at least [minSize] wide, always an even count between 2 and [maxColumns], so content divides cleanly
 * at a fold (devices.md 3). Photo grids: 88 dp and 8 columns, which is 4 on a phone. Full-width items span
 * `maxLineSpan`, never a fixed count.
 */
class EmberEvenCells(private val minSize: Dp = 150.dp, private val maxColumns: Int = 6) : GridCells {
    init {
        require(maxColumns >= 2) { "maxColumns must be at least 2" }
    }

    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> =
        evenCellSizes(availableSize, spacing, minSize.roundToPx(), maxColumns)

    override fun equals(other: Any?): Boolean = other is EmberEvenCells && other.minSize == minSize && other.maxColumns == maxColumns

    override fun hashCode(): Int = minSize.hashCode() * 31 + maxColumns
}

/** [EmberEvenCells]' sum, in pixels: an even count of columns at least [min] wide, the leftover pixels spread from the start. */
internal fun evenCellSizes(available: Int, spacing: Int, min: Int, maxColumns: Int): List<Int> {
    var n = ((available + spacing) / (min.coerceAtLeast(1) + spacing)).coerceIn(2, maxColumns)
    if (n % 2 == 1) n -= 1
    val total = (available - spacing * (n - 1)).coerceAtLeast(0)
    return List(n) { total / n + if (it < total % n) 1 else 0 }
}
