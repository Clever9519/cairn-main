package com.cairnlabs.core.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.audio.AudioDays
import com.cairnlabs.core.files.FileKind
import com.cairnlabs.core.files.displayName
import com.cairnlabs.core.files.fileKindOf
import com.cairnlabs.core.files.rowLine
import com.cairnlabs.core.find.PhotoSearchResults
import com.cairnlabs.core.find.ResultRun
import com.cairnlabs.core.find.SearchGroup
import com.cairnlabs.core.find.SearchKind
import com.cairnlabs.core.find.VaultSearch
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.NoteKind
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.gallery.RowAlbum
import com.cairnlabs.core.photoGroup
import com.cairnlabs.core.smart.face.FaceRef
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.EmberTintCircle
import com.cairnlabs.core.ui.ember.GroupPos
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.ember.emberTabPage
import com.cairnlabs.core.ui.ember.groupPos
import com.cairnlabs.core.ui.ember.groupShape
import com.cairnlabs.core.ui.theme.AutoFix
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText
import kotlinx.coroutines.delay

/** Where the search page is scrolled to: the groups, and one group's "See all". */
class SearchPlace {
    internal val groups = LazyGridState()
    internal val one = LazyGridState()

    /** The words the groups were last drawn for: only others scroll them to the top. */
    internal var words = ""
}


/** What the new look's search page says. */
internal object SearchText {
    const val HINT = "Photos, people, words"
    const val INTRO_TITLE = "Find anything in your vault"
    const val INTRO_BODY = "Type beach, dog or a name. Free, on this phone."
    const val PEOPLE = "People"
    const val CATEGORIES = "Categories"
    const val COLOURS_HEAD = "Colours"
    const val SEE_ALL = "See all"
    const val HIDE_LESS = "Hide less likely"
    const val NOTHING_ON = "Try another word, name or colour."
    const val NOTHING_OFF = "Try part of a name or note."
    const val EMPTY_NOTE = "Empty note"

    /** The colour ovals, each a word the colour search knows. */
    val COLOURS = listOf("red", "orange", "yellow", "green", "blue", "purple", "white")

    fun seeAll(title: String) = "See all, $title"

    fun results(n: Int) = if (n == 0) "Nothing matches" else if (n == 1) "1 result" else "$n results"
}

private fun colourOf(word: String): Color = when (word) {
    "red" -> Color(0xFFC0463B)
    "orange" -> Color(0xFFE08A38)
    "yellow" -> Color(0xFFE0C64A)
    "green" -> Color(0xFF5A9B57)
    "blue" -> Color(0xFF4A7FB5)
    "purple" -> Color(0xFF7D5AA8)
    else -> Color(0xFFF3F0EA)
}

/** Four photos across on a phone, more in a wide window. */
internal fun searchColumns(width: Dp): Int = if (width <= 600.dp) 4 else if (width <= 840.dp) 6 else 8

/** One thing in the results' grid, so that the grid's own index of a photo is its place in the list. */
internal sealed class SearchCell(val key: String) {
    /** A group's heading. [seeAll]: whether it offers all of them. */
    class Head(
        val group: String,
        val title: String,
        val count: Int,
        val seeAll: Boolean,
        val person: OpenAlbum.Person? = null,
        val category: OpenAlbum.Category? = null,
    ) : SearchCell("head-$group")

    class Photo(val item: ItemV2) : SearchCell(item.id.toHex())

    class Less(val count: Int) : SearchCell("less-likely")

    class Other(val group: SearchGroup, val item: ItemV2, val pos: GroupPos) : SearchCell("other-${item.id.toHex()}")

    class Nothing : SearchCell("nothing")

    /** [count] more that match are only in the backup. [others]: something was found here too. */
    class InCloud(val count: Int, val others: Boolean) : SearchCell("in-cloud")

    class NotRead(val count: Int) : SearchCell("not-read")
}

/** How many of a group's rows of other things show before "See all". */
private const val OTHER_ROWS = 2

/**
 * The results in their order. [all]: the group of notes, files or audio whose "See all" is open, else null. [categoryCount] is
 * how many photos a category holds here. [inCloud]: how many more match that the list leaves out, being only in the backup.
 */
