package com.cairnlabs.core.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.gallery.GalleryFilter
import com.cairnlabs.core.gallery.GalleryKind
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.GallerySort
import com.cairnlabs.core.gallery.MonthGroup
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.tabular
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * P16.4: the chips above the grid. P32.6 (Owner): three of them, in one line on a phone: **Show**, a
 * menu of All, Photos, Videos and Favourites; **Albums +** while there are no albums (P26.6, H4); and
 * the order, a menu that starts on Date added, newest first. They wrap rather than scroll sideways
 * (P32.5), so nothing sits off-screen at large text. The month range chip was taken out on
 * 2026-11-17 (FEEDBACK: not required); the model still holds the range.
 */
/** The find bar's chip that makes an album while there are no albums (P26.6, H4). */
internal const val ALBUMS_CHIP = "Albums"

/** What the Show menu offers (P32.6): one at a time, so Favourites means every favourite, photo or video. */
internal enum class FindShow(val label: String) {
    ALL("All"),
    PHOTOS("Photos"),
    VIDEOS("Videos"),
    FAVOURITES("Favourites"),
}

/** The Show choice a [filter] matches. Favourites wins over the kind. */
internal fun findShowOf(filter: GalleryFilter): FindShow = when {
    filter.favouritesOnly -> FindShow.FAVOURITES
    filter.kind == GalleryKind.PHOTOS -> FindShow.PHOTOS
    filter.kind == GalleryKind.VIDEOS -> FindShow.VIDEOS
    else -> FindShow.ALL
}

/** The kind and favourites-only that [show] stands for. */
internal fun findShowFilter(show: FindShow): Pair<GalleryKind, Boolean> = when (show) {
    FindShow.ALL -> GalleryKind.ALL to false
    FindShow.PHOTOS -> GalleryKind.PHOTOS to false
    FindShow.VIDEOS -> GalleryKind.VIDEOS to false
    FindShow.FAVOURITES -> GalleryKind.ALL to true
}

/** The order menu's entries, the default first (P32.6). */
internal val SORT_MENU = listOf(GallerySort.ADDED_NEWEST, GallerySort.ADDED_OLDEST, GallerySort.TAKEN_NEWEST, GallerySort.TAKEN_OLDEST)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FindBar(model: GalleryModel<*>, modifier: Modifier = Modifier, onNewAlbum: (() -> Unit)? = null) {
    var showMenu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    val show = findShowOf(model.filter)
    FlowRow(
        modifier.fillMaxWidth().padding(horizontal = GRID_INSET, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            VaultChip(
                show.label,
                selected = show != FindShow.ALL,
                onClick = { showMenu = true },
                icon = if (show == FindShow.FAVOURITES) VaultIcons.StarFilled else null,
                trailing = VaultIcons.ExpandMore,
                modifier = Modifier.semantics { contentDescription = "Show: ${show.label}" },
            )
            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                for (choice in FindShow.entries) {
                    DropdownMenuItem(
                        text = { Text(choice.label) },
                        leadingIcon = if (choice == show) ({ Icon(VaultIcons.Check, contentDescription = null) }) else null,
                        trailingIcon = if (choice == FindShow.FAVOURITES) ({ Icon(VaultIcons.Star, contentDescription = null) }) else null,
                        onClick = {
                            showMenu = false
                            val (kind, favourites) = findShowFilter(choice)
                            model.setShow(kind, favourites)
                        },
                    )
                }
            }
        }
        // P26.6 (H4, M8): with no albums yet, the way to make one is a chip of the bar.
        if (onNewAlbum != null) VaultChip(ALBUMS_CHIP, selected = false, onClick = onNewAlbum, icon = VaultIcons.Add, enabled = !model.albumBusy)
        Box {
            VaultChip(
                sortChipLabel(model.sort),
                selected = model.sort != GallerySort.DEFAULT,
                onClick = { sortMenu = true },
                trailing = VaultIcons.ExpandMore,
                modifier = Modifier.semantics { contentDescription = "Order: ${model.sort.label}" },
            )
            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                for (sort in SORT_MENU) {
                    DropdownMenuItem(
                        text = { Text(sort.label) },
                        leadingIcon = if (sort == model.sort) ({ Icon(VaultIcons.Check, contentDescription = null) }) else null,
                        onClick = {
                            sortMenu = false
                            model.setSort(sort)
                        },
                    )
                }
            }
        }
    }
}

/** The order chip's word (P32.6): the date added orders are plain Newest and Oldest, the default first. */
internal fun sortChipLabel(sort: GallerySort): String = when (sort) {
    GallerySort.ADDED_NEWEST -> "Newest"
    GallerySort.ADDED_OLDEST -> "Oldest"
    GallerySort.TAKEN_NEWEST -> "Newest taken"
    GallerySort.TAKEN_OLDEST -> "Oldest taken"
}

