package com.cairnlabs.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.guide.GuideTask
import com.cairnlabs.core.ui.theme.LocalVaultAccents
import com.cairnlabs.core.ui.theme.VaultIcons

internal const val GET_STARTED = "Get started"

/** What a task's button says: what it does (P32.16; "Go" until then). P24.5: the shortcut's adds it; the others open their place. */
internal fun goLabel(task: GuideTask): String = when (task) {
    GuideTask.WORDS -> "Save"
    GuideTask.PHOTO -> "Take"
    GuideTask.SCAN -> "Scan"
    GuideTask.SHORTCUTS -> "Add"
    GuideTask.BACKUP -> "Turn on"
}

internal fun guideCount(done: Int): String = "$done of ${GuideTask.entries.size}"

/** What Get started on Photos shows and does (P23.6). [onGo] null for a task with no place to open. */
class GetStartedState(
    val ticked: Set<GuideTask>,
    val open: Boolean,
    /** The task whose line is showing under it. */
    val about: GuideTask?,
    val onToggle: () -> Unit,
    val onTask: (GuideTask) -> Unit,
    val onGo: (GuideTask) -> (() -> Unit)?,
    /** The "Pro" tag on a task's row, or null. */
    val tag: (GuideTask) -> String? = { null },
) {
    /** The same card with its own open state (P26.2, L13: an empty tab keeps it folded until it is tapped). */
    fun withOpen(open: Boolean, onToggle: () -> Unit) = GetStartedState(ticked, open, about, onToggle, onTask, onGo, tag)
}

/**
 * P23.6 (the prototype's screen 2): closed, one row with a progress ring and "2 of 5"; open, the five tasks. A tap
 * on a task says one line about it, its button ([goLabel]) opens its place, and either ticks it. The same in every area.
 */
@Composable
internal fun GetStartedCard(state: GetStartedState, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val shape = if (state.open) MaterialTheme.shapes.large else CircleShape
    Surface(
        shape = shape,
        color = scheme.surfaceContainer,
        border = BorderStroke(1.dp, scheme.primary.copy(alpha = 0.35f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = state.onToggle)
                    .semantics { stateDescription = if (state.open) "Open" else "Closed" }
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ProgressRing(state.ticked.size, GuideTask.entries.size)
                Text(GET_STARTED, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(guideCount(state.ticked.size), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                Icon(
                    VaultIcons.ExpandMore,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp).rotate(if (state.open) 180f else 0f),
                )
            }
            // Opens in place; the grid below glides down as it does for any row put above it.
            if (state.open) {
                Column(Modifier.padding(start = 16.dp, end = 8.dp, bottom = 6.dp)) {
                    for (task in GuideTask.entries) TaskRow(task, state)
                }
            }
        }
    }
}

@Composable
private fun TaskRow(task: GuideTask, state: GetStartedState) {
    val scheme = MaterialTheme.colorScheme
    val done = task in state.ticked
    // P25.1: a finished task shows only its tick; tapping its row still opens its line.
    val go = if (done) null else state.onGo(task)
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier
                    .weight(1f)
                    .clickable(role = Role.Button) { state.onTask(task) }
                    .semantics { stateDescription = if (done) "Done" else "Not done" }
                    .heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TaskTick(done)
                Text(
                    task.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (done) scheme.onSurfaceVariant else scheme.onSurface,
                    modifier = Modifier.weight(1f, fill = false),
                )
                state.tag(task)?.let { TitleTag(it) }
            }
            if (go != null) {
                val label = goLabel(task)
                VaultTextButton(onClick = go, modifier = Modifier.semantics { contentDescription = "$label: ${task.title}" }) { Text(label) }
            }
        }
        if (state.about == task) {
            Text(
                task.about,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 38.dp, end = 8.dp, bottom = 10.dp),
            )
        }
    }
}

@Composable
private fun TaskTick(done: Boolean) {
    val ok = LocalVaultAccents.current.ok
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(26.dp)
            .then(if (done) Modifier.background(ok, CircleShape) else Modifier.border(2.dp, scheme.outline, CircleShape)),
        contentAlignment = Alignment.Center,
    ) {
        if (done) Icon(VaultIcons.Check, contentDescription = null, tint = scheme.surface, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun ProgressRing(done: Int, of: Int) {
    val scheme = MaterialTheme.colorScheme
    val track = scheme.surfaceContainerHighest
    val fill = scheme.primary
    Canvas(Modifier.size(34.dp)) {
        val width = 4.dp.toPx()
        val inset = width / 2
        val box = Size(size.width - width, size.height - width)
        drawArc(track, 0f, 360f, useCenter = false, topLeft = Offset(inset, inset), size = box, style = Stroke(width))
        if (done > 0) {
            drawArc(fill, -90f, 360f * done / of, useCenter = false, topLeft = Offset(inset, inset), size = box, style = Stroke(width, cap = StrokeCap.Round))
        }
    }
}
