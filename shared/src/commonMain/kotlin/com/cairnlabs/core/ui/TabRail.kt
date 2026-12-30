package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberAdaptive
import com.cairnlabs.core.ui.ember.EmberPanes
import com.cairnlabs.core.ui.ember.emberPageSide
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons

/*
 * P36.13: what a wide window has instead of the bottom bar, and what the page side shows while no page is open. Neither
 * asks which vault is open, so a decoy's look the same.
 */

private val RAIL_WIDTH = 72.dp
private val RAIL_SLOT = 64.dp
private val RAIL_SLOT_MIN = 48.dp

/** One tab's height in a rail with [room] for all of them: as in the bar, or a little less in a low window. */
internal fun railSlot(room: Dp): Dp {
    val tabs = VaultTab.entries.size - 1
    return ((room - RAIL_WIDTH - EMBER_GAP - EMBER_TRACK_PAD * 2) / tabs).coerceIn(RAIL_SLOT_MIN, RAIL_SLOT)
}

/**
 * The tabs at the side: the bottom bar stood on its end, with the same tabs, order, names and marker, and Search set
 * apart below. In the middle of the window's height, where a hand holding a tablet reaches it. A window too low for
 * all five scrolls them.
 */
@Composable
internal fun EmberRail(selected: VaultTab, onSelect: (VaultTab) -> Unit, onSearch: () -> Unit, state: TabsState, modifier: Modifier = Modifier) {
    if (!emberUi()) return
    val c = Ember.colors
    EmberGlide(selected, state)
    val inTrack = VaultTab.entries.filter { it != VaultTab.VAULT }
    BoxWithConstraints(
        modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
            .width(EmberAdaptive.RailWidth)
            .fillMaxHeight(),
        contentAlignment = Alignment.Center,
    ) {
        val slot = railSlot(maxHeight - 16.dp)
        val track = slot * inTrack.size + EMBER_TRACK_PAD * 2
        Box(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
            Box(Modifier.size(RAIL_WIDTH, track + EMBER_GAP + RAIL_WIDTH)) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(EMBER_GAP)) {
                    Box(Modifier.fillMaxWidth().height(track).emberChrome(CircleShape, c.chrome))
                    Box(Modifier.size(RAIL_WIDTH).emberChrome(CircleShape, c.chrome))
                }
                Box(
                    Modifier.fillMaxSize().drawBehind {
                        if (selected == VaultTab.VAULT) return@drawBehind
                        // The bar's own sum, along the height. Read here, so the glide only redraws.
                        val inset = EMBER_MARK_INSET.toPx()
                        val (top, height) = tabMarker(state.place.value, size.height, size.width, EMBER_GAP.toPx(), EMBER_TRACK_PAD.toPx(), inset)
                        val width = size.width - 2 * inset
                        drawRoundRect(c.indicator, Offset(inset, top), Size(width, height), CornerRadius(minOf(width, height) / 2f))
                    },
                )
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(EMBER_GAP)) {
                    Column(Modifier.fillMaxWidth().height(track).padding(vertical = EMBER_TRACK_PAD).selectableGroup()) {
                        for (tab in inTrack) EmberTabItem(tab, tab == selected, onSelect, Modifier.weight(1f).fillMaxWidth())
                    }
                    EmberSearchItem(onSearch, Modifier.size(RAIL_WIDTH))
                }
            }
        }
    }
}

/** The words of the page side while nothing is open there; null for tabs without one, and while there is nothing to pick. */
internal fun nothingOpenText(tab: VaultTab, nothingToPick: Boolean): String? = when {
    nothingToPick -> null
    tab == VaultTab.NOTES -> "Pick a note to read it here"
    tab == VaultTab.FILES -> "Pick a file to read it here"
    tab == VaultTab.VAULT -> "Pick a row to open it here"
    else -> null
}

/** The page side of a list while nothing is open: its icon and one quiet line, still. It lies under the page. */
@Composable
internal fun EmberNothingOpen(tab: VaultTab, nothingToPick: Boolean, modifier: Modifier = Modifier) {
    val c = Ember.colors
    Column(
        modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Box(Modifier.size(72.dp).background(c.surface1, CircleShape), contentAlignment = Alignment.Center) {
            Icon(if (tab == VaultTab.VAULT) VaultIcons.Shield else tabIcon(tab), contentDescription = null, tint = c.textTertiary, modifier = Modifier.size(28.dp))
        }
        nothingOpenText(tab, nothingToPick)?.let {
            Text(it, style = Ember.type.meta, color = c.textSecondary, textAlign = TextAlign.Center)
        }
    }
}

/** Between a list and the page beside it, at the list's end. */
@Composable
internal fun EmberSideLine(modifier: Modifier = Modifier) {
    Box(modifier.width(EmberAdaptive.SideLine).fillMaxHeight().background(Ember.colors.hairline))
}

/** The page side's own ground, with [EmberNothingOpen] on it. The open page lies over it. */
@Composable
internal fun EmberPageGround(tab: VaultTab, panes: EmberPanes, nothingToPick: Boolean) {
    if (!panes.side) return
    Box(Modifier.emberPageSide(panes)) {
        EmberNothingOpen(tab, nothingToPick, Modifier.windowInsetsPadding(WindowInsets.safeDrawing))
    }
}
