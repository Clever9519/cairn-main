package com.cairnlabs.core.ui

import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.EmberShapes
import com.cairnlabs.core.ui.ember.emberReduced
import com.cairnlabs.core.ui.ember.emberUi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.guide.GuideTask
import com.cairnlabs.core.ui.theme.LocalVaultAccents
import com.cairnlabs.core.ui.theme.VaultIcons
import kotlinx.coroutines.delay

internal const val GET_STARTED = "Get started"

/** What a task's button says: what it does (P32.16; "Go" until then). P24.5: the shortcut's adds it; the others open their place. */
internal fun goLabel(task: GuideTask): String = when (task) {
    GuideTask.WORDS -> "Save"
    GuideTask.PHOTO -> "Take"
    GuideTask.SCAN -> "Scan"
    GuideTask.SHORTCUTS -> "Add"
    GuideTask.BACKUP -> "Turn on"
    GuideTask.SMART -> "Open"
}

internal fun guideCount(done: Int, of: Int): String = "$done of $of"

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
    /** P36.11, the new look only: null in the old one. */
    val moments: GuideMoments? = null,
    /** The tasks shown, in order. */
    val tasks: List<GuideTask> = GuideTask.shown(smart = true),
) {
    /** The same card with its own open state (P26.2, L13: an empty tab keeps it folded until it is tapped). */
    fun withOpen(open: Boolean, onToggle: () -> Unit) = GetStartedState(ticked, open, about, onToggle, onTask, onGo, tag, moments, tasks)
}

/** P36.11: what Get started does by itself: it opens once for a moment, and ends once with "You're all set". */
class GuideMoments(
    /** Photos is what the owner sees: no camera, page or question over it. Nothing happens unseen. */
    val inFront: Boolean,
    /** It has not opened by itself yet. */
    val opensNow: Boolean,
    val onOpens: () -> Unit,
    val onFolds: () -> Unit,
    /** All are done: the last card. */
    val allSet: Boolean,
    val onAllSetShown: () -> Unit,
    val onAllSetOver: () -> Unit,
)

/**
 * P23.6 (the prototype's screen 2): closed, one row with a progress ring and "2 of 6"; open, the tasks. A tap
 * on a task says one line about it, its button ([goLabel]) opens its place, and either ticks it. The same in every area.
 */
