package com.cairnlabs.core.ui

import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.backup.auto.grouped
import com.cairnlabs.core.gallery.MonthKey
import com.cairnlabs.core.gallery.MonthRange
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText

/*
 * The new look's filter on Photos, Audio and Files (Owner 2026-12-27; docs/HANDOFF.md): one round button, a sheet with
 * what to show, from when and in which order, and what is chosen as small buttons over the list. Notes and the old look
 * keep their two menus (GalleryFind.kt).
 */

internal object FilterText {
    /** What a screen reader calls the round button. */
    const val BUTTON = "Show, dates and order"
    const val SHOW = "Show"
    const val DATES = "Dates"
    const val ORDER = "Order"
    const val ANY_TIME = "Any time"
    const val FROM = "From"
    const val TO = "To"
    const val NOTHING = "Nothing fits"
    const val ALL = "Show all"
    const val YEAR_BEFORE = "Year before"
    const val NEXT_YEAR = "Next year"

    /** The sheet's button: how many will show. With [everything] chosen it always works, also over a page whose photos are all in albums. */
    fun done(n: Int, everything: Boolean = false): String = if (n <= 0) (if (everything) ALL else NOTHING) else if (n == 1) "Show 1 item" else "Show ${grouped(n)} items"

    fun remove(what: String): String = "Remove $what"
}

/** One small button over the list: [words] is what is chosen, and a tap takes it off. */
internal class ChosenFilter(val words: String, val onRemove: () -> Unit)

/** The small buttons for a kind ([show], null while everything shows) and [range]. */
internal fun chosenFilters(show: String?, range: MonthRange, onShowAll: () -> Unit, onAnyTime: () -> Unit): List<ChosenFilter> =
    listOfNotNull(show?.let { ChosenFilter(it, onShowAll) }, range.label?.let { ChosenFilter(it, onAnyTime) })

/** The round filter button; [on] while something other than everything shows. */
@Composable
internal fun FilterButton(on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Ember.colors
    Box(
        modifier.size(48.dp)
            .background(if (on) c.indicator else c.surface1, CircleShape)
            .border(1.dp, if (on) c.indicatorEdge else c.outline, CircleShape)
            .emberClickable(CircleShape, onClick = onClick)
            .semantics { contentDescription = FilterText.BUTTON },
        contentAlignment = Alignment.Center,
    ) { Icon(VaultIcons.Tune, contentDescription = null, tint = if (on) c.textPrimary else c.textSecondary, modifier = Modifier.size(22.dp)) }
}

/** A row of its own for the filter: what is [chosen], each with a cross, and [button] at the end. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FilterRow(chosen: List<ChosenFilter>, button: @Composable () -> Unit, modifier: Modifier = Modifier, places: PlaceChoice? = null) {
    val c = Ember.colors
    Column(modifier) {
        // With the three places the button stands in their row, and what is chosen has a row only when there is any.
        if (places != null) PlaceRow(places, button)
        if (places == null || chosen.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (f in chosen) {
                    Box(
                        Modifier.heightIn(min = 48.dp).emberClickable(CircleShape, onClick = f.onRemove).semantics { contentDescription = FilterText.remove(f.words) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            Modifier.padding(vertical = 4.dp).heightIn(min = 36.dp).background(c.surface1, CircleShape).border(1.dp, c.outline, CircleShape).padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(f.words, style = Ember.type.label, color = c.textPrimary, modifier = Modifier.weight(1f, fill = false))
                            Icon(VaultIcons.Close, contentDescription = null, tint = c.textSecondary, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
            if (places == null) button()
        }
    }
}

/**
 * A list's filter. Nothing [chosen]: its [button] stands at the end of the first header's line ([inHeader]). Otherwise,
 * and where the list has no header to stand on, it has a row of its own ([FilterRow]).
 */
internal class ListFilter(val chosen: List<ChosenFilter>, val inHeader: Boolean, val places: PlaceChoice? = null, val button: @Composable () -> Unit)

/** Whether the filter button stands on the first header's line, not on a row of its own. */
internal fun filterOnHeader(chosen: Boolean, searching: Boolean, selecting: Boolean, headers: Int): Boolean =
    !chosen && !searching && !selecting && headers > 0

/** The filter of a list with [headers] headers; [sheet] is drawn while it is open, with what closes it. Never while choosing. Null in the old look. */
@Composable
internal fun listFilter(
    chosen: List<ChosenFilter>,
    searching: Boolean,
    selecting: Boolean,
    headers: Int,
    /** The three places: then the button stands in their row. */
    places: PlaceChoice? = null,
    sheet: @Composable (close: () -> Unit) -> Unit,
): ListFilter? {
    if (!emberUi()) return null
    var open by remember { mutableStateOf(false) }
    if (open && !selecting) sheet { open = false }
    return ListFilter(chosen, places == null && filterOnHeader(chosen.isNotEmpty(), searching, selecting, headers), places) { FilterButton(chosen.isNotEmpty(), { open = true }) }
}

/** The years the dates go over: those of [months], and of what is chosen already. */
internal fun filterYears(months: List<MonthKey>, range: MonthRange): IntRange? {
    val all = (months + listOfNotNull(range.from, range.to)).map { it.year }
    return if (all.isEmpty()) null else all.min()..all.max()
}

/** [now] with [end] ("From" or "To") at [month]; null: that end is open. Always the right way round. */
internal fun MonthRange.withEnd(end: String, month: MonthKey?): MonthRange =
    (if (end == FilterText.FROM) copy(from = month) else copy(to = month)).inOrder()

/**
 * Show, Dates and Order. Nothing changes behind it until its button is pressed, which says how many will show ([count]);
 * closing it any other way leaves everything as it was. The first of [shows] is everything.
 */
