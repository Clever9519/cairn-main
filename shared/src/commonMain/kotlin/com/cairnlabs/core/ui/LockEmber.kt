package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.Brand
import kotlin.math.hypot
import kotlin.math.min

/*
 * P36.12: the look of every page seen without an open vault: the lock screen's door, and the one layout of the pages
 * about a problem, a repair, a restore, an upgrade, and the locked camera, recorder and share window. Looks only: what
 * a page says, waits for and offers is decided by the screens that use this.
 */

// ---- The door ----

/** The door's width against the window's (the prototype's 46 to 36), and the most it grows to on a wide one. */
private const val DOOR_WIDTH = 46f / 36f
private val DOOR_MOST = 640.dp

/** The orange circle behind the cat: centred on [slot], the place of the cat and the name, and ending where it ends. */
internal fun doorCircle(slot: Rect, window: Float, most: Float): Rect {
    val side = min(window * DOOR_WIDTH, most)
    return Rect(Offset(slot.center.x - side / 2, slot.bottom - side), Size(side, side))
}

/** Whether [door] is behind the whole line at [y] of a window [window] wide, so the phone's own icons there turn dark. */
internal fun doorBehindBar(door: Rect?, window: Float, y: Float): Boolean =
    door != null && listOf(0f, window).all { x -> hypot(x - door.center.x, y - door.center.y) <= door.width / 2 }

/** Where the door is now. It moves with the page, and there is none under a disguise. */
@Stable
internal class LockDoor {
    var home: LayoutCoordinates? = null
    var circle by mutableStateOf<Rect?>(null)
}

/** The door's circle for the place of the cat and the name, in whichever coordinates that place is given. */
@Composable
internal fun doorOf(): (Rect) -> Rect {
    val window = LocalWindowInfo.current.containerSize.width.toFloat()
    val most = with(LocalDensity.current) { DOOR_MOST.toPx() }
    return remember(window, most) { { slot -> doorCircle(slot, window, most) } }
}

/** The brand gradient across the door; the opening movement starts from the same circle. */
internal fun doorBrush(at: Rect): Brush =
    Brush.linearGradient(listOf(Brand.GradientStart, Brand.GradientEnd), start = at.topLeft, end = at.bottomRight)

/** For the lock screen's page: draws the door behind everything, up to the top edge of the window. */
@Composable
internal fun Modifier.lockDoor(door: LockDoor?, onLightGround: (Boolean) -> Unit): Modifier {
    if (door == null) return this
    val say by rememberUpdatedState(onLightGround)
    val window = LocalWindowInfo.current.containerSize.width.toFloat()
    val bar = with(LocalDensity.current) { 12.dp.toPx() }
    LaunchedEffect(door, window, bar) { snapshotFlow { doorBehindBar(door.circle, window, bar) }.collect { say(it) } }
    DisposableEffect(door) { onDispose { say(false) } }
    return onPlaced { door.home = it }.drawBehind {
        val at = door.circle ?: return@drawBehind
        drawCircle(doorBrush(at), radius = at.width / 2, center = at.center)
    }
}

/** For the place of the cat and the name: tells [door] where it is. */
@Composable
internal fun Modifier.doorSlot(door: LockDoor?): Modifier {
    if (door == null) return this
    val of = doorOf()
    return onGloballyPositioned { slot ->
        val home = door.home?.takeIf { it.isAttached } ?: return@onGloballyPositioned
        val corner = home.localPositionOf(slot, Offset.Zero)
        door.circle = of(Rect(corner, Size(slot.size.width.toFloat(), slot.size.height.toFloat())))
    }
}

/** A page shorter than this draws its lock screen tighter, so the pad and the buttons under it fit. */
internal val SNUG_LOCK_BELOW = 680.dp

/** How tall the cat on the door is: it gives way before the keys do. */
internal fun doorCatSize(page: Dp, crowded: Boolean = false): Dp = when {
    page < SHORT_PAGE_BELOW -> SHORT_MARK
    crowded || page < SNUG_LOCK_BELOW -> 84.dp
    else -> 112.dp
}

/** The app's name on the door, under the cat. */
@Composable
internal fun DoorName(name: String, short: Boolean) {
    Text(
        name,
        style = Ember.type.screenTitle.copy(fontWeight = FontWeight.ExtraBold),
        color = Brand.OnEmber,
        modifier = Modifier.padding(top = if (short) 2.dp else 6.dp, bottom = if (short) 7.dp else 20.dp),
    )
}