@Composable
internal fun GetStartedCard(state: GetStartedState, modifier: Modifier = Modifier) {
    if (emberUi()) {
        EmberGetStartedCard(state, modifier)
        return
    }
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = if (state.open) MaterialTheme.shapes.large else CircleShape,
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
                ProgressRing(state.ticked.size, state.tasks.size)
                Text(GET_STARTED, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(guideCount(state.ticked.size, state.tasks.size), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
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
                    for (task in state.tasks) TaskRow(task, state)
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

/** How long Get started stays open the one time it opens by itself (the prototype's 3.6 s). */
internal const val GUIDE_PEEK_MS = 3_600L

/** How long "You're all set" stays. */
internal const val GUIDE_ALL_SET_MS = 4_200L

/** How long the open list shows its last tick before "You're all set" takes its place. */
internal const val GUIDE_TICK_MS = 700L

/** How long the list takes to open or fold. The grid under it moves with it, not after it ([GuideFold]). */
internal const val GUIDE_FOLD_MS = 340

internal const val ALL_SET = "You're all set"
/** [steps]: how many were shown, five where there is no Smart search. */
internal fun allSetDetail(steps: Int) = "All ${if (steps == 5) "five" else "six"} steps are done."

/**
 * Whether the card is changing height now. The rows of the grid glide to a new place by themselves; under a card that
 * grows a little each frame they would trail behind it and cover it, so while this says so they simply follow.
 */
@Stable
internal class GuideFold {
    private var last: Any? = null
    var moving by mutableStateOf(false)

    /** [shape] is all that decides the card's height. True in the very frame it changes. */
    fun follow(shape: Any?): Boolean {
        if (shape != last) {
            // The first one is the card as it was found, which does not move.
            if (last != null) moving = true
            last = shape
        }
        return moving
    }
}

@Composable
internal fun rememberGuideFold(state: GetStartedState?): Boolean {
    val fold = remember { GuideFold() }
    val shape = listOf(state?.open, state?.about, state?.moments?.allSet, state == null)
    val moving = fold.follow(shape)
    LaunchedEffect(shape) {
        delay(GUIDE_FOLD_MS + 160L)
        fold.moving = false
    }
    return moving
}

/** P36.11: Get started in the new look. One line, or that line and the tasks; the last thing it says is [ALL_SET]. */
@Composable
private fun EmberGetStartedCard(state: GetStartedState, modifier: Modifier) {
    val c = Ember.colors
    val moments = state.moments
    val inFront = moments?.inFront == true
    if (moments != null) {
        LaunchedEffect(inFront) {
            if (!inFront || !moments.opensNow || moments.allSet) return@LaunchedEffect
            moments.onOpens()
            // Left early (another tab, a page, the camera), it is folded when the owner comes back.
            try {
                delay(GUIDE_PEEK_MS)
            } finally {
                moments.onFolds()
            }
        }
    }
    // The list shows its last tick first; folded, there is nothing to wait for.
    var allSet by remember { mutableStateOf(moments?.allSet == true && !state.open) }
    var leaving by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(moments)
    // P36.16: once the cat was seen, leaving Photos in any way ends the card for good: another tab, a page, the
    // camera, a lock, or scrolling it out of view.
    var seen by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { if (seen) current?.onAllSetOver?.invoke() } }
    if (moments?.allSet == true) {
        LaunchedEffect(inFront) {
            if (!inFront) {
                if (seen) current?.onAllSetOver?.invoke()
                return@LaunchedEffect
            }
            if (!allSet) {
                delay(GUIDE_TICK_MS)
                allSet = true
            }
            // Noted as it is shown, so a lock in the middle does not bring it back.
            seen = true
            current?.onAllSetShown?.invoke()
            delay(GUIDE_ALL_SET_MS)
            leaving = true
            delay(GUIDE_FOLD_MS.toLong())
            current?.onAllSetOver?.invoke()
        }
    }
    val fold = EmberMotion.ease<IntSize>(GUIDE_FOLD_MS, reduced = emberReduced())
    val fade = EmberMotion.quick<Float>()
    AnimatedVisibility(!leaving, modifier, enter = EnterTransition.None, exit = shrinkVertically(fold) + fadeOut(fade)) {
        Column(Modifier.fillMaxWidth().background(c.surface1, EmberShapes.Lg).clip(EmberShapes.Lg)) {
            if (allSet) {
                AllSet(state.tasks.size)
                return@Column
            }
            val turn by animateFloatAsState(if (state.open) 180f else 0f, EmberMotion.ease(GUIDE_FOLD_MS, reduced = emberReduced()), label = "guide arrow")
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
                EmberRing(state.ticked.size, state.tasks.size)
                Text(GET_STARTED, style = Ember.type.listTitle.copy(fontWeight = FontWeight.Bold), color = c.textPrimary, modifier = Modifier.weight(1f))
                Text(guideCount(state.ticked.size, state.tasks.size), style = Ember.type.meta, color = c.textSecondary)
                Icon(VaultIcons.ExpandMore, contentDescription = null, tint = c.textSecondary, modifier = Modifier.size(24.dp).rotate(turn))
            }
            AnimatedVisibility(state.open, enter = expandVertically(fold) + fadeIn(fade), exit = shrinkVertically(fold) + fadeOut(fade)) {
                Column(Modifier.padding(start = 16.dp, end = 8.dp, bottom = 8.dp)) {
                    for (task in state.tasks) EmberTaskRow(task, state)
                }
            }
        }
    }
}

@Composable
private fun AllSet(steps: Int) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Cat(CatPose.Mood(CatMood.SAVED), Modifier.size(56.dp))
        Column(Modifier.weight(1f)) {
            Text(ALL_SET, style = Ember.type.listTitle.copy(fontWeight = FontWeight.Bold), color = Ember.colors.textPrimary)
            Text(allSetDetail(steps), style = Ember.type.meta, color = Ember.colors.textSecondary)
        }
    }
}

@Composable
private fun EmberTaskRow(task: GuideTask, state: GetStartedState) {
    val c = Ember.colors
    val done = task in state.ticked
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
                Box(
                    Modifier.size(26.dp).then(if (done) Modifier.background(c.success, CircleShape) else Modifier.border(2.dp, c.textTertiary, CircleShape)),
                    contentAlignment = Alignment.Center,
                ) { if (done) Icon(VaultIcons.Check, contentDescription = null, tint = c.bg, modifier = Modifier.size(18.dp)) }
                Text(task.title, style = Ember.type.rowTitle, color = if (done) c.textSecondary else c.textPrimary, modifier = Modifier.weight(1f))
            }
            if (go != null) {
                val label = goLabel(task)
                VaultTextButton(onClick = go, modifier = Modifier.semantics { contentDescription = "$label: ${task.title}" }) {
                    Text(label, color = c.coralText)
                }
            }
        }
        val fold = EmberMotion.ease<IntSize>(GUIDE_FOLD_MS, reduced = emberReduced())
        AnimatedVisibility(state.about == task, enter = expandVertically(fold) + fadeIn(EmberMotion.quick()), exit = shrinkVertically(fold) + fadeOut(EmberMotion.quick())) {
            Text(task.about, style = Ember.type.help, color = c.textSecondary, modifier = Modifier.padding(start = 38.dp, end = 8.dp, bottom = 10.dp))
        }
    }
}

@Composable
private fun EmberRing(done: Int, of: Int) {
    val track = Ember.colors.surface4
    val fill = Ember.colors.coral
    val part by animateFloatAsState(done.toFloat() / of, EmberMotion.ease(EmberMotion.SheetMs, reduced = emberReduced()), label = "guide ring")
    Canvas(Modifier.size(28.dp)) {
        val width = 4.dp.toPx()
        val box = Size(size.width - width, size.height - width)
        val at = Offset(width / 2, width / 2)
        drawArc(track, 0f, 360f, useCenter = false, topLeft = at, size = box, style = Stroke(width))
        if (part > 0f) drawArc(fill, -90f, 360f * part, useCenter = false, topLeft = at, size = box, style = Stroke(width, cap = StrokeCap.Round))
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