@Composable
internal fun <S, O> FilterSheet(
    shows: List<S>,
    show: S,
    showLabel: (S) -> String,
    range: MonthRange,
    /** Every month there is something from, by an order's date. */
    months: (O) -> List<MonthKey>,
    orders: List<O>,
    order: O,
    orderLabel: (O) -> String,
    count: (S, MonthRange, O) -> Int,
    onDone: (S, MonthRange, O) -> Unit,
    onDismiss: () -> Unit,
    /** What the list shows now: a change of it, as by an import, counts again. */
    list: Any?,
) {
    var newShow by remember { mutableStateOf(show) }
    var newRange by remember { mutableStateOf(range) }
    var newOrder by remember { mutableStateOf(order) }
    var picking by remember { mutableStateOf<String?>(null) }
    val fits = remember(newShow, newRange, newOrder, list) { count(newShow, newRange, newOrder) }
    val everything = newShow == shows.first() && newRange.any
    VaultSheet(
        onDismiss = onDismiss,
        bottom = 12.dp,
        foot = {
            PrimaryAction(
                FilterText.done(fits, everything),
                { onDone(newShow, newRange, newOrder) },
                Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                enabled = fits > 0 || everything,
            )
        },
    ) {
        FilterPart(FilterText.SHOW, first = true) {
            for (s in shows) ChoicePill(showLabel(s), s == newShow, { newShow = s })
        }
        FilterPart(FilterText.DATES, oneOf = false) {
            ChoicePill(FilterText.ANY_TIME, newRange.any, { newRange = MonthRange() })
            for ((end, month) in listOf(FilterText.FROM to newRange.from, FilterText.TO to newRange.to)) {
                ChoicePill(if (month == null) end else "$end ${month.shortLabel}", month != null, { picking = end }, role = Role.Button)
            }
        }
        FilterPart(FilterText.ORDER) {
            for (o in orders) ChoicePill(orderLabel(o), o == newOrder, { newOrder = o })
        }
    }
    picking?.let { end ->
        MonthSheet(
            title = end,
            chosen = if (end == FilterText.FROM) newRange.from else newRange.to,
            years = remember(end) { filterYears(months(newOrder), newRange) } ?: return@let,
            onPick = { month -> newRange = newRange.withEnd(end, month); picking = null },
            onDismiss = { picking = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterPart(title: String, first: Boolean = false, oneOf: Boolean = true, choices: @Composable () -> Unit) {
    Text(
        title,
        style = Ember.type.label,
        color = Ember.colors.textSecondary,
        modifier = Modifier.padding(top = if (first) 0.dp else 12.dp, bottom = 2.dp).semantics { heading() },
    )
    FlowRow(
        Modifier.fillMaxWidth().then(if (oneOf) Modifier.selectableGroup() else Modifier),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { choices() }
}

/** One choice of the sheet, 48 dp to the finger; the inverse of the canvas while [selected]. */
@Composable
internal fun ChoicePill(label: String, selected: Boolean, onClick: () -> Unit, role: Role = Role.RadioButton, enabled: Boolean = true) {
    val c = Ember.colors
    Box(
        Modifier.heightIn(min = 48.dp)
            .then(if (enabled) Modifier.emberClickable(CircleShape, role = role, onClick = onClick) else Modifier.alpha(0.4f).semantics(mergeDescendants = true) { disabled() })
            .semantics { this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.padding(vertical = 4.dp).heightIn(min = 38.dp).background(if (selected) c.inverse else Color.Transparent, CircleShape)
                .border(1.dp, if (selected) c.inverse else c.outline, CircleShape)
                .padding(horizontal = 14.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) { Text(label, style = Ember.type.label, color = if (selected) c.onInverse else c.textPrimary) }
    }
}

private const val MONTHS_ACROSS = 4
private const val MONTHS_ACROSS_LARGE = 3

/** One month for "From" or "To": a year with its twelve months, or any time. */
@Composable
internal fun MonthSheet(title: String, chosen: MonthKey?, years: IntRange, onPick: (MonthKey?) -> Unit, onDismiss: () -> Unit) {
    val c = Ember.colors
    var year by remember { mutableStateOf(chosen?.year ?: years.last) }
    VaultSheet(onDismiss = onDismiss, title = title) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            VaultIconButton(onClick = { year-- }, enabled = year > years.first) { Icon(VaultIcons.ChevronLeft, contentDescription = FilterText.YEAR_BEFORE) }
            Text(
                year.toString(),
                style = Ember.type.screenTitle,
                color = c.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 88.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
            VaultIconButton(onClick = { year++ }, enabled = year < years.last) { Icon(VaultIcons.ChevronRight, contentDescription = FilterText.NEXT_YEAR) }
        }
        val across = if (largeText()) MONTHS_ACROSS_LARGE else MONTHS_ACROSS
        Column(Modifier.padding(vertical = 8.dp).selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in (1..12).map { MonthKey(year, it) }.chunked(across)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (m in row) {
                        val on = m == chosen
                        Box(
                            Modifier.weight(1f).heightIn(min = 48.dp).background(if (on) c.inverse else c.surface3, MONTH_SHAPE)
                                .emberClickable(MONTH_SHAPE, role = Role.RadioButton, onClick = { onPick(m) })
                                .semantics { contentDescription = m.label; selected = on },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                m.shortLabel.substringBefore(' '),
                                style = Ember.type.label,
                                color = if (on) c.onInverse else c.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Clip,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.size(4.dp))
        QuietAction(FilterText.ANY_TIME, { onPick(null) }, Modifier.fillMaxWidth())
    }
}

private val MONTH_SHAPE = RoundedCornerShape(14.dp)