internal fun searchCells(
    all: String?,
    runs: List<ResultRun>,
    categories: List<OpenAlbum.Category>,
    categoryCount: (OpenAlbum.Category) -> Int,
    others: Map<SearchGroup, List<ItemV2>>,
    lessLikely: Int,
    unread: Int,
    pending: Boolean,
    columns: Int,
    inCloud: Int = 0,
): List<SearchCell> {
    val cells = ArrayList<SearchCell>()
    fun rows(group: SearchGroup, items: List<ItemV2>) {
        items.forEachIndexed { i, item -> cells += SearchCell.Other(group, item, groupPos(i, items.size)) }
    }
    if (all != null) {
        val group = SearchGroup.entries.firstOrNull { it.key == all }
        val items = others[group].orEmpty()
        if (group != null && items.isNotEmpty()) {
            cells += SearchCell.Head(group.key, group.title, items.size, seeAll = false)
            rows(group, items)
        }
        return cells
    }
    fun photos(run: ResultRun, most: Int) {
        for (item in run.items.take(most)) cells += SearchCell.Photo(item)
    }
    for (run in runs) {
        val person = run.person ?: continue
        cells += SearchCell.Head(run.key, run.title, run.items.size, seeAll = true, person = person)
        photos(run, columns)
    }
    for (category in categories) {
        cells += SearchCell.Head("category-${category.key}", category.name, categoryCount(category), seeAll = true, category = category)
    }
    for (run in runs) {
        if (run.person != null) continue
        val most = columns * if (run.key == SearchGroup.OBJECTS.key || run.key == SearchGroup.COLOURS.key) 2 else 1
        cells += SearchCell.Head(run.key, run.title, run.items.size, seeAll = run.items.size > most)
        photos(run, most)
        if (run.key == SearchGroup.OBJECTS.key && lessLikely > 0) cells += SearchCell.Less(lessLikely)
    }
    for (group in SearchGroup.entries) {
        val items = others[group]?.takeIf { it.isNotEmpty() } ?: continue
        cells += SearchCell.Head(group.key, group.title, items.size, seeAll = items.size > OTHER_ROWS)
        rows(group, items.take(OTHER_ROWS))
    }
    if (pending) return cells
    val nothing = runs.isEmpty() && categories.isEmpty() && others.values.all { it.isEmpty() }
    if (inCloud > 0) cells += SearchCell.InCloud(inCloud, others = !nothing) else if (nothing) cells += SearchCell.Nothing()
    if (unread > 0) cells += SearchCell.NotRead(unread)
    return cells
}

/** The grid's index of photo [id]'s tile; null if it is not in it. */
internal fun searchCellIndex(cells: List<SearchCell>, id: ObjectId): Int? =
    cells.indexOfFirst { it is SearchCell.Photo && it.item.id == id }.takeIf { it >= 0 }

/** A note's row: its title, and its first words. Without a title, what the Notes tab shows stands in its place. */
internal fun searchNoteRow(note: ItemV2): Pair<String, String?> {
    val words = if (note.noteKind == NoteKind.CHECKLIST) {
        previewRows(note.preview).joinToString(", ") { it.text }
    } else {
        note.preview.split('\n').filter { it.isNotBlank() }.joinToString(" ")
    }
    return if (note.title.isNotEmpty()) note.title to words.ifEmpty { null } else words.ifEmpty { SearchText.EMPTY_NOTE } to null
}

/** The Files tab's line, with the date written out. */
internal fun searchFileLine(item: ItemV2, kind: FileKind, date: String): String =
    rowLine(item, kind, item.addedAt).substringBeforeLast(" · ") + " · " + date

