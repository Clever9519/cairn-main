package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.backup.NewPhoneChoice
import com.cairnlabs.core.backup.WhatChoice
import com.cairnlabs.core.backup.WhatKind
import com.cairnlabs.core.backup.WhatPeriod
import com.cairnlabs.core.backup.WhatState
import com.cairnlabs.core.backup.auto.grouped
import com.cairnlabs.core.gallery.MonthKey
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberUi

/*
 * docs/PLAN_CLOUD_3.md, 3.13: what comes to a new phone after a restore from Google Drive. Sizes, rules and what fits are
 * [NewPhoneChoice]'s; this page has the words. The new look only.
 */

internal object WhatText {
    const val READING = "Reading your backup"
    const val READING_LINE = "Names, dates and sizes first."
    const val TITLE = "What should come to this phone?"
    const val BODY = "Names, albums, notes and small previews always come."
    const val NOTHING = "Nothing for now"
    const val NOTHING_LINE = "Everything stays in the encrypted cloud. Open or download it any time."
    const val NEWEST = "Only the newest"
    const val NEWEST_LINE = "Pick how far back, and what."
    const val EVERYTHING = "Everything"
    const val EVERYTHING_LINE = "Works without internet."
    const val FAR = "How far back"
    const val LAST_MONTH = "Last month"
    const val LAST_THREE = "Last 3 months"
    const val LAST_YEAR = "Last year"
    const val PICK = "Pick dates"
    const val WHAT = "What"
    const val CONTINUE = "Continue"
    const val KEEP_BOTH_LINE = "Changes show on both phones. Photos from the other phone open from the encrypted cloud."

    fun everything(bytes: Long): String = "$EVERYTHING · ${CloudText.size(bytes)}"
    fun noFit(room: Long): String = "Doesn't fit. This phone has room for ${CloudText.size(room)}."
    fun of(bytes: Long, all: Long): String = "${CloudText.size(bytes)} of ${CloudText.size(all)}"
    fun staysFree(bytes: Long): String = "${CloudText.size(bytes)} stays free"
    fun kindSize(items: Int, bytes: Long): String = "${grouped(items)} · ${CloudText.size(bytes)}"

    fun kind(kind: WhatKind): String = when (kind) {
        WhatKind.PHOTOS -> "Photos"
        WhatKind.VIDEOS -> "Videos"
        WhatKind.RECORDINGS -> "Recordings"
        WhatKind.FILES -> "Files"
    }
}

/** The line above the button in place of the two sizes; null: the sizes. */
internal fun whatLine(choice: WhatChoice, state: WhatState): String? = when {
    state == WhatState.DOES_NOT_FIT -> "This is too much for this phone. Pick less."
    choice != WhatChoice.NEWEST -> null
    state == WhatState.NOTHING_IN_THESE_DATES -> "Nothing from these dates. Only notes and previews come."
    state == WhatState.NO_KIND -> "Only notes and previews come."
    else -> null
}

/** Midnight of the first day of [month], UTC (ms). */
internal fun monthStartMs(month: MonthKey): Long {
    // H. Hinnant's days_from_civil, for the first of the month.
    val y = (if (month.month <= 2) month.year - 1 else month.year).toLong()
    val era = (if (y >= 0) y else y - 399) / 400
    val yoe = y - era * 400
    val mp = (month.month + 9) % 12
    val doy = (153 * mp + 2) / 5
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return (era * 146_097 + doe - 719_468) * 86_400_000L
}

/** "Pick dates" from the month [from] to the month [to], both included; null: that end is open. */
internal fun pickedDates(from: MonthKey?, to: MonthKey?): WhatPeriod.Between {
    val (a, b) = if (from != null && to != null && from > to) to to from else from to to
    val after = b?.let { if (it.month == 12) MonthKey(it.year + 1, 1) else MonthKey(it.year, it.month + 1) }
    return WhatPeriod.Between(a?.let(::monthStartMs) ?: Long.MIN_VALUE, after?.let { monthStartMs(it) - 1 } ?: Long.MAX_VALUE)
}

/** While the lists of the set are read. No percentage: the total is not known yet. */
@Composable
internal fun ReadingBackup(onBack: () -> Unit) {
    StepPage(null, WhatText.READING, barred = true, actions = { QuietAction("Back", onBack) }) {
        StepWords(WhatText.READING_LINE)
        BusyIndicator(Modifier.padding(vertical = 24.dp).size(56.dp))
    }
}

