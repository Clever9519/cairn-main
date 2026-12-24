package com.cairnlabs.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Surface
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clip
import com.cairnlabs.core.ui.theme.pressScale
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.notes.JournalDays
import com.cairnlabs.core.notes.JournalLibrary
import com.cairnlabs.core.notes.YearMonth
import com.cairnlabs.core.ui.theme.CappedText
import com.cairnlabs.core.ui.theme.TAB_FONT_SCALE
import com.cairnlabs.core.ui.theme.VaultIcons
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.graphics.Color
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberEmptyState
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.emberPress
import com.cairnlabs.core.ui.ember.emberReduced
import com.cairnlabs.core.ui.ember.emberUi

/**
 * A month in plain Compose (P18.4, F2): Monday first, a dot under each day
 * that has an entry, today ringed, the chosen day filled. A swipe sideways,
 * or the two arrows, changes the month. It reads no note: [hasEntries] is
 * answered from the index.
 */
@Composable
fun MonthCalendar(
    month: YearMonth,
    selected: Int?,
    today: Int,
    hasEntries: (Int) -> Boolean,
    onSelect: (Int) -> Unit,
    onMonth: (YearMonth) -> Unit,
    modifier: Modifier = Modifier,
) {
    var drag by remember { mutableStateOf(0f) }
    // Ember (Android): the month in listTitle, weekdays in caption, and Ember day cells.
    val ember = emberUi()
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            VaultIconButton(onClick = { onMonth(month.plus(-1)) }) {
                Icon(VaultIcons.ChevronRight, contentDescription = "Previous month", modifier = Modifier.rotate(180f))
            }
            Text(
                month.label,
                style = if (ember) Ember.type.listTitle else MaterialTheme.typography.titleMedium,
                fontWeight = if (ember) FontWeight.Medium else FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            VaultIconButton(onClick = { onMonth(month.plus(1)) }) {
                Icon(VaultIcons.ChevronRight, contentDescription = "Next month")
            }
        }
        // Seven columns share the width: past this the weekday names break mid-word.
        CappedText(TAB_FONT_SCALE) {
            Row(Modifier.fillMaxWidth()) {
                for (name in JournalDays.WEEKDAYS) {
                    Text(
                        name,
                        style = if (ember) Ember.type.caption else MaterialTheme.typography.labelSmall,
                        color = if (ember) Ember.colors.textTertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Column(
                Modifier.fillMaxWidth().pointerInput(month) {
                    detectHorizontalDragGestures(
                        onDragStart = { drag = 0f },
                        onDragEnd = {
                            // A swipe left shows the next month; right, the one before.
                            if (drag < -SWIPE_PX) onMonth(month.plus(1)) else if (drag > SWIPE_PX) onMonth(month.plus(-1))
                            drag = 0f
                        },
                        onDragCancel = { drag = 0f },
                    ) { _, amount -> drag += amount }
                },
            ) {
                for (week in JournalDays.grid(month).chunked(7)) {
                    Row(Modifier.fillMaxWidth()) {
                        for (day in week) {
                            Box(Modifier.weight(1f).aspectRatio(1f), contentAlignment = Alignment.Center) {
                                if (day != null) {
                                    if (ember) {
                                        EmberDayCell(day, day == selected, day == today, hasEntries(day), onSelect)
                                    } else {
                                        DayCell(day, day == selected, day == today, hasEntries(day), onSelect)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val SWIPE_PX = 80f

@Composable
private fun DayCell(day: Int, selected: Boolean, isToday: Boolean, dot: Boolean, onSelect: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val number = JournalDays.civil(day).third
    val words = JournalDays.longLabel(day) + (if (isToday) ", today" else "") + if (dot) ", has entries" else ""
    // The whole cell takes the tap; the circle drawn in it is 40 dp.
    Box(
        Modifier.fillMaxSize()
            .pressScale()
            .clip(CircleShape)
            .clickable { onSelect(day) }
            .semantics { contentDescription = words },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(40.dp)
                .then(if (selected) Modifier.background(scheme.primary, CircleShape) else Modifier)
                .then(if (isToday && !selected) Modifier.border(BorderStroke(1.5.dp, scheme.primary), CircleShape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                number.toString(),
                style = MaterialTheme.typography.bodyMedium,
                color = if (selected) scheme.onPrimary else scheme.onSurface,
                fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
            )
            if (dot) {
                Box(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(5.dp)
                        .background(if (selected) scheme.onPrimary else scheme.primary, CircleShape),
                )
            }
        }
    }
}

/**
 * Ember's day (adapting.md "Calendar (journal)"): the number in `meta`; the chosen day an `inverse` disc, today a
 * coral ring, a day with entries a 4 dp coral dot. The fill comes and goes in 150 ms.
 */
@Composable
private fun EmberDayCell(day: Int, selected: Boolean, isToday: Boolean, dot: Boolean, onSelect: (Int) -> Unit) {
    val c = Ember.colors
    val number = JournalDays.civil(day).third
    val words = JournalDays.longLabel(day) + (if (isToday) ", today" else "") + if (dot) ", has entries" else ""
    val fill by animateColorAsState(if (selected) c.inverse else Color.Transparent, EmberMotion.quick(), label = "dayFill")
    val ink by animateColorAsState(if (selected) c.onInverse else c.textPrimary, EmberMotion.quick(), label = "dayInk")
    // The whole cell takes the tap; the circle drawn in it is 40 dp.
    Box(
        Modifier.fillMaxSize()
            .emberPress()
            .clip(CircleShape)
            .clickable { onSelect(day) }
            .semantics { contentDescription = words },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(40.dp)
                .background(fill, CircleShape)
                .then(if (isToday && !selected) Modifier.border(BorderStroke(1.5.dp, c.coral), CircleShape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                number.toString(),
                style = Ember.type.meta,
                color = ink,
                fontWeight = if (isToday) FontWeight.Medium else FontWeight.Normal,
            )
            if (dot) {
                Box(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(4.dp)
                        .background(if (selected) c.onInverse else c.unread, CircleShape),
                )
            }
        }
    }
}

/** "Move to another day": the calendar in a dialog; a tap on a day moves the entry there. */
@Composable
fun MoveToDayDialog(
    current: Int,
    today: Int,
    hasEntries: (Int) -> Boolean,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var month by remember { mutableStateOf(JournalDays.monthOf(current)) }
    VaultDialog(
        title = "Move to another day",
        onDismiss = onDismiss,
        confirm = null,
        dismiss = DialogAction("Cancel", onDismiss),
    ) {
        MonthCalendar(month, selected = current, today = today, hasEntries = hasEntries, onSelect = onPick, onMonth = { month = it })
    }
}

/** The Journal list heading for a day: "Today", else "Thursday 20 November 2026". */
internal fun dayHeading(day: Int, today: Int): String = if (day == today) "Today" else JournalDays.longLabel(day)

/**
 * The Journal view (P18.10, from P18.4's calendar view): every entry on one page, newest day first, each day's
 * heading with its entries under it. The month calendar folds into one line at the top; a day tapped there is
 * chosen (the "Write for" button follows it) and, if it has entries, the list scrolls to it.
 */
@Composable
internal fun JournalView(
    library: JournalLibrary,
    onOpen: (ItemV2) -> Unit,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
    list: LazyListState = rememberLazyListState(),
    /** P36.7 (Ember): the tab's title and switch, at the head of the list. */
    header: (@Composable () -> Unit)? = null,
    /** P36.13: the rows' side padding, more in a wide window. */
    edge: Dp = 16.dp,
) {
    val today = library.today()
    val days = library.days
    var calendarOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // Ember (Android): the calendar is a surface1 card that opens and folds in place, the day headings Ember labels.
    val ember = emberUi()
    val reduced = emberReduced()
    val turn by animateFloatAsState(if (calendarOpen) 180f else 0f, EmberMotion.quick(), label = "calendarChevron")
    LazyColumn(
        state = list,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = edge, end = edge, top = 8.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(if (ember) 8.dp else 10.dp),
    ) {
        if (header != null) item(key = "header") { header() }
        item(key = "calendar") {
            val scheme = MaterialTheme.colorScheme
            Surface(
                color = if (ember) Ember.colors.surface1 else scheme.surfaceContainer,
                shape = MaterialTheme.shapes.medium,
                border = if (ember) null else BorderStroke(1.dp, scheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    Row(
                        Modifier.fillMaxWidth().clickable { calendarOpen = !calendarOpen }.heightIn(min = 56.dp).padding(horizontal = 16.dp)
                            .semantics { contentDescription = if (calendarOpen) "Hide the calendar" else "Show the calendar" },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            JournalDays.MONTH_NAMES[library.month.month - 1] + " " + library.month.year,
                            style = if (ember) Ember.type.listTitle else MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            VaultIcons.ExpandMore,
                            contentDescription = null,
                            tint = if (ember) Ember.colors.textSecondary else androidx.compose.material3.LocalContentColor.current,
                            modifier = Modifier.rotate(if (ember) turn else if (calendarOpen) 180f else 0f),
                        )
                    }
                    val calendar: @Composable () -> Unit = {
                        MonthCalendar(
                            month = library.month,
                            selected = library.selected,
                            today = today,
                            hasEntries = library::hasEntries,
                            onSelect = { day ->
                                library.select(day)
                                // The list's own index of that day's heading: one item for the calendar, then a heading and its entries per day.
                                var index = if (header != null) 2 else 1
                                for ((d, entries) in days) {
                                    if (d == day) {
                                        scope.launch { list.animateScrollToItem(index) }
                                        break
                                    }
                                    index += 1 + entries.size
                                }
                            },
                            onMonth = library::showMonth,
                            modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                        )
                    }
                    if (ember) {
                        // Dates and dots only, nothing secret: it may fold away as well as open (360 / 300 ms, Ease).
                        AnimatedVisibility(
                            visible = calendarOpen,
                            enter = expandVertically(EmberMotion.ease(EmberMotion.SheetMs, reduced = reduced)) + EmberMotion.appear(reduced),
                            exit = shrinkVertically(EmberMotion.ease(EmberMotion.SheetCloseMs, reduced = reduced)) + EmberMotion.vanish(),
                        ) { calendar() }
                    } else if (calendarOpen) {
                        calendar()
                    }
                }
            }
        }
        if (days.isEmpty()) {
            item(key = "none") {
                Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.TopCenter) {
                    // P26.10 (B8): entries exist but the search hides them all: say so, as Notes does.
                    if (ember) {
                        // Ember's empty state: a tinted circle, the words, no action (the Today button is below).
                        if (library.entryCount > 0) {
                            EmberEmptyState(VaultIcons.Search, JOURNAL_NO_MATCH_TITLE, body = JOURNAL_NO_MATCH_BODY, pose = CatPose.Mood(CatMood.NOTHING_FOUND), tint = Ember.colors.tints.amber)
                        } else {
                            EmberEmptyState(VaultIcons.NoteAdd, NO_ENTRIES_TITLE, body = NO_ENTRIES_BODY, tint = Ember.colors.tints.amber)
                        }
                    } else if (library.entryCount > 0) {
                        EmptyState(CatPose.Sitting(Glance.RIGHT), JOURNAL_NO_MATCH_TITLE, body = JOURNAL_NO_MATCH_BODY, bubble = VaultIcons.NoteAdd, rises = false)
                    } else {
                        EmptyState(CatPose.Sitting(), NO_ENTRIES_TITLE, body = NO_ENTRIES_BODY, bubble = VaultIcons.NoteAdd, rises = false)
                    }
                }
            }
        }
        for ((day, entries) in days) {
            item(key = "day-$day") {
                Text(
                    journalDayHeading(day, today),
                    style = if (ember) Ember.type.sectionLabel else MaterialTheme.typography.titleSmall,
                    color = when {
                        // Ember: the chosen day in primary text and 500, the others quiet labels (no coral on text that is not news).
                        ember -> if (day == library.selected) Ember.colors.textPrimary else Ember.colors.textLabel
                        day == library.selected -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    fontWeight = if (day == library.selected) (if (ember) FontWeight.Medium else FontWeight.Bold) else FontWeight.Normal,
                    // Ember: on the 32 dp text keyline, 24 dp above the day (with the list's 8 dp gap).
                    modifier = Modifier.padding(start = if (ember) 16.dp else 4.dp, top = if (ember) 16.dp else 4.dp)
                        .clickable { library.select(day) }.heightIn(min = 48.dp).wrapContentHeight(),
                )
            }
            items(entries.size, key = { entries[it].id.toHex() }) { index ->
                NoteCard(entries[index], onClick = { onOpen(entries[index]) }, showJournalMark = false)
            }
        }
    }
}

internal const val NO_ENTRIES_TITLE = "No journal entries yet"
internal const val NO_ENTRIES_BODY = "Tap Today to write the first."
internal const val JOURNAL_NO_MATCH_TITLE = "Nothing matches"
internal const val JOURNAL_NO_MATCH_BODY = "No journal entry has those words."

/** A day's heading in the one-page journal: "Today", "Yesterday", or "Friday 13 November 2026". */
internal fun journalDayHeading(day: Int, today: Int): String = when (day) {
    today -> "Today"
    today - 1 -> "Yesterday"
    else -> JournalDays.longLabel(day)
}

/** The journal's new-entry button: "Today" on today, otherwise the chosen day, so an earlier day can be written for. */
internal fun journalButtonLabel(selected: Int, today: Int): String =
    if (selected == today) "Today" else "Write for " + JournalDays.longLabel(selected).substringBeforeLast(' ')