/** The new look's search page. */
@Composable
internal fun EmberSearchPage(
    search: VaultSearch,
    place: SearchPlace,
    /** Each Smart feature that is on, with how many photos it has still to read. Empty: all are off. */
    features: Map<SearchKind, Int>,
    /** Gives the thumbnails. */
    photos: GalleryModel<ImageBitmap>,
    /** Before anything is typed: the people with a name and the categories with photos. */
    toTap: List<OpenAlbum.Smart>,
    /** The categories that the words are the name of. */
    categories: List<OpenAlbum.Category>,
    /** The photos found, in their groups; [ResultRun.person] is set on a person's. */
    runs: List<ResultRun>,
    lessLikely: Int,
    /** What is in photos is still being looked for. */
    pending: Boolean,
    others: Map<SearchGroup, List<ItemV2>>,
    audioLabel: (ItemV2) -> String,
    crop: (FaceRef, (ImageBitmap?) -> Unit) -> () -> Unit,
    tiles: TileSpots,
    onSmart: (OpenAlbum.Smart) -> Unit,
    onPhoto: (ItemV2) -> Unit,
    onOther: (ItemV2) -> Unit,
    /** The group's key, and whether its less likely ones show too. */
    onSeeAll: (key: String, less: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    /** The photos that are not backed up yet: they carry the grid's small mark. */
    notBackedUp: () -> Set<ObjectId> = { emptySet() },
    /** How many more match that are only in the backup, and what shows them. */
    inCloud: Int = 0,
    onCloud: () -> Unit = {},
) {
    if (!emberUi()) return
    val away = rememberKeyboardAway()
    val smartUi = LocalSmartSearch.current
    Column(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .emberTabPage()
            .aboveKeyboard(true),
    ) {
        SearchTopBar(search, {}, {})
        if (!search.active) {
            LaunchedEffect(Unit) { place.words = "" }
            val unread = PhotoSearchResults.unread(SearchKind.ALL, features)
            SearchStart(
                features, unread, smartUi, photos, toTap, crop,
                onColour = { search.query = it; away() },
                onSmart = { away(); onSmart(it) },
            )
        } else {
            val all = search.all
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val columns = searchColumns(maxWidth)
                val unread = PhotoSearchResults.unread(SearchKind.ALL, features)
                val cards = photos.row
                val card: (OpenAlbum.Category) -> RowAlbum? = { category -> cards.firstOrNull { it.key == category.key } }
                val waiting = notBackedUp()
                val cells = searchCells(all, runs, categories, { card(it)?.count ?: it.photos.size }, others, lessLikely, unread, pending, columns, inCloud)
                val state = if (all == null) place.groups else place.one
                // The last thing of an open group went: every group again.
                LaunchedEffect(all, cells.isEmpty()) { if (all != null && cells.isEmpty() && !photoGroup(all)) search.all = null }
                LaunchedEffect(search.query) {
                    if (place.words != search.query) {
                        place.words = search.query
                        place.groups.requestScrollToItem(0)
                    }
                }
                // P22.4: the viewer flies from and to these tiles, as it does on the Photos grid.
                DisposableEffect(tiles, state) {
                    tiles.attach(state)
                    onDispose { tiles.detach(state) }
                }
                SideEffect { tiles.indexOf = { id -> searchCellIndex(cells, id) } }
                LazyVerticalGrid(
                    state = state,
                    columns = GridCells.Fixed(columns),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxSize().onGloballyPositioned { tiles.placed(it, 0f) },
                ) {
                    itemsIndexed(
                        cells,
                        key = { _, cell -> cell.key },
                        span = { _, cell -> GridItemSpan(if (cell is SearchCell.Photo) 1 else maxLineSpan) },
                        contentType = { _, cell -> cell::class },
                    ) { _, cell ->
                        when (cell) {
                            is SearchCell.Head -> GroupHead(
                                cell,
                                picture = cell.person?.let { p -> { PersonFace(p.shown, crop, 28.dp) } }
                                    ?: cell.category?.let { of -> { CoverPicture(card(of)?.cover, photos) } },
                                onSeeAll = {
                                    away()
                                    val of: OpenAlbum.Smart? = cell.person ?: cell.category
                                    if (of != null) {
                                        onSmart(of)
                                    } else {
                                        place.one.requestScrollToItem(0)
                                        onSeeAll(cell.group, false)
                                    }
                                },
                            )
                            is SearchCell.Photo -> Tile(
                                cell.item,
                                photos,
                                selected = false,
                                notBackedUp = cell.item.id in waiting,
                                onOpen = { away(); onPhoto(cell.item) },
                                modifier = Modifier,
                                tiles = tiles,
                                choosable = false,
                            )
                            is SearchCell.Less -> Box(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).emberClickable(CircleShape) {
                                    away()
                                    onSeeAll(SearchGroup.OBJECTS.key, true)
                                },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(PhotoSearchResults.lessButton(cell.count), style = Ember.type.label, color = Ember.colors.coralText, textAlign = TextAlign.Center)
                            }
                            is SearchCell.Other -> OtherRow(cell, audioLabel) { away(); onOther(cell.item) }
                            is SearchCell.Nothing -> NothingMatches(
                                onClear = {},
                                why = NoMatch.SEARCH,
                                onClearSearch = { search.query = "" },
                                body = if (features.isEmpty()) SearchText.NOTHING_OFF else SearchText.NOTHING_ON,
                            )
                            is SearchCell.InCloud -> MoreInCloud(cell.count, onCloud, others = cell.others)
                            is SearchCell.NotRead -> Text(
                                PhotoSearchResults.notRead(cell.count),
                                style = Ember.type.meta,
                                color = Ember.colors.textSecondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                            )
                        }
                    }
                }
                val found = runs.sumOf { it.items.size } + categories.size + others.values.sumOf { it.size }
                Announce(search.query, if (pending || all != null) null else if (found == 0 && inCloud > 0) CloudListText.found(inCloud, false, cloudFolder()) else SearchText.results(found))
            }
        }
    }
}

