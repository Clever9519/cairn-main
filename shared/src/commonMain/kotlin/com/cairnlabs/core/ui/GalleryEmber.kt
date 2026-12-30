package com.cairnlabs.core.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.gallery.CorrectionText
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.ember.evenCellSizes
import com.cairnlabs.core.ui.theme.CappedText
import com.cairnlabs.core.ui.theme.tabular

/*
 * P36.6: the pieces of the Photos tab's Ember layout: a low row of buttons, the title with its count at the head of
 * the page, the pills while choosing, the grid's columns and the floating buttons that step aside while scrolling.
 */

/** What the top row says on a tab itself: its name, and how much it shows now ("1,204 items"); null: nothing, so no number. */
internal data class TabHead(val title: String, val number: String?)

/** "1,204 items", "1 recording"; nothing at 0. [n] is what the page shows now, so fewer with a filter. */
internal fun shownNumber(n: Int, one: String, many: String = one + "s"): String? =
    if (n <= 0) null else "${com.cairnlabs.core.backup.auto.grouped(n)} ${if (n == 1) one else many}"

/**
 * The row over the page. On a tab ([head]): the settings button, the cat, the tab's name with its number. In an album or a
 * folder: Back. While choosing: close and the count. The buttons are at the right.
 */
@Composable
internal fun EmberPhotosTopRow(selected: Int?, navigation: @Composable () -> Unit, head: TabHead? = null, actions: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Ember.colors.bg)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
            .heightIn(min = 64.dp)
            .padding(end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (head != null && selected == null) {
            EmberTabHead(head, Modifier.weight(1f))
            actions()
            return@Row
        }
        navigation()
        Column(Modifier.weight(1f)) {
            if (selected != null) {
                Text("$selected selected", style = Ember.type.sectionTitle.tabular(), color = Ember.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val line = gallerySubtitle(shown = 0, inScope = 0, inAlbums = 0, filterActive = false, looseOnly = false, selecting = true)
                Text(line, style = Ember.type.meta, color = Ember.colors.textSecondary)
            }
        }
        actions()
    }
}

/**
 * The four tabs' own head: settings, the cat (a picture: not a button, not read out), the name over its number. The room is
 * what the buttons at the right leave: a phone 320 dp wide has less, and a list beside its page has none for the cat.
 */
