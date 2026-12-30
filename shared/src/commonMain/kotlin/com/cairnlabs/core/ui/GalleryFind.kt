package com.cairnlabs.core.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.cairnlabs.core.ui.ember.emberClickable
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
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.gallery.GalleryFilter
import com.cairnlabs.core.gallery.GalleryKind
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.GallerySort
import com.cairnlabs.core.gallery.MonthKey
import com.cairnlabs.core.gallery.ResultSection
import com.cairnlabs.core.gallery.SectionGroup
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.tabular
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * P16.4: the chips above the grid. P32.6 (Owner): three of them, in one line on a phone: **Show**, a
 * menu of All, Photos, Videos and Favourites (With a note and On a timer when there are any); **Albums +** while there are no albums (P26.6, H4); and
 * the order, a menu that starts on Date added, newest first. They wrap rather than scroll sideways
 * (P32.5), so nothing sits off-screen at large text. The month range chip was taken out on
 * 2026-11-17 (FEEDBACK: not required). The old look only: the new one has [FilterButton] and its sheet.
 */
/** The find bar's chip that makes an album while there are no albums (P26.6, H4). */
internal const val ALBUMS_CHIP = "Albums"

/** What the Show menu and the filter sheet offer (P32.6): one at a time, so Favourites means every favourite, photo or video. */
internal enum class FindShow(val label: String) {
    ALL("All"),
    PHOTOS("Photos"),
    VIDEOS("Videos"),
    FAVOURITES("Favourites"),
    WITH_NOTE("With a note"),
    ON_TIMER("On a timer"),
}

/** The menu's choices: With a note and On a timer only when there is such an item, or while they are chosen. */
internal fun findShows(chosen: FindShow, anyWithNote: Boolean, anyOnTimer: Boolean): List<FindShow> = FindShow.entries.filter {
    when (it) {
        FindShow.WITH_NOTE -> anyWithNote || it == chosen
        FindShow.ON_TIMER -> anyOnTimer || it == chosen
        else -> true
    }
}

/** The Show choice a [filter] matches. Favourites, notes and timers win over the kind. */
internal fun findShowOf(filter: GalleryFilter): FindShow = when {
    filter.favouritesOnly -> FindShow.FAVOURITES
    filter.withNoteOnly -> FindShow.WITH_NOTE
    filter.onTimerOnly -> FindShow.ON_TIMER
    filter.kind == GalleryKind.PHOTOS -> FindShow.PHOTOS
    filter.kind == GalleryKind.VIDEOS -> FindShow.VIDEOS
    else -> FindShow.ALL
}

/** The filter that [show] stands for. */
internal fun findShowFilter(show: FindShow): GalleryFilter = when (show) {
    FindShow.ALL -> GalleryFilter()
    FindShow.PHOTOS -> GalleryFilter(kind = GalleryKind.PHOTOS)
    FindShow.VIDEOS -> GalleryFilter(kind = GalleryKind.VIDEOS)
    FindShow.FAVOURITES -> GalleryFilter(favouritesOnly = true)
    FindShow.WITH_NOTE -> GalleryFilter(withNoteOnly = true)
    FindShow.ON_TIMER -> GalleryFilter(onTimerOnly = true)
}