/**
 * The lock screen's one status line, with the busy mark beside "Checking…". Room for two lines on a tall page, so a
 * longer message does not move the pad.
 */
@Composable
internal fun LockStatusLine(status: UnlockStatus, checking: Boolean, snug: Boolean) {
    val c = Ember.colors
    Row(
        Modifier.heightIn(min = if (snug) 32.dp else 44.dp).fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (checking) BusyIndicator(Modifier.size(24.dp))
        Text(
            status.line,
            style = if (status.alarm) Ember.type.label else Ember.type.listTitle.copy(fontWeight = FontWeight.SemiBold),
            color = if (status.alarm) c.danger else c.textPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** The lock screen's text buttons, side by side where they fit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LockLinks(content: @Composable () -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { content() }
}

// ---- The pages about one thing ----

/**
 * A page that says one thing and asks what to do: a mark, the title, the words ([content], mostly [StepWords]) and the
 * buttons. In the new look they are at the left, as on the first pages, with the buttons at the bottom of the page; with
 * large text or on a short screen they follow the words. The old look is as it was. For use inside a [StepColumn].
 */
@Composable
internal fun StepPage(
    icon: ImageVector?,
    title: String,
    tone: Tone = Tone.INFO,
    /** The old look's space above the mark. */
    top: Dp = 40.dp,
    /** The page has a [StepBar] over it. */
    barred: Boolean = false,
    /** The title is a whole sentence or more, so it is set smaller. */
    sentence: Boolean = false,
    /** The old look's space between the words and the buttons. */
    gap: Dp = 20.dp,
    actions: @Composable () -> Unit,
    content: @Composable () -> Unit = {},
) {
    if (!emberUi()) {
        Spacer(Modifier.height(top))
        if (icon != null) {
            HeroIcon(icon, tone = tone)
            Spacer(Modifier.height(24.dp))
        }
        Title(title)
        content()
        Spacer(Modifier.height(gap))
        actions()
        return
    }
    Column(Modifier.fillMaxWidth().heightIn(min = stepPageRoom(barred))) {
        StepHead(icon, title, tone, sentence)
        content()
        // Takes what is left of the page; nothing once the page is longer than the screen.
        Spacer(Modifier.weight(1f))
        Column(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) { actions() }
    }
}

/** The new look's mark and title. */
@Composable
internal fun StepHead(icon: ImageVector?, title: String, tone: Tone = Tone.INFO, sentence: Boolean = false) {
    if (icon != null) {
        val (container, content) = toneTile(tone)
        Box(Modifier.padding(top = 8.dp, bottom = 18.dp).size(64.dp).background(container, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(30.dp))
        }
    }
    if (sentence) {
        Text(
            title,
            style = Ember.type.screenTitle,
            color = Ember.colors.textPrimary,
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).semantics { heading() },
        )
    } else {
        PageHeading(title, tight = false, Modifier.padding(top = if (icon == null) 8.dp else 0.dp, bottom = 10.dp))
    }
}

/** A paragraph of a [StepPage]. */
@Composable
internal fun StepWords(text: String) {
    if (!emberUi()) {
        Body(text)
        return
    }
    Text(text, style = Ember.type.body, color = Ember.colors.textSecondary, modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp))
}

/** The small line over a card of choices. */
@Composable
internal fun StepLabel(text: String, top: Dp = 0.dp) {
    if (emberUi()) {
        Text(
            emberCase(text),
            style = Ember.type.sectionLabel,
            color = Ember.colors.textSecondary,
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = if (top > 0.dp) 20.dp else 0.dp, bottom = 8.dp),
        )
        return
    }
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = top, bottom = 8.dp),
    )
}

/** What is left of the screen for a [StepPage]: less the page's own padding, and the step bar. */
@Composable
private fun stepPageRoom(barred: Boolean): Dp {
    val bar = if (barred) 18.dp + with(LocalDensity.current) { MaterialTheme.typography.labelMedium.lineHeight.toDp() } else 0.dp
    return (LocalPageHeight.current - 32.dp - bar).coerceAtLeast(0.dp)
}
