package com.cairnlabs.core.ui.ember

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.ObjectId

/*
 * P36.13: where a wide window's parts go. Everything is read from the app's window, never the device, so split screen
 * and a resized window count as what they are. Nothing here holds state: a fold, a turn or a resize only moves the same
 * screens (one place in the composition each), so what they hold in memory is still there after it.
 */

/**
 * [rail]: the tabs are in a rail at the window's start, [room] is what is left beside it. [list]: Notes, Files and
 * Vault show their list this wide with the open page beside it; null: one at a time, as on a phone.
 */
data class EmberPanes(val rail: Boolean, val list: Dp?, val room: Dp) {
    val side: Boolean get() = list != null

    companion object {
        /** Phones, and the old look: a bar at the bottom, one page at a time. */
        val Phone = EmberPanes(rail = false, list = null, room = 0.dp)

        /**
         * The list ends at the middle of the window where it can (704 to 976 dp wide), which is where a foldable that
         * opens like a book has its fold. Large text needs more room before there are two sides.
         */
        fun of(width: Dp, fontScale: Float): EmberPanes {
            if (!EmberWidthClass.of(width).wide) return Phone
            val room = width - EmberAdaptive.RailWidth
            val side = room >= EmberAdaptive.TwoSidesFrom * fontScale.coerceIn(1f, 1.5f)
            val list = (width / 2 - EmberAdaptive.RailWidth).coerceIn(EmberAdaptive.ListMin, EmberAdaptive.ListMax)
            return EmberPanes(rail = true, list = list.takeIf { side }, room = room)
        }
    }
}

/** How the window the app is drawn in is divided now. */
@Composable
fun emberPanes(): EmberPanes {
    if (!emberUi()) return EmberPanes.Phone
    return EmberPanes.of(emberWindowWidth(), LocalDensity.current.fontScale)
}

/**
 * The app's window as it is really laid out. Compose's own number is read only when Android reports a new configuration,
 * and an older Android can report it before the display has its new size: the panes then stayed as they were.
 */
class EmberWindow {
    var width by mutableIntStateOf(0)
}

internal val LocalEmberWindow = staticCompositionLocalOf<EmberWindow?> { null }

@Composable
internal fun emberWindowWidth(): Dp {
    val width = LocalEmberWindow.current?.width?.takeIf { it > 0 } ?: LocalWindowInfo.current.containerSize.width
    return with(LocalDensity.current) { width.toDp() }
}

/** A list beside its page, too narrow for a value beside a row's title. */
internal val LocalNarrowList = staticCompositionLocalOf { false }

/** What is open in the page beside a list, so its row can show it. In memory only, as the page itself. */
internal val LocalOpenItem = staticCompositionLocalOf<ObjectId?> { null }



/** A tab beside the rail; with [list], only as wide as the list. On a phone: nothing changes. */
@Composable
internal fun Modifier.emberBesideRail(panes: EmberPanes, list: Boolean): Modifier {
    if (!panes.rail) return this
    val beside = windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)).padding(start = EmberAdaptive.RailWidth)
    return if (list && panes.list != null) beside.emberList(panes.list) else beside
}

/** The list's own width. The page is on its other side, so the window's end is not its concern. */
@Composable
internal fun Modifier.emberList(width: Dp): Modifier =
    width(width).consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.End))

/** The page beside the list; the whole window when there are no two sides. */
@Composable
internal fun Modifier.emberPageSide(panes: EmberPanes): Modifier {
    val list = panes.list ?: return this
    return fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)).padding(start = EmberAdaptive.RailWidth + list + EmberAdaptive.SideLine)
}

/** A black page (a PDF) beside a light list: a rounded panel clear of the system bars, whose icons stay the list's. */
@Composable
internal fun Modifier.emberDarkPanel(): Modifier =
    windowInsetsPadding(WindowInsets.safeDrawing).padding(start = 12.dp, end = 12.dp, bottom = 12.dp).clip(RoundedCornerShape(24.dp))

/** Ember: at most [max] wide and centred, for text and for a page's buttons. A phone's page is narrower, so nothing changes there. */
@Composable
internal fun Modifier.emberReadable(max: Dp = EmberAdaptive.ReadMax): Modifier =
    if (!emberUi()) this else fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = max).fillMaxWidth()

/** A list's side padding in [room]: [edge], or what centres rows of [EmberAdaptive.ReadMax]. */
internal fun readableEdge(room: Dp, edge: Dp = 16.dp): Dp = maxOf(edge, (room - EmberAdaptive.ReadMax) / 2)

/** [readableEdge] for a tab's list beside the rail; a list that has its page beside it is narrow already. */
@Composable
internal fun emberListEdge(twoSides: Boolean): Dp {
    val panes = emberPanes()
    return if (!panes.rail || (twoSides && panes.side)) 16.dp else readableEdge(panes.room)
}