/** The order menu's entries, the default first (P32.6). */
internal val SORT_MENU = listOf(GallerySort.ADDED_NEWEST, GallerySort.ADDED_OLDEST, GallerySort.TAKEN_NEWEST, GallerySort.TAKEN_OLDEST, GallerySort.LARGEST)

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
            FindChip(
                show.label,
                selected = show != FindShow.ALL,
                onClick = { showMenu = true },
                icon = if (show == FindShow.FAVOURITES) VaultIcons.StarFilled else null,
                modifier = Modifier.semantics { contentDescription = "Show: ${show.label}" },
            )
            VaultMenu(expanded = showMenu, onDismiss = { showMenu = false }) {
                for (choice in findShows(show, model.anyWithNote, model.anyOnTimer)) {
                    DropdownMenuItem(
                        text = { Text(choice.label) },
                        leadingIcon = if (choice == show) ({ Icon(VaultIcons.Check, contentDescription = null) }) else null,
                        trailingIcon = if (choice == FindShow.FAVOURITES) ({ Icon(VaultIcons.Star, contentDescription = null) }) else null,
                        onClick = {
                            showMenu = false
                            model.setShow(findShowFilter(choice))
                        },
                    )
                }
            }
        }
        // P26.6 (H4, M8): with no albums yet, the way to make one is a chip of the bar.
        if (onNewAlbum != null) VaultChip(ALBUMS_CHIP, selected = false, onClick = onNewAlbum, icon = VaultIcons.Add, enabled = !model.albumBusy)
        Box {
            FindChip(
                sortChipLabel(model.sort),
                selected = model.sort != GallerySort.DEFAULT,
                onClick = { sortMenu = true },
                modifier = Modifier.semantics { contentDescription = "Order: ${model.sort.label}" },
            )
            VaultMenu(expanded = sortMenu, onDismiss = { sortMenu = false }) {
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

/**
 * P36.7: the same row for Notes under Ember, just above the list: what you see on the left (light,
 * with an X, while it is not everything), the order on the right.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <S, O> EmberListControls(
    shows: List<S>,
    show: S,
    showLabel: (S) -> String,
    onShow: (S) -> Unit,
    orders: List<O>,
    order: O,
    orderLabel: (O) -> String,
    orderShort: (O) -> String,
    onOrder: (O) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showMenu by remember { mutableStateOf(false) }
    var orderMenu by remember { mutableStateOf(false) }
    // The first choice of each list is "everything".
    val filtered = show != shows.first()
    FlowRow(
        modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            FindChip(
                showLabel(show),
                selected = filtered,
                onClick = { showMenu = true },
                modifier = Modifier.semantics { contentDescription = "Show: ${showLabel(show)}" },
                onClear = if (filtered) ({ onShow(shows.first()) }) else null,
            )
            CheckedMenu(showMenu, { showMenu = false }, shows, show, showLabel, onShow)
        }
        Box {
            FindChip(
                orderShort(order),
                selected = false,
                onClick = { orderMenu = true },
                modifier = Modifier.semantics { contentDescription = "Order: ${orderLabel(order)}" },
            )
            CheckedMenu(orderMenu, { orderMenu = false }, orders, order, orderLabel, onOrder)
        }
    }
}

/** An Ember menu of [choices] with a tick by the one in use. */
@Composable
private fun <T> CheckedMenu(open: Boolean, onDismiss: () -> Unit, choices: List<T>, chosen: T, label: (T) -> String, onPick: (T) -> Unit) {
    VaultMenu(expanded = open, onDismiss = onDismiss, shape = EmberShapes.Md, containerColor = emberMenuColor()) {
        for (choice in choices) {
            DropdownMenuItem(
                text = { Text(label(choice)) },
                leadingIcon = if (choice == chosen) ({ Icon(VaultIcons.Check, contentDescription = null) }) else null,
                onClick = {
                    onDismiss()
                    onPick(choice)
                },
            )
        }
    }
}

/** What is chosen on Photos, for the small buttons over its grid. */
internal fun chosenOnPhotos(model: GalleryModel<*>): List<ChosenFilter> {
    val filter = model.filter
    val show = findShowOf(filter)
    return chosenFilters(
        show.label.takeIf { show != FindShow.ALL },
        filter.range,
        onShowAll = { model.setShow(GalleryFilter()) },
        onAnyTime = { model.setRange(null, null) },
    )
}

/** The grid's filter; null in the old look, which has its chips ([FindBar]). */
@Composable
internal fun photosFilter(model: GalleryModel<*>, searching: Boolean): ListFilter? =
    listFilter(
        chosenOnPhotos(model), searching, model.choosing, model.arranged.sections.size,
        places = if (model.shelfPage.bar) PlaceChoice(model.cloud.shelf, model::setShelf) else null,
    ) { PhotosFilterSheet(model, it) }

/** The filter sheet of Photos, an album, a person or a category. */
@Composable
private fun PhotosFilterSheet(model: GalleryModel<*>, onDismiss: () -> Unit) {
    val show = findShowOf(model.filter)
    // Cloud has its own two orders.
    if (model.cloud.showing == com.cairnlabs.core.gallery.Shelf.CLOUD) return FilterSheet(
        shows = findShows(show, model.anyWithNote, model.anyOnTimer),
        show = show,
        showLabel = { it.label },
        range = model.filter.range,
        months = { model.monthsWith(model.sort) },
        orders = com.cairnlabs.core.gallery.CloudSort.entries,
        order = model.cloud.sort,
        orderLabel = ::cloudSortLabel,
        count = { s, range, _ -> model.countWith(findShowFilter(s).within(range), model.sort) },
        onDone = { s, range, order -> onDismiss(); model.setLook(findShowFilter(s).within(range), model.sort); model.setCloudSort(order) },
        onDismiss = onDismiss,
        list = model.arranged,
    )
    FilterSheet(
        shows = findShows(show, model.anyWithNote, model.anyOnTimer),
        show = show,
        showLabel = { it.label },
        range = model.filter.range,
        months = model::monthsWith,
        orders = SORT_MENU,
        order = model.sort,
        orderLabel = ::sortChipLabel,
        count = { s, range, order -> model.countWith(findShowFilter(s).within(range), order) },
        onDone = { s, range, order -> onDismiss(); model.setLook(findShowFilter(s).within(range), order) },
        onDismiss = onDismiss,
        list = model.arranged,
    )
}

/**
 * A chip that opens a menu. Ember: an outlined pill, in the inverse of the canvas while [selected].
 *
 * P36.14: with [onClear] the pill starts with its X, in place of [icon], and the X is a 48 dp button of its own. At the
 * start of the pill it is at the left edge of the page, where the floating buttons never reach.
 */
@Composable
private fun FindChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    icon: ImageVector? = null,
    onClear: (() -> Unit)? = null,
) {
    if (!emberUi()) {
        VaultChip(label, selected = selected, onClick = onClick, icon = icon, trailing = VaultIcons.ExpandMore, modifier = modifier)
        return
    }
    val c = Ember.colors
    val ink = if (selected) c.onInverse else c.textPrimary
    val pill: @Composable () -> Unit = { Box(modifier.heightIn(min = 48.dp).emberClickable(CircleShape, onClick = onClick), contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .heightIn(min = 36.dp)
                .background(if (selected) c.inverse else Color.Transparent, CircleShape)
                .border(1.dp, if (selected) c.inverse else c.outline, CircleShape)
                // With the X, the words start where its 48 dp end.
                .padding(start = if (onClear != null) 44.dp else 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null && onClear == null) Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(16.dp))
            Text(label, style = Ember.type.label, color = ink, maxLines = 1)
            Icon(VaultIcons.ExpandMore, contentDescription = null, tint = ink, modifier = Modifier.size(18.dp))
        }
    } }
    if (onClear == null) {
        pill()
        return
    }
    Box(contentAlignment = Alignment.CenterStart) {
        pill()
        Box(
            Modifier.size(48.dp).emberClickable(CircleShape, onClick = onClear).semantics { contentDescription = "Show everything" },
            contentAlignment = Alignment.Center,
        ) { Icon(VaultIcons.Close, contentDescription = null, tint = ink, modifier = Modifier.size(18.dp)) }
    }
}