/** Says [what] once the words have settled, to a screen reader only. */
@Composable
private fun Announce(words: String, what: String?) {
    var said by remember { mutableStateOf("") }
    LaunchedEffect(words, what) {
        said = ""
        if (what != null) {
            delay(SAY_AFTER_MS)
            said = what
        }
    }
    Box(
        Modifier.size(1.dp).semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = said
        },
    )
}

private const val SAY_AFTER_MS = 800L

/** Before anything is typed. Low, so that it stands above the keyboard. */
@Composable
private fun SearchStart(
    features: Map<SearchKind, Int>,
    unread: Int,
    smartUi: SmartSearchUi?,
    photos: GalleryModel<ImageBitmap>,
    toTap: List<OpenAlbum.Smart>,
    crop: (FaceRef, (ImageBitmap?) -> Unit) -> () -> Unit,
    onColour: (String) -> Unit,
    onSmart: (OpenAlbum.Smart) -> Unit,
) {
    val c = Ember.colors
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
        if (features.isEmpty() && smartUi?.on != true) {
            if (smartUi != null) IntroCard(smartUi.onOpen)
        } else {
            val people = toTap.filterIsInstance<OpenAlbum.Person>()
            if (people.isNotEmpty()) {
                StartHeading(SearchText.PEOPLE)
                SideRow {
                    for (p in people) {
                        Column(
                            Modifier.width(72.dp).emberClickable(EmberShapes.Sm) { onSmart(p) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(Modifier.size(56.dp).clip(CircleShape).background(c.surface2), contentAlignment = Alignment.Center) {
                                PersonFace(p.shown, crop, 28.dp)
                            }
                            Text(p.name, style = Ember.type.help, color = c.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            val categories = toTap.filterIsInstance<OpenAlbum.Category>()
            if (categories.isNotEmpty()) {
                StartHeading(SearchText.CATEGORIES)
                val cards = photos.row
                SideRow {
                    for (of in categories) {
                        Row(
                            Modifier.heightIn(min = 48.dp).emberClickable(CircleShape) { onSmart(of) }
                                .background(c.surface1, CircleShape).padding(start = 8.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(Modifier.size(32.dp).clip(CircleShape).background(c.placeholder)) {
                                CoverPicture(cards.firstOrNull { it.key == of.key }?.cover, photos)
                            }
                            Text(of.name, style = Ember.type.label, color = c.textPrimary, maxLines = 1)
                        }
                    }
                }
            }
            if (SearchKind.COLOURS in features) {
                StartHeading(SearchText.COLOURS_HEAD)
                Row(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (word in SearchText.COLOURS) {
                        Box(
                            Modifier.weight(1f).height(48.dp).emberClickable(CircleShape) { onColour(word) }.semantics { contentDescription = word },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.fillMaxWidth().height(40.dp).background(colourOf(word), CircleShape).border(1.dp, c.textSecondary.copy(alpha = 0.3f), CircleShape))
                        }
                    }
                }
            }
        }
        if (unread > 0) {
            Text(
                PhotoSearchResults.notRead(unread),
                style = Ember.type.meta,
                color = c.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun StartHeading(title: String) {
    Text(
        title,
        style = Ember.type.sectionLabel,
        color = Ember.colors.textSecondary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp).semantics { heading() },
    )
}

/** A row that slides sideways. */
@Composable
private fun SideRow(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

/** While every Smart feature is off: the way to them. */
@Composable
private fun IntroCard(onOpen: () -> Unit) {
    val c = Ember.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            .emberClickable(EmberShapes.Lg, onClick = onOpen).background(c.surface1, EmberShapes.Lg).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        EmberTintCircle(VaultIcons.AutoFix, c.tints.coral)
        Column(Modifier.weight(1f)) {
            Text(SearchText.INTRO_TITLE, style = Ember.type.rowTitle, color = c.textPrimary)
            Text(SearchText.INTRO_BODY, style = Ember.type.meta, color = c.textSecondary)
        }
        Icon(VaultIcons.ChevronRight, contentDescription = null, tint = c.textSecondary, modifier = Modifier.size(20.dp))
    }
}

/** A category's photo, filling its round place; nothing until it is there, or without one. */
@Composable
private fun CoverPicture(cover: ItemV2?, photos: GalleryModel<ImageBitmap>) {
    if (cover == null) return
    val picture = rememberTileThumbnail(cover.id, cover.thumbId, photos).image ?: return
    Image(picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
}

/** A group's heading: [picture] for a person or a category, its title and number, and "See all", which is never cut. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupHead(head: SearchCell.Head, picture: (@Composable () -> Unit)?, onSeeAll: () -> Unit) {
    val c = Ember.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (picture != null) {
            Box(Modifier.size(56.dp).clip(CircleShape).background(c.surface2), contentAlignment = Alignment.Center) { picture() }
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                Text(head.title, style = Ember.type.rowTitle, color = c.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(itemCount(head.count), style = Ember.type.meta, color = c.textSecondary)
            }
        } else {
            FlowRow(
                Modifier.weight(1f).semantics(mergeDescendants = true) { heading() },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(head.title, style = Ember.type.sectionTitle, color = c.textPrimary)
                Text(head.count.toString(), style = Ember.type.meta, color = c.textSecondary)
            }
        }
        if (head.seeAll) {
            Box(Modifier.heightIn(min = 48.dp).emberClickable(EmberShapes.Xs, onClick = onSeeAll), contentAlignment = Alignment.Center) {
                Text(
                    SearchText.SEE_ALL,
                    style = Ember.type.label,
                    color = c.coralText,
                    maxLines = 1,
                    modifier = Modifier.clearAndSetSemantics { contentDescription = SearchText.seeAll(head.title) },
                )
            }
        }
    }
}

/** A note, a file or a recording, as its own tab names it, in the group's one card. */
@Composable
private fun OtherRow(cell: SearchCell.Other, audioLabel: (ItemV2) -> String, onClick: () -> Unit) {
    val c = Ember.colors
    val item = cell.item
    val icon = when (cell.group) {
        SearchGroup.NOTES -> if (item.noteKind == NoteKind.CHECKLIST) VaultIcons.Checklist else VaultIcons.StickyNote
        SearchGroup.AUDIO -> VaultIcons.GraphicEq
        else -> when (fileKindOf(item)) {
            FileKind.SCAN -> VaultIcons.DocumentScanner
            FileKind.PDF -> VaultIcons.PictureAsPdf
            FileKind.TEXT, FileKind.OTHER -> VaultIcons.Description
        }
    }
    val (title, line) = when (cell.group) {
        SearchGroup.NOTES -> searchNoteRow(item)
        SearchGroup.AUDIO -> shownRecordingName(audioLabel(item), item.originalName, uses24HourClock()) to
            AudioDays.duration(item.durationMs) + " · " + formatDate(item.createdAt)
        else -> displayName(item.originalName) to searchFileLine(item, fileKindOf(item), formatDate(item.addedAt))
    }
    val lines = if (largeText()) 2 else 1
    val shape = groupShape(cell.pos)
    Row(
        Modifier.fillMaxWidth().emberClickable(shape, onClick = onClick).background(c.surface1, shape)
            .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        EmberTintCircle(icon, c.tints.coral)
        Column(Modifier.weight(1f)) {
            Text(title, style = Ember.type.rowTitle, color = c.textPrimary, maxLines = lines, overflow = TextOverflow.Ellipsis)
            if (line != null) Text(line, style = Ember.type.meta, color = c.textSecondary, maxLines = lines, overflow = TextOverflow.Ellipsis)
        }
    }
}