/** [onContinue] with whether files were chosen that are to come. A set with nothing to choose from leaves the page out. */
@Composable
internal fun WhatToFetchPage(ask: NewPhoneChoice, onContinue: (filesComing: Boolean) -> Unit, onBack: () -> Unit) {
    if (!emberUi() || ask.state == WhatState.EMPTY_BACKUP) {
        LaunchedEffect(ask) { onContinue(false) }
        return
    }
    val c = Ember.colors
    val state = ask.state
    val line = whatLine(ask.choice, state)
    var picking by remember { mutableStateOf<String?>(null) }
    StepPage(
        null, WhatText.TITLE, barred = true, sentence = true,
        actions = {
            FlowRowSizes(line, ask)
            PrimaryAction(
                WhatText.CONTINUE,
                { onContinue(ask.choice != WhatChoice.NOTHING && ask.files.items > 0) },
                enabled = state != WhatState.DOES_NOT_FIT,
            )
            QuietAction("Back", onBack)
        },
    ) {
        StepWords(WhatText.BODY)
        Column(Modifier.fillMaxWidth().padding(top = 12.dp).selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WhatCard(WhatText.NOTHING, WhatText.NOTHING_LINE, ask.choice == WhatChoice.NOTHING) { ask.choose(WhatChoice.NOTHING) }
            WhatCard(WhatText.NEWEST, WhatText.NEWEST_LINE, ask.choice == WhatChoice.NEWEST) { ask.choose(WhatChoice.NEWEST) }
            val fits = ask.canChoose(WhatChoice.EVERYTHING)
            WhatCard(
                WhatText.everything(ask.sizeOf(WhatPeriod.Everything)),
                if (fits) WhatText.EVERYTHING_LINE else WhatText.noFit(ask.room),
                ask.choice == WhatChoice.EVERYTHING,
                enabled = fits,
            ) { ask.choose(WhatChoice.EVERYTHING) }
        }
        if (ask.choice == WhatChoice.NEWEST) {
            val period = ask.period
            WhatHeading(WhatText.FAR)
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, choice) in listOf(WhatText.LAST_MONTH to ask.lastMonth, WhatText.LAST_THREE to ask.lastThreeMonths, WhatText.LAST_YEAR to ask.lastYear)) {
                    val on = period == choice
                    ChoicePill(label, on, { ask.choose(choice) }, enabled = on || ask.fits(choice))
                }
                ChoicePill(WhatText.PICK, period is WhatPeriod.Between, {
                    if (period !is WhatPeriod.Between) {
                        val from = (period as? WhatPeriod.Newest)?.from
                        ask.choose(pickedDates(from?.let { MonthKey.of(it, 0) }, null))
                    }
                })
                if (period is WhatPeriod.Between) {
                    for ((end, month) in listOf(FilterText.FROM to period.fromMonth(), FilterText.TO to period.toMonth())) {
                        ChoicePill(if (month == null) end else "$end ${month.shortLabel}", month != null, { picking = end }, role = Role.Button)
                    }
                }
            }
            WhatHeading(WhatText.WHAT)
            ListGroup {
                for (kind in WhatKind.entries) {
                    val on = kind in ask.kinds
                    val size = ask.ofKind(kind)
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).background(c.surface1).toggleable(on, role = Role.Checkbox) { ask.tick(kind, it) }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        EmberTickBox(on)
                        Column(Modifier.weight(1f)) {
                            Text(WhatText.kind(kind), style = Ember.type.rowTitle, color = c.textPrimary)
                            Text(WhatText.kindSize(size.items, size.bytes), style = Ember.type.meta, color = c.textSecondary)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
    val between = ask.period as? WhatPeriod.Between
    picking?.takeIf { between != null }?.let { end ->
        val oldest = ask.oldest
        val newest = ask.newest
        if (oldest == null || newest == null) return@let
        val from = between!!.fromMonth()
        val to = between.toMonth()
        val chosen = if (end == FilterText.FROM) from else to
        val years = listOfNotNull(MonthKey.of(oldest, 0), MonthKey.of(newest, 0), from, to).map { it.year }
        MonthSheet(
            title = end,
            chosen = chosen,
            years = years.min()..years.max(),
            onPick = { month ->
                ask.choose(if (end == FilterText.FROM) pickedDates(month, to) else pickedDates(from, month))
                picking = null
            },
            onDismiss = { picking = null },
        )
    }
}

private fun WhatPeriod.Between.fromMonth(): MonthKey? = if (from == Long.MIN_VALUE) null else MonthKey.of(from, 0)

private fun WhatPeriod.Between.toMonth(): MonthKey? = if (to == Long.MAX_VALUE) null else MonthKey.of(to, 0)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowSizes(line: String?, ask: NewPhoneChoice) {
    val c = Ember.colors
    FlowRow(
        Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (line != null) {
            Text(line, style = Ember.type.label, color = c.textPrimary)
        } else {
            Text(WhatText.of(ask.bytes, ask.sizeOf(WhatPeriod.Everything)), style = Ember.type.label, color = c.textPrimary)
            Text(WhatText.staysFree(ask.freeAfter), style = Ember.type.meta, color = c.textSecondary)
        }
    }
}

@Composable
private fun WhatHeading(text: String) {
    Text(text, style = Ember.type.label, color = Ember.colors.textSecondary, modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp).semantics { heading() })
}

@Composable
private fun WhatCard(title: String, line: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Ember.colors
    Row(
        Modifier.fillMaxWidth().background(c.surface2, EmberShapes.Md).border(1.dp, if (selected) c.coral else c.surface2, EmberShapes.Md)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected, onClick = null, enabled = enabled, colors = RadioButtonDefaults.colors(selectedColor = c.coral, unselectedColor = c.textSecondary))
        Column(Modifier.weight(1f)) {
            Text(title, style = Ember.type.rowTitle, color = c.textPrimary, modifier = Modifier.alpha(if (enabled) 1f else 0.4f))
            // The reason it is grey stays readable.
            Text(line, style = Ember.type.meta, color = c.textSecondary)
        }
    }
}