/** Cloud's two orders. */
internal fun cloudSortLabel(sort: com.cairnlabs.core.gallery.CloudSort): String = if (sort == com.cairnlabs.core.gallery.CloudSort.NEWEST) "Newest" else "Largest"

/** The order chip's word (P32.6): the date added orders are plain Newest and Oldest, the default first. */
internal fun sortChipLabel(sort: GallerySort): String = when (sort) {
    GallerySort.ADDED_NEWEST -> "Newest"
    GallerySort.ADDED_OLDEST -> "Oldest"
    GallerySort.TAKEN_NEWEST -> "Newest taken"
    GallerySort.TAKEN_OLDEST -> "Oldest taken"
    GallerySort.LARGEST -> "Largest"
}

/**
 * P16.4: a month's (or a size's) header in the grid. While selecting, a tap selects every
 * item under it (or takes them all out if they all are).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SectionHeader(
    group: SectionGroup,
    model: GalleryModel<*>,
    modifier: Modifier = Modifier,
    /** The filter button, at the end of the first header; never while choosing. */
    end: (@Composable () -> Unit)? = null,
    /** The new look: what a run of search results offers at the right of its heading, and what it does. */
    action: Pair<String, () -> Unit>? = null,
) {
    val selecting = model.choosing
    val all = selecting && model.sectionSelected(group.section)
    val month = group.section is MonthKey
    val ember = emberUi()
    if (group.section is ResultSection) {
        ResultHeader(group, model, selecting, all, modifier, action.takeIf { ember })
        return
    }
    if (end != null) {
        Row(
            modifier.fillMaxWidth().padding(start = GRID_INSET, end = GRID_INSET, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FlowRow(
                Modifier.weight(1f).clearAndSetSemantics { contentDescription = "${group.section.label}, ${itemCount(group.count)}" }.padding(end = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) { EmberSectionHeaderText(group, selecting = false, all = false) }
            end()
        }
        return
    }
    // With large text the count, or "Select month", moves under the month instead of breaking its name.
    FlowRow(
        modifier
            .fillMaxWidth()
            .then(
                if (selecting) {
                    Modifier.clickable(onClickLabel = sectionTapLabel(month, all)) { model.toggleSection(group.section) }
                } else {
                    Modifier
                },
            )
            .semantics { contentDescription = "${group.section.label}, ${itemCount(group.count)}" }
            // Ember: a small heading; while choosing it is a button, and as tall as one.
            .heightIn(min = if (ember && !selecting) 0.dp else 48.dp)
            .padding(start = GRID_INSET, end = GRID_INSET, top = if (ember) 10.dp else 14.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (ember) {
            EmberSectionHeaderText(group, selecting, all)
        } else {
            Text(group.section.label, style = MaterialTheme.typography.titleSmall)
            if (selecting) {
                Text(sectionSelectLabel(month, all), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            } else {
                Text(
                    itemCount(group.count),
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** A header over a run of search results: a heading, with its count read with it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResultHeader(
    group: SectionGroup,
    model: GalleryModel<*>,
    selecting: Boolean,
    all: Boolean,
    modifier: Modifier,
    action: Pair<String, () -> Unit>?,
) {
    val ember = emberUi()
    // One read: the grid may still draw the old header while the items are replaced.
    val items = model.arranged.items
    val count = resultCount(items.subList(group.start.coerceAtMost(items.size), (group.start + group.count).coerceAtMost(items.size)))
    val heading: @Composable (Modifier) -> Unit = { place ->
        FlowRow(
            place
                .fillMaxWidth()
                .then(
                    if (selecting) {
                        Modifier.clickable(onClickLabel = if (all) "Take these results out" else "Select these results") { model.toggleSection(group.section) }
                    } else {
                        Modifier
                    },
                )
                .semantics(mergeDescendants = true) {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = "${group.section.label}, $count"
                }
                .heightIn(min = if (selecting) 48.dp else 0.dp)
                .padding(start = GRID_INSET, end = GRID_INSET, top = 12.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                group.section.label,
                style = if (ember) Ember.type.rowTitle else MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(end = 8.dp).clearAndSetSemantics { },
            )
            Text(
                if (selecting) sectionSelectLabel(false, all) else if (ember) group.count.toString() else count,
                style = if (ember) Ember.type.meta.tabular() else MaterialTheme.typography.labelMedium.tabular(),
                color = if (selecting) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clearAndSetSemantics { },
            )
        }
    }
    if (action == null || selecting) {
        heading(modifier)
        return
    }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { heading(Modifier) }
        Box(
            Modifier.heightIn(min = 48.dp).emberClickable(EmberShapes.Xs, onClick = action.second).padding(horizontal = GRID_INSET),
            contentAlignment = Alignment.Center,
        ) { Text(action.first, style = Ember.type.label, color = Ember.colors.coralText) }
    }
}

/** "4 photos"; "items" when a video is among them. */
internal fun resultCount(items: List<com.cairnlabs.core.format.v2.ItemV2>): String =
    if (items.all { it.mediaType == com.cairnlabs.core.format.v2.ItemV2.MEDIA_PHOTO }) SmartText.photos(items.size) else itemCount(items.size)

/** Ember's month header: the month as a list title, its count beside it, the select word in the link colour. */
@Composable
private fun EmberSectionHeaderText(group: SectionGroup, selecting: Boolean, all: Boolean) {
    Text(group.section.label, style = Ember.type.label, color = Ember.colors.textSecondary)
    if (selecting) {
        Text(sectionSelectLabel(group.section is MonthKey, all), style = Ember.type.label, color = Ember.colors.link)
    } else {
        Text(itemCount(group.count), style = Ember.type.count.tabular(), color = Ember.colors.textTertiary)
    }
}

/** What a tap on a header does while selecting: [all] says every item under it is selected already. */
internal fun sectionSelectLabel(month: Boolean, all: Boolean): String = if (all) "Clear" else if (month) "Select month" else "Select all"

private fun sectionTapLabel(month: Boolean, all: Boolean): String {
    val what = if (month) "this month" else "this size"
    return if (all) "Take $what out" else "Select $what"
}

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
    /** The line under "Nothing matches" for a search. */
    body: String = "No note or name has “$searchWords”.",
) {
    val place = modifier.fillMaxWidth().padding(24.dp)
    when (why) {
        NoMatch.SEARCH -> Box(place, contentAlignment = Alignment.TopCenter) {
            EmptyState(
                catPose(CatPose.Sitting(Glance.RIGHT), CatMood.NOTHING_FOUND),
                "Nothing matches",
                body = body,
                bubble = VaultIcons.Search,
                rises = false,
            ) { TonalAction("Clear search", onClearSearch) }
        }
        NoMatch.FAVOURITES -> Box(place, contentAlignment = Alignment.TopCenter) {
            EmptyState(catPose(CatPose.Asleep, CatMood.NOTHING_FOUND), "No favourites", body = "Mark something as a favourite and it shows up here.", rises = false) {
                QuietAction("Show everything", onClear)
            }
        }
        NoMatch.FILTER -> Column(place, horizontalAlignment = Alignment.CenterHorizontally) {
            if (emberUi()) Cat(CatPose.Mood(CatMood.NOTHING_FOUND))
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
 * first and each group in [sections] adds its header before its items (P16.4).
 */
internal fun gridIndexOf(itemIndex: Int, leading: Int, sections: List<SectionGroup>): Int =
    leading + sections.count { it.start <= itemIndex } + itemIndex

/**
 * P16.4: a thumb on the right edge that appears while the grid scrolls; drag
 * it to jump, with the month shown beside it. Only the thumb takes touches,
 * so the tiles under the edge still open.
 */
@Composable
internal fun FastScroller(grid: LazyGridState, model: GalleryModel<*>, leading: Int, modifier: Modifier = Modifier, onDrag: () -> Unit = {}) {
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
            model.sectionAt(itemIndex)?.let { section ->
                Surface(
                    shape = if (emberUi()) EmberShapes.Md else RoundedCornerShape(16.dp),
                    color = if (emberUi()) Ember.colors.surface3 else MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.align(Alignment.TopEnd).offset { IntOffset(-with(density) { 36.dp.roundToPx() }, y) },
                ) {
                    Text(section.shortLabel, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                }
            }
        }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(0, y) }
                .size(width = 28.dp, height = thumbHeight)
                .semantics {
                    contentDescription = when {
                        model.sections.firstOrNull()?.section is ResultSection -> com.cairnlabs.core.find.PhotoSearchResults.SCROLL
                        model.sort == GallerySort.LARGEST -> "Scroll by size"
                        else -> "Scroll by month"
                    }
                }
                .pointerInput(count, track) {
                    detectVerticalDragGestures(
                        onDragStart = {
                            onDrag()
                            dragFraction = fraction
                            dragging = true
                        },
                        onDragEnd = { dragging = false },
                        onDragCancel = { dragging = false },
                    ) { change, amount ->
                        change.consume()
                        dragFraction = (dragFraction + amount / track).coerceIn(0f, 1f)
                        val target = (dragFraction * (count - 1)).roundToInt()
                        scope.launch { grid.scrollToItem(gridIndexOf(target, leading, model.sections)) }
                    }
                },
            contentAlignment = Alignment.CenterEnd,
        ) {
            Box(
                Modifier
                    .padding(end = 4.dp)
                    .size(width = 6.dp, height = thumbHeight)
                    .background(if (emberUi()) Ember.colors.textSecondary else MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp)),
            )
        }
    }
}