/**
 * P16.4: a month's header in the grid. While selecting, a tap selects every
 * item of the month (or takes them all out if they all are).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MonthHeader(group: MonthGroup, model: GalleryModel<*>, modifier: Modifier = Modifier) {
    val selecting = model.selecting
    val all = selecting && model.monthSelected(group.month)
    // With large text the count, or "Select month", moves under the month instead of breaking its name.
    FlowRow(
        modifier
            .fillMaxWidth()
            .then(
                if (selecting) {
                    Modifier.clickable(onClickLabel = if (all) "Take this month out" else "Select this month") { model.toggleMonth(group.month) }
                } else {
                    Modifier
                },
            )
            .semantics { contentDescription = "${group.month.label}, ${itemCount(group.count)}" }
            .heightIn(min = 48.dp)
            .padding(start = GRID_INSET, end = GRID_INSET, top = 14.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(group.month.label, style = MaterialTheme.typography.titleSmall)
        if (selecting) {
            Text(monthSelectLabel(all), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        } else {
            Text(
                itemCount(group.count),
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** What a tap on a month's header does while selecting: [all] says every item of it is selected already. */
internal fun monthSelectLabel(all: Boolean): String = if (all) "Clear" else "Select month"

/** Why a list that has items shows none: the search, the Favourites chip alone, or the filters. */
internal enum class NoMatch { SEARCH, FAVOURITES, FILTER }

/**
 * Which [NoMatch] to say. The cat's two states are for one cause alone; a
 * search or the Favourites chip together with another filter is just the filter.
 */
internal fun noMatch(searching: Boolean, favouritesOnly: Boolean, otherFilter: Boolean): NoMatch = when {
    searching && !favouritesOnly && !otherFilter -> NoMatch.SEARCH
    favouritesOnly && !searching && !otherFilter -> NoMatch.FAVOURITES
    else -> NoMatch.FILTER
}

/**
 * When the filter hides everything that is there (P16.4). With a search
 * ([NoMatch.SEARCH], P16.3) it says what was searched for and offers to clear
 * the search; otherwise [onClear] shows everything again.
 */
@Composable
internal fun NothingMatches(
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    why: NoMatch = NoMatch.FILTER,
    searchWords: String = "",
    onClearSearch: () -> Unit = {},
) {
    val place = modifier.fillMaxWidth().padding(24.dp)
    when (why) {
        NoMatch.SEARCH -> Box(place, contentAlignment = Alignment.TopCenter) {
            EmptyState(
                CatPose.Sitting(Glance.RIGHT),
                "Nothing matches",
                body = "No note or name has “$searchWords”.",
                bubble = VaultIcons.Search,
                rises = false,
            ) { TonalAction("Clear search", onClearSearch) }
        }
        NoMatch.FAVOURITES -> Box(place, contentAlignment = Alignment.TopCenter) {
            EmptyState(CatPose.Asleep, "No favourites", body = "Mark something as a favourite and it shows up here.", rises = false) {
                QuietAction("Show everything", onClear)
            }
        }
        NoMatch.FILTER -> Column(place, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Nothing matches", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(6.dp))
            Text(
                "No item fits this filter.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(6.dp))
            QuietAction("Show everything", onClear)
        }
    }
}

/** Below this many items the grid is short enough to scroll by hand. */
internal const val FAST_SCROLL_MIN = 60

/**
 * The grid position of item [itemIndex] when [leading] full-width rows come
 * first and each month in [months] adds its header before its items (P16.4).
 */
internal fun gridIndexOf(itemIndex: Int, leading: Int, months: List<MonthGroup>): Int =
    leading + months.count { it.start <= itemIndex } + itemIndex

/**
 * P16.4: a thumb on the right edge that appears while the grid scrolls; drag
 * it to jump, with the month shown beside it. Only the thumb takes touches,
 * so the tiles under the edge still open.
 */
@Composable
internal fun FastScroller(grid: LazyGridState, model: GalleryModel<*>, leading: Int, modifier: Modifier = Modifier) {
    val count = model.items.size
    if (count < FAST_SCROLL_MIN) return
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val total = grid.layoutInfo.totalItemsCount
    val fraction = if (dragging) dragFraction else if (total <= 1) 0f else (grid.firstVisibleItemIndex.toFloat() / (total - 1)).coerceIn(0f, 1f)
    val shown by animateFloatAsState(if (dragging || grid.isScrollInProgress) 1f else 0f, label = "fast scroll")
    if (shown == 0f && !grid.isScrollInProgress && !dragging) return
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxHeight().width(120.dp).alpha(shown)) {
        val thumbHeight = 48.dp
        val track = with(density) { (maxHeight - thumbHeight).toPx() }.coerceAtLeast(1f)
        val y = (fraction * track).roundToInt()
        val itemIndex = (fraction * (count - 1)).roundToInt()
        if (dragging) {
            model.monthAt(itemIndex)?.let { month ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.align(Alignment.TopEnd).offset { IntOffset(-with(density) { 36.dp.roundToPx() }, y) },
                ) {
                    Text(month.shortLabel, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                }
            }
        }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(0, y) }
                .size(width = 28.dp, height = thumbHeight)
                .semantics { contentDescription = "Scroll by month" }
                .pointerInput(count, track) {
                    detectVerticalDragGestures(
                        onDragStart = {
                            dragFraction = fraction
                            dragging = true
                        },
                        onDragEnd = { dragging = false },
                        onDragCancel = { dragging = false },
                    ) { change, amount ->
                        change.consume()
                        dragFraction = (dragFraction + amount / track).coerceIn(0f, 1f)
                        val target = (dragFraction * (count - 1)).roundToInt()
                        scope.launch { grid.scrollToItem(gridIndexOf(target, leading, model.months)) }
                    }
                },
            contentAlignment = Alignment.CenterEnd,
        ) {
            Box(
                Modifier
                    .padding(end = 4.dp)
                    .size(width = 6.dp, height = thumbHeight)
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp)),
            )
        }
    }
}
