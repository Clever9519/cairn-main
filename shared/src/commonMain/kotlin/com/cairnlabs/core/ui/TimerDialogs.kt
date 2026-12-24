package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.TimerActions
import com.cairnlabs.core.gallery.Timers
import com.cairnlabs.core.notes.JournalDays
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberGroupDivider
import com.cairnlabs.core.ui.ember.EmberSettingsRow
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.EmberTrailing
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons

/**
 * The open vault's "Delete after…" and "Keep" (P18.9), for every screen with a ⋮ menu. Null where there is no
 * open vault (a locked screen, Recently deleted's own viewer): such a menu then has no timer lines.
 */
internal val LocalTimerActions = compositionLocalOf<TimerActions?> { null }

/** The ⋮ lines for [items]: "Delete after…", and "Keep" when one has a timer. Empty without a vault or for hidden items. */
@Composable
internal fun timerEntries(items: List<ItemV2>): List<Pair<String, (() -> Unit)?>> =
    LocalTimerActions.current?.entries(items).orEmpty()

/** "Deleted for good on 25 Nov 2026, 14:30" for [item]'s timer, or null for none (a Details row). */
@Composable
internal fun timerLine(item: ItemV2): String? {
    if (!item.hasTimer) return null
    val zone = LocalTimerActions.current?.zoneOffsetMs ?: { 0 }
    return "Deleted for good on " + timerClock()(Timers.describe(item.deleteAfter, zone(item.deleteAfter)))
}

/** A timer's time as it is written: under Ember by the phone's 12 or 24 hour setting, else 24 hour. */
@Composable
private fun timerClock(): (String) -> String {
    if (!emberUi()) return { it }
    val is24 = uses24HourClock()
    return { clockStamp(it, is24) }
}

/** The small timer badge on a tile: a soft dark disc so it reads on any picture, as the favourite star does. */
@Composable
internal fun TimerBadge(modifier: Modifier = Modifier) {
    Box(
        modifier.size(22.dp).background(Color.Black.copy(alpha = 0.35f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(VaultIcons.Timer, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
    }
}

/** The small timer mark on a list row, next to the name (as a favourite's star is). */
@Composable
internal fun TimerMark(modifier: Modifier = Modifier) {
    Icon(
        VaultIcons.Timer,
        contentDescription = "Auto-delete timer set",
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.size(16.dp),
    )
}

/** A card's line for an item with a timer ("Auto-delete timer set"), under or above its text; never says when. */
@Composable
internal fun TimerNoteLine(modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(VaultIcons.Timer, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
        Spacer(Modifier.size(4.dp))
        Text("Auto-delete timer set", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The sheet and dialog of [timers]: "Delete after…", and the notice when a change could not be written. */
@Composable
internal fun TimerDialogs(timers: TimerActions) {
    val asking = timers.asking
    if (asking != null) DeleteAfterSheet(asking, timers)
    timers.problem?.let { problem ->
        VaultDialog(
            title = "The timer was not changed",
            onDismiss = timers::dismissProblem,
            confirm = DialogAction("OK", timers::dismissProblem),
            dismiss = null,
            text = problem,
        )
    }
}

/** What "Delete after…" promises, in one place for the dialog and the tests. */
internal fun deleteAfterPromise(count: Int): String {
    val what = if (count == 1) "This item" else "These $count items"
    return "$what will be deleted for good when the time runs out. It does not go to Recently deleted. " +
        "It goes the first time the vault is open after that time, or within a minute if the vault is open then. " +
        "Keep removes the timer."
}

/** It explains what a timer does and offers more than yes or no, so it is a sheet (DESIGN.md). */
@Composable
private fun DeleteAfterSheet(ids: List<com.cairnlabs.core.format.ObjectId>, timers: TimerActions) {
    val count = ids.size
    // Deleting an item drops its link from an incident or a record (review M2): said before, not found out after.
    val warning = remember { Timers.linkWarning(timers.attachedCount(ids)) }
    var picking by remember { mutableStateOf(false) }
    var day by remember { mutableStateOf<Int?>(null) }
    val today = remember { timers.today() }
    var month by remember { mutableStateOf(JournalDays.monthOf(today + 1)) }
    VaultSheet(onDismiss = timers::cancel, title = if (picking) "Delete on…" else "Delete after…") {
        if (!picking && emberUi()) {
            EmberDeleteAfterChoices(count, warning, timers, onPick = { picking = true })
            QuietAction("Cancel", timers::cancel, Modifier.align(Alignment.CenterHorizontally))
        } else if (!picking) {
            Text(deleteAfterPromise(count), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            warning?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            Spacer(Modifier.size(8.dp))
            for (preset in Timers.Preset.entries) {
                SheetRow(VaultIcons.Timer, preset.label, onClick = { timers.set(preset) })
            }
            SheetRow(VaultIcons.ChevronRight, "Pick a date", onClick = { picking = true })
            QuietAction("Cancel", timers::cancel, Modifier.align(Alignment.CenterHorizontally))
        } else {
            MonthCalendar(
                month = month,
                selected = day,
                today = today,
                hasEntries = { false },
                onSelect = { if (Timers.canPick(it, today)) day = it },
                onMonth = { month = it },
            )
            val clock = timerClock()
            Text(
                day?.let { Timers.pickedLine(it, timers.now(), timers.zoneOffsetMs, clock) } ?: "Choose a day after today.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 12.dp),
            )
            TonalAction("Set", { day?.let { timers.setDay(it) } }, enabled = day != null)
            QuietAction("Back", { picking = false }, Modifier.align(Alignment.CenterHorizontally))
        }
    }
}

/** Ember's "Delete after…" choices: the promise, the warning in red, and the presets as one settings card. */
@Composable
private fun EmberDeleteAfterChoices(count: Int, warning: String?, timers: TimerActions, onPick: () -> Unit) {
    val c = Ember.colors
    Text(deleteAfterPromise(count), style = Ember.type.meta, color = c.textSecondary)
    warning?.let { Text(it, style = Ember.type.meta, color = c.danger, modifier = Modifier.padding(top = 8.dp)) }
    Spacer(Modifier.size(16.dp))
    Column(Modifier.fillMaxWidth().clip(EmberShapes.Md).background(c.surface1)) {
        for (preset in Timers.Preset.entries) {
            EmberSettingsRow(preset.label, onClick = { timers.set(preset) }, icon = VaultIcons.Timer, trailing = EmberTrailing.None)
            EmberGroupDivider()
        }
        EmberSettingsRow("Pick a date", onClick = onPick, icon = VaultIcons.Timer, trailing = EmberTrailing.Chevron)
    }
    Spacer(Modifier.size(8.dp))
}