@Composable
private fun EmberTabHead(head: TabHead, modifier: Modifier) {
    val c = Ember.colors
    BoxWithConstraints(modifier) {
        val narrow = maxWidth < HEAD_NARROW
        val noCat = maxWidth < HEAD_NO_CAT
        Row(Modifier.padding(start = if (narrow) 12.dp else 16.dp), verticalAlignment = Alignment.CenterVertically) {
            EmberSettingsButton()
            if (noCat) {
                Spacer(Modifier.width(8.dp))
            } else {
                Cat(CatPose.Face, Modifier.padding(horizontal = if (narrow) 4.dp else 8.dp).size(if (narrow) 34.dp else 38.dp), still = true)
            }
            // The number grows with the phone's text only as far as it still fits; the name takes the size that does.
            CappedText(HEAD_FONT_SCALE) {
                Column(Modifier.weight(1f)) {
                    AnimatedContent(
                        head.title,
                        transitionSpec = { fadeIn(EmberMotion.quick()) togetherWith fadeOut(EmberMotion.quick()) using null },
                        label = "tabName",
                    ) { name ->
                        BasicText(
                            name,
                            style = Ember.type.headline.copy(color = c.textPrimary, lineHeight = 1.15.em),
                            maxLines = 1,
                            autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 25.sp),
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    if (head.number != null) Text(head.number, style = Ember.type.help.tabular(), color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private val HEAD_NARROW = 220.dp
private val HEAD_NO_CAT = 160.dp
private const val HEAD_FONT_SCALE = 1.3f

/** An album's or a folder's name, with what it holds; [pill] sits beside the name, as does the Smart features' symbol on an album of theirs ([smart]). */
@Composable
internal fun EmberGalleryTitle(title: String, line: String?, inset: Dp = GRID_INSET, smart: Boolean = false, pill: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(start = inset, end = inset, bottom = 4.dp)) {
        ProvideTextStyle(MaterialTheme.typography.headlineLarge) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = Ember.type.pageTitle,
                    color = Ember.colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).semantics { heading() },
                )
                if (smart) SmartMark(Ember.colors.textSecondary)
                pill()
            }
        }
        if (line != null) Text(line, style = Ember.type.meta.tabular(), color = Ember.colors.textSecondary)
    }
}

/** While choosing: "Select all" (or none) and "Delete after…", in view and not in a menu. They wrap at large text. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EmberChoosingPills(
    all: Boolean,
    busy: Boolean,
    onAll: () -> Unit,
    onNone: () -> Unit,
    deleteAfter: (() -> Unit)?,
    hasTimers: Boolean,
    /** "Not in Dogs" or "Not Anna", when a category or a person is opened and something is chosen. */
    takeOut: Pair<String, () -> Unit>? = null,
) {
    FlowRow(
        Modifier.fillMaxWidth().background(Ember.colors.bg).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val label = choosingAllLabel(all)
        VaultChip(
            label,
            selected = false,
            onClick = if (all) onNone else onAll,
            enabled = !busy,
            modifier = Modifier.semantics { contentDescription = label },
        )
        takeOut?.let { (words, action) -> VaultChip(words, selected = false, onClick = action, enabled = !busy) }
        if (hasTimers) {
            VaultChip(
                com.cairnlabs.core.gallery.TimerActions.DELETE_AFTER,
                selected = false,
                onClick = { deleteAfter?.invoke() },
                enabled = !busy && deleteAfter != null,
            )
        }
    }
    Spacer(Modifier.heightIn(min = 4.dp))
}

internal fun choosingAllLabel(everything: Boolean): String = if (everything) "Select none" else "Select all"

/**
 * The Photos tab's ⋮ (P21.5; P36.6). Ember adds "Select", and "New album" on the whole vault, where it was a chip.
 * A line with no action is left out.
 */
internal fun photosMenu(
    ember: Boolean,
    inAlbum: Boolean,
    select: (() -> Unit)?,
    selectAll: (() -> Unit)?,
    newAlbum: (() -> Unit)?,
    /** Null, as [deleteAlbum], in a category or a person: their own pages manage them. */
    renameAlbum: (() -> Unit)?,
    deleteAlbum: (() -> Unit)?,
    recentlyDeleted: Pair<String, (() -> Unit)?>,
    storage: (() -> Unit)?,
    settings: Pair<String, (() -> Unit)?>,
    /** A person's or a category's own lines, first ([smartMenuLines]). */
    smart: List<Pair<String, (() -> Unit)?>> = emptyList(),
): List<Pair<String, (() -> Unit)?>> {
    val choose = listOf("Select" to select.takeIf { ember }, "Select all" to selectAll)
    return smart + if (inAlbum) {
        choose + listOf("Rename album" to renameAlbum, "Delete album" to deleteAlbum, recentlyDeleted, settings)
    } else {
        choose + listOf("New album" to newAlbum.takeIf { ember }, recentlyDeleted, "Storage" to storage, settings)
    }
}

/**
 * The first lines of the ⋮ of a person's and a category's page (docs/PLAN_PEOPLE_CATEGORY_MENU.md). Someone without a name
 * has "Add a name" only, since nothing is kept about them. A category has no Rename. [hasChoices]: there is something to choose.
 */
internal fun smartMenuLines(open: OpenAlbum.Smart?, hasChoices: Boolean, rename: () -> Unit, chooseThumb: () -> Unit): List<Pair<String, (() -> Unit)?>> {
    val choose = CorrectionText.CHOOSE_THUMB to chooseThumb.takeIf { hasChoices }
    return when (open) {
        null -> emptyList()
        is OpenAlbum.Category -> listOf(choose)
        is OpenAlbum.Person -> if (open.shown.name == null) listOf(PeopleText.ADD_NAME to rename) else listOf(PeopleText.RENAME to rename, choose)
    }
}

/** Photos in a window narrower than this go three across; wider ones keep an even count, to split at a fold. */
private val WIDE_GRID = 600.dp

/** The column count for [available] px: 3 on a phone, else the even count Ember uses (devices.md 3). */
internal fun photoColumns(available: Int, spacing: Int, wide: Int, min: Int): Int =
    if (available < wide) 3 else evenCellSizes(available, spacing, min, 8).size

/** [n] columns of one width, so no tile is a pixel taller than its neighbour; what is left over stays at the end. */
internal fun equalCells(available: Int, spacing: Int, n: Int): List<Int> =
    List(n) { (available - spacing * (n - 1)).coerceAtLeast(0) / n }

internal object PhotoCells : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> =
        equalCells(availableSize, spacing, photoColumns(availableSize, spacing, WIDE_GRID.roundToPx(), EMBER_PHOTO_MIN.roundToPx()))
}

/** Recently deleted: its even count as before, with tiles of one size. */
internal data class EqualCells(val minSize: Dp) : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> =
        equalCells(availableSize, spacing, evenCellSizes(availableSize, spacing, minSize.roundToPx(), 8).size)
}

/** Draws this [by] wider on each side than the room it is given. */
internal fun Modifier.bleed(by: Dp): Modifier = layout { measurable, constraints ->
    val extra = by.roundToPx() * 2
    val width = constraints.maxWidth + extra
    val placed = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placed.height) { placed.place(-extra / 2, 0) }
}

/** Takes [by] of the space above: a page's own top padding, where its first piece brings enough of its own. */
internal fun Modifier.pulledUp(by: Dp): Modifier = layout { measurable, constraints ->
    val placed = measurable.measure(constraints)
    val up = by.roundToPx()
    layout(placed.width, (placed.height - up).coerceAtLeast(0)) { placed.place(0, -up) }
}

/** Scrolling down (content moving up, [consumedY] below zero) puts the buttons away; up brings them back. */
internal fun buttonsHidden(hidden: Boolean, consumedY: Float): Boolean = when {
    consumedY < -1f -> true
    consumedY > 1f -> false
    else -> hidden
}

/** At the top, on a page that cannot scroll, and with a screen reader on, they are there whatever the last move was. */
internal fun buttonsShown(hidden: Boolean, canScrollBack: Boolean, screenReader: Boolean): Boolean =
    screenReader || !canScrollBack || !hidden

internal class FloatingHide(val connection: NestedScrollConnection, private val visible: () -> Boolean) {
    val shown: Boolean get() = visible()
}

@Composable
internal fun rememberFloatingHide(grid: ScrollableState, page: Any?, enabled: Boolean = emberUi()): FloatingHide {
    val screenReader = enabled && screenReaderOn()
    val hidden = remember(grid, page) { mutableStateOf(false) }
    val shown = remember(grid, page, screenReader) {
        derivedStateOf { buttonsShown(hidden.value, grid.canScrollBackward, screenReader) }
    }
    return remember(shown, enabled) {
        val connection = object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (enabled) hidden.value = buttonsHidden(hidden.value, consumed.y)
                return Offset.Zero
            }
        }
        FloatingHide(connection) { shown.value }
    }
}
