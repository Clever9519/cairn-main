package com.cairnlabs.core.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.AppHost

/**
 * Pinch to resize the photo grid (private gallery 2b, built on Owner's go-ahead of 2026-12-23, awaiting his check).
 *
 * A pinch moves one step through the grid's column counts when the fingers lift: out for fewer, bigger tiles, in for more.
 * The choice is one number for the whole app ([GridZoomMemory]), which the host keeps outside the vault: the same in every
 * area and the decoy, so it says nothing about an area. A lock keeps it.
 */
internal object GridZoom {
    /** Below this width a window is a phone: 3 across by default, as before. */
    val PHONE_WIDTH = 600.dp

    /** Narrower than this (320 dp phones, largest text), 6 across is not offered. */
    val NARROW = 360.dp

    /** No tile in a wide window gets smaller than this. */
    val MIN_TILE = 64.dp

    /** A pinch must change the fingers' distance by this much either way to count. */
    const val PINCH_OUT = 1.25f
    const val PINCH_IN = 0.8f

    /** The counts a phone offers, fewest columns first. */
    fun phoneCounts(narrow: Boolean): List<Int> = if (narrow) listOf(2, 3, 4) else listOf(2, 3, 4, 6)

    /** The even counts a wide window offers, from 2 up to the most whose tiles stay [minTile] px or wider, always with [default]. */
    fun wideCounts(available: Int, spacing: Int, minTile: Int, default: Int): List<Int> {
        val most = ((available + spacing) / (minTile.coerceAtLeast(1) + spacing)).coerceAtLeast(2)
        return ((2..most step 2).toList() + default).distinct().sorted()
    }

    /** What is shown: the [chosen] count if [counts] has it, the nearest one if not (after a turn or a resize), else [default]. */
    fun shown(counts: List<Int>, default: Int, chosen: Int?): Int {
        if (chosen == null || counts.isEmpty()) return default
        return counts.minWith(compareBy<Int> { kotlin.math.abs(it - chosen) }.thenBy { it })
    }

    /** One step from [current]: [bigger] tiles is one count fewer, else one more; stays at either end. */
    fun step(counts: List<Int>, current: Int, bigger: Boolean): Int {
        if (counts.isEmpty()) return current
        val at = counts.indexOf(current)
        if (at < 0) {
            // Between two counts (after a turn or a resize): the next one in the pinch's direction.
            return if (bigger) counts.lastOrNull { it < current } ?: counts.first() else counts.firstOrNull { it > current } ?: counts.last()
        }
        val next = if (bigger) at - 1 else at + 1
        return counts[next.coerceIn(0, counts.lastIndex)]
    }

    /** What a whole pinch did: true for bigger tiles, false for smaller, null when it was too small to count. */
    fun pinch(scale: Float): Boolean? = when {
        scale >= PINCH_OUT -> true
        scale <= PINCH_IN -> false
        else -> null
    }
}

/** The grid's chosen column count for the whole app; [save] hands each new choice to the host. */
internal object GridZoomMemory {
    var chosen by mutableStateOf<Int?>(null)

    /** Set by [RememberPhotoGrid]. */
    var save: (Int?) -> Unit = {}

    /** What the grid last laid out, written by the cells as they are measured, so a pinch steps from what is on screen. */
    var counts: List<Int> = emptyList()
    var current: Int = 3

    /** Moves one step, from what is on screen. */
    fun step(bigger: Boolean) {
        val next = GridZoom.step(counts, current, bigger)
        if (next != current) {
            chosen = next
            save(next)
        }
    }
}

/** Reads the saved choice once, and lets each new one be saved. */
@Composable
internal fun RememberPhotoGrid(host: AppHost) {
    remember(host) {
        GridZoomMemory.chosen = host.photoGridColumns()
        GridZoomMemory.save = host::setPhotoGridColumns
    }
}

/** Ember's photo grid with the chosen count: 3 on a phone by default, else the even count Ember uses (devices.md 3). */
internal class ZoomedPhotoCells(private val chosen: Int?) : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val default = photoColumns(availableSize, spacing, GridZoom.PHONE_WIDTH.roundToPx(), EMBER_PHOTO_MIN.roundToPx())
        val counts = if (availableSize < GridZoom.PHONE_WIDTH.roundToPx()) {
            GridZoom.phoneCounts(narrow = availableSize < GridZoom.NARROW.roundToPx())
        } else {
            GridZoom.wideCounts(availableSize, spacing, GridZoom.MIN_TILE.roundToPx(), default)
        }
        val n = GridZoom.shown(counts, default, chosen)
        GridZoomMemory.counts = counts
        GridZoomMemory.current = n
        return equalCells(availableSize, spacing, n)
    }

    override fun equals(other: Any?): Boolean = other is ZoomedPhotoCells && other.chosen == chosen
    override fun hashCode(): Int = chosen ?: 0
}

/**
 * Two fingers on the grid resize it; one finger scrolls, taps and selects as before. Seen before the grid and its tiles
 * (the initial pass), and only while two fingers are down is anything consumed, so a pinch never scrolls, opens a photo
 * or starts selecting. Screen readers get the same as two actions.
 */
internal fun Modifier.pinchToResize(onStep: (bigger: Boolean) -> Unit): Modifier = this
    .semantics {
        customActions = listOf(
            CustomAccessibilityAction(BIGGER_PHOTOS) { onStep(true); true },
            CustomAccessibilityAction(SMALLER_PHOTOS) { onStep(false); true },
        )
    }
    .pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var scale = 1f
            var pinching = false
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } >= 2) {
                    pinching = true
                    scale *= event.calculateZoom()
                }
                if (pinching) event.changes.forEach { if (it.positionChanged() || !it.pressed) it.consume() }
            } while (event.changes.any { it.pressed })
            if (pinching) GridZoom.pinch(scale)?.let(onStep)
        }
    }

internal const val BIGGER_PHOTOS = "Bigger photos"
internal const val SMALLER_PHOTOS = "Smaller photos"
