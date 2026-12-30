package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberAdaptive
import com.cairnlabs.core.ui.ember.EmberSheetHandle
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.ember.emberWidthClass
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What the viewer's gestures tell the Details that come up with the finger. Main thread. */
internal interface ViewerRise {
    /** One finger at 1x went mainly up past the slop. False: not now; the gesture is the pager's. */
    fun riseStart(): Boolean

    /** The finger moved by [dy] px; upward is negative. */
    fun riseBy(dy: Float)

    /** Let go at [velocityY] px/s; [opens]: far or fast enough ([opensOnSwipeUp]). */
    fun riseEnd(opens: Boolean, velocityY: Float)

    /** The gesture was taken away: back down. */
    fun riseCancel()
}

/** Whether a sheet let go [downDp] under its place, moving down at [velocityDpS], goes. Upward it always comes back. */
internal fun sheetCloses(downDp: Float, velocityDpS: Float): Boolean = when {
    velocityDpS <= -SHEET_FLING_DP_S -> false
    velocityDpS >= SHEET_FLING_DP_S -> downDp > 0f
    else -> downDp >= SHEET_CLOSE_DP
}

private const val SHEET_FLING_DP_S = 400f
private const val SHEET_CLOSE_DP = 72f

/**
 * How far a sheet has come up: with the finger, or by itself to open or closed. Read in the layer and draw phases only, so a
 * moving sheet never recomposes. One job moves it, and a touch stops that.
 */
@Stable
internal class RisingSheet(private val scope: CoroutineScope) {
    private enum class Goal { HELD, OPEN, CLOSED }

    private var goal by mutableStateOf(Goal.CLOSED)
    private var up by mutableFloatStateOf(0f)
    private var height by mutableFloatStateOf(0f)
    private var job: Job? = null
    private var speed = 0f

    /** False under "Remove animations": it jumps. */
    var animate = true
    var onClosed: () -> Unit = {}

    /** Open or on its way there: what is under it is out of reach. */
    val isOpen: Boolean get() = goal == Goal.OPEN

    /** A finger has it, or had it last. */
    val held: Boolean get() = goal == Goal.HELD

    /** Px of it above the window's end. */
    val shown: Float get() = up.coerceIn(0f, height)
    val hiddenPx: Float get() = height - shown
    val part: Float get() = if (height > 0f) shown / height else 0f

    /** A touch holds it where it is. */
    fun hold() {
        job?.cancel()
        job = null
        speed = 0f
        up = if (height > 0f) shown else up
        goal = Goal.HELD
    }

    /** Moves it up by [px]; what it took of that. Before it is measured it only counts. */
    fun by(px: Float): Float {
        hold()
        val was = up
        up = (up + px).coerceIn(0f, if (height > 0f) height else Float.MAX_VALUE)
        return up - was
    }

    /** [velocity] in px/s, upward positive, here and below. */
    fun open(velocity: Float = 0f) {
        goal = Goal.OPEN
        speed = velocity
        if (height > 0f) move(height)
    }

    fun close(velocity: Float = 0f) {
        goal = Goal.CLOSED
        speed = velocity
        move(0f)
    }

    /** Pulled down by a finger and let go. One that is closing already goes on. */
    fun letGo(velocity: Float, density: Float) {
        if (!held) return
        if (sheetCloses(hiddenPx / density, -velocity / density)) close(velocity) else open(velocity)
    }

    /** Gone at once, with what it showed. */
    fun drop() {
        job?.cancel()
        job = null
        goal = Goal.CLOSED
        up = 0f
        height = 0f
    }

    /** Laid out [px] high: at first, and when what is in it changes. An open sheet grows to its new height, and is never short of it. */
    fun sized(px: Float) {
        if (px == height) return
        val resting = goal == Goal.OPEN && job?.isActive != true && height > 0f
        height = px
        when (goal) {
            Goal.OPEN -> if (resting && up >= px) up = px else move(px)
            Goal.HELD, Goal.CLOSED -> up = up.coerceAtMost(px)
        }
    }

    private fun move(to: Float) {
        job?.cancel()
        if (!animate || shown == to) return arrived(to)
        job = scope.launch {
            Animatable(shown).animateTo(to, VaultMotion.settle(1f), speed) {
                up = value
                speed = velocity
            }
            arrived(to)
        }
    }

    private fun arrived(to: Float) {
        up = to
        speed = 0f
        if (goal == Goal.CLOSED) onClosed()
    }
}

/**
 * The new look's Details of an open photo: a sheet in the viewer's own window, so that it can come up with the finger that
 * swipes. It looks and closes as [VaultSheet] does: the handle, a pull down, a tap beside it, Back ([holdBack]).
 */
@Composable
internal fun ViewerDetailsSheet(
    sheet: RisingSheet,
    title: String,
    holdBack: @Composable (onBack: () -> Unit) -> Unit,
    foot: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!emberUi()) return
    val c = Ember.colors
    val density = LocalDensity.current.density
    val floating = emberWidthClass().wide
    val shape = if (floating) RoundedCornerShape(28.dp) else RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    holdBack { sheet.close() }
    // The list inside scrolls first; at its top the same pull takes the sheet down, and going up brings it back first.
    val touching = remember { booleanArrayOf(false) }
    val pull = remember(sheet, density) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                if (source == NestedScrollSource.UserInput && available.y < 0f && sheet.hiddenPx > 0f) Offset(0f, -sheet.by(-available.y)) else Offset.Zero

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                if (touching[0] && source == NestedScrollSource.UserInput && available.y > 0f) Offset(0f, -sheet.by(-available.y)) else Offset.Zero

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!sheet.held) return Velocity.Zero
                val pulled = sheet.hiddenPx > 0f
                sheet.letGo(-available.y, density)
                return if (pulled) available else Velocity.Zero
            }
        }
    }
    val drag = rememberDraggableState { sheet.by(-it) }
    Box(
        Modifier
            .fillMaxSize()
            .draggable(drag, Orientation.Vertical, onDragStarted = { sheet.hold() }, onDragStopped = { sheet.letGo(-it, density) }),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { drawRect(c.scrimSheet, alpha = sheet.part) }
                .pointerInput(sheet) { detectTapGestures { sheet.close() } }
                .semantics {
                    contentDescription = "Close $title"
                    onClick { sheet.close(); true }
                },
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .statusBarsPadding()
                .onSizeChanged { sheet.sized(it.height.toFloat()) }
                .graphicsLayer { translationY = sheet.hiddenPx }
                .then(
                    if (floating) {
                        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)).padding(bottom = 16.dp).widthIn(max = EmberAdaptive.SheetMax)
                    } else {
                        Modifier
                    },
                )
                .fillMaxWidth()
                .clip(shape)
                .background(c.bgSheet)
                // A tap on the sheet itself is not one beside it.
                .pointerInput(Unit) { detectTapGestures { } }
                .semantics {
                    paneTitle = title
                    dismiss { sheet.close(); true }
                }
                // A mouse wheel scrolls the list only: it has no letting go that would settle the sheet.
                .pointerInput(sheet) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        touching[0] = true
                        try {
                            while (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }) Unit
                        } finally {
                            touching[0] = false
                        }
                    }
                }
                .nestedScroll(pull)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(if (floating) WindowInsetsSides.Horizontal else WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
        ) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                EmberSheetHandle(Modifier.align(Alignment.CenterHorizontally))
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(bottom = 10.dp).semantics { heading() },
                    )
                    content()
                }
                foot?.invoke()
            }
        }
    }
}
