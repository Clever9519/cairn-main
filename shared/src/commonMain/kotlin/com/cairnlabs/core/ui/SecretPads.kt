package com.cairnlabs.core.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import kotlin.math.floor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.cairnlabs.core.ui.theme.VaultIcons
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.cairnlabs.core.protection.KeypadOrder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.unlock.PatternGrid
import com.cairnlabs.core.unlock.Assessment
import com.cairnlabs.core.unlock.PinRules
import com.cairnlabs.core.unlock.SecretEntry
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Registers a callback for "the app went to the background" and returns a
 * function that unregisters it. On Android this is
 * `LockManager::addBackgroundListener`; the pads use it to wipe a
 * half-entered secret, since nothing is unlocked yet for a lock to wipe.
 */
typealias BackgroundSignal = (onBackground: () -> Unit) -> (() -> Unit)

/** For previews and tests: never fires. */
val NoBackgroundSignal: BackgroundSignal = { { } }

/**
 * The pattern being drawn. Holds it in a [SecretEntry], never in Compose
 * state: Compose only sees [revision], a counter that makes the pad redraw.
 * Wiped on [clear], on every new touch, when the app goes to the background,
 * and when the pad leaves the screen. Nothing here is saved state, so a
 * rotation or process death loses the entry, by design.
 */
@Stable
class PatternPadState internal constructor() {
    internal val entry = SecretEntry.pattern()
    internal var revision by mutableIntStateOf(0)
    internal var finger by mutableStateOf<Offset?>(null)

    /**
     * A finger is on the pad (P21.4). Read from the touch alone, never from which dots are on, so the unlock cat
     * can cover its eyes from it (DESIGN principle 4).
     */
    val touching: Boolean get() = finger != null

    /** Draws the trail in the error colour, after a wrong pattern. Cleared by the next touch. */
    var showError by mutableStateOf(false)

    /** Wipes the pattern and takes it off the screen. */
    fun clear() {
        if (disposed) return
        entry.clear()
        finger = null
        showError = false
        revision++
    }

    private var disposed = false

    internal fun dispose() {
        disposed = true
        entry.close()
    }
}

@Stable
class PinPadState internal constructor(private val shuffle: () -> Boolean = { false }) {
    internal val entry = SecretEntry.pin()
    internal var revision by mutableIntStateOf(0)

    /**
     * The digits in the ten places of the pad (P15.5, [KeypadOrder]). Usual unless "Shuffle the PIN
     * keypad" is on, when it is drawn anew each time the pad is shown, after each wrong guess and when
     * the app goes to the background.
     */
    var order: List<Int> by mutableStateOf(KeypadOrder.USUAL)
        private set

    /** True when the pad is shuffled: a press then shows no ripple and no change of shape, so the place pressed is not shown. */
    var shuffled: Boolean by mutableStateOf(false)
        private set

    init {
        draw()
    }

    private fun draw() {
        shuffled = runCatching { shuffle() }.getOrDefault(false)
        order = if (shuffled) KeypadOrder.shuffled() else KeypadOrder.USUAL
    }

    /** Shows the dots in the error colour, after a wrong PIN, and takes the digits to new places. Cleared by the next key. */
    var showError: Boolean
        get() = errorShown
        set(value) {
            if (value && !errorShown) draw()
            errorShown = value
        }

    private var errorShown by mutableStateOf(false)

    /** Digits entered so far. Not secret: the pad shows it as dots. */
    val length: Int get() = revision.let { if (disposed) 0 else entry.length }

    /**
     * Hands the digits to [onPin] and empties the pad, as its OK key does: for a page with its own Continue button
     * (P21.33). Nothing under [PinRules.MIN_DIGITS].
     */
    fun submit(onPin: (SecretBytes) -> Unit) {
        if (disposed || entry.length < PinRules.MIN_DIGITS) return
        errorShown = false
        val pin = entry.take()
        entry.clear()
        revision++
        onPin(pin)
    }

    /**
     * What the digits typed so far are worth (P21.33), for the hint under the dots while a **new** PIN is chosen; null
     * with none. Lengths and warnings only, never the digits; it is read again at each key.
     */
    fun assessment(): Assessment? = revision.let { if (disposed || entry.length == 0) null else PinRules.assess(entry) }

    fun clear() {
        if (disposed) return
        entry.clear()
        errorShown = false
        draw()
        revision++
    }

    private var disposed = false

    internal fun dispose() {
        disposed = true
        entry.close()
    }
}

/**
 * Whether the unlock cat covers its eyes (P21.4, DESIGN principle 4): only "digits typed is above zero" or "a pattern
 * touch is in progress". It takes the count and the touch, never the digits or the dots, and gives back one Boolean.
 */
internal fun catCoversEyes(digitsTyped: Int, patternTouching: Boolean): Boolean = digitsTyped > 0 || patternTouching

/**
 * Whether the PIN pads shuffle their keys (P15.5): read each time a pad is shown or must draw a new
 * order, so a change in Settings counts at once. Provided once, in `VaultApp`, from the install's settings.
 */
val LocalShuffleKeypad = staticCompositionLocalOf<() -> Boolean> { { false } }

@Composable
fun rememberPatternPadState(background: BackgroundSignal): PatternPadState {
    val state = remember { PatternPadState() }
    DisposableEffect(state) { onDispose { state.dispose() } }
    DisposableEffect(state, background) {
        val remove = background { state.clear() }
        onDispose { remove() }
    }
    return state
}

@Composable
fun rememberPinPadState(background: BackgroundSignal): PinPadState {
    val shuffle = LocalShuffleKeypad.current
    val state = remember { PinPadState(shuffle) }
    DisposableEffect(state) { onDispose { state.dispose() } }
    DisposableEffect(state, background) {
        val remove = background { state.clear() }
        onDispose { remove() }
    }
    return state
}

/**
 * The 3×3 pattern pad (P5.1). Drawing with a finger adds dots, picking up any
 * dot passed straight over (see [PatternGrid.touch]).
 *
 * When the finger lifts on [PatternGrid.MIN_DOTS] or more dots, [onPattern]
 * receives the pattern in spec §3.2's encoding and **owns it**: it must close
 * the [SecretBytes]. The pattern stays drawn until the next touch or
 * [PatternPadState.clear]. Fewer dots call [onTooShort] and wipe at once.
 *
 * @param showTrail false draws only the plain dots while drawing, for
 *   people who do not want the pattern seen over their shoulder.
 */
@Composable
fun PatternPad(
    state: PatternPadState,
    onPattern: (SecretBytes) -> Unit,
    modifier: Modifier = Modifier,
    onTooShort: () -> Unit = {},
    /** A finger has come down: what was drawn before is gone. */
    onStart: () -> Unit = {},
    showTrail: Boolean = true,
    enabled: Boolean = true,
) {
    val currentOnPattern by rememberUpdatedState(onPattern)
    val currentOnTooShort by rememberUpdatedState(onTooShort)
    val currentOnStart by rememberUpdatedState(onStart)
    val dotColor = MaterialTheme.colorScheme.onSurfaceVariant
    val activeColor = MaterialTheme.colorScheme.primary
    val errorColor = MaterialTheme.colorScheme.error
    // Haptics fire from the gesture and store nothing (docs/DESIGN.md principle 4).
    val haptic = LocalHapticFeedback.current
    val shake = rememberShake()
    LaunchedEffect(state.showError) {
        if (state.showError) {
            haptic.performHapticFeedback(HapticFeedbackType.Reject)
            shake.shake()
        }
    }

    // P32.12: the square shrinks (never under PATTERN_LEAST) so a short phone shows it and the buttons under it.
    val fit = rememberPadFit(PATTERN_MOST, PATTERN_LEAST, rows = 1)
    val density = LocalDensity.current
    Canvas(
        modifier = Modifier.widthIn(max = fit.size).onSizeChanged { fit.measured = with(density) { it.width.toDp().value } }
            .then(modifier)
            .then(shake.modifier)
            .aspectRatio(1f)
            .semantics { contentDescription = "Pattern pad, three by three dots" }
            .pointerInput(state, enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    state.clear()
                    state.finger = down.position
                    currentOnStart()
                    val side = size.width.toFloat()
                    var last = down.position
                    fun pass(from: Offset, to: Offset) {
                        // Sample the stretch between two touch events, so a fast
                        // swipe still catches a dot it crossed between them.
                        val step = side / PatternGrid.SIZE * 0.1f
                        val dx = to.x - from.x
                        val dy = to.y - from.y
                        val n = ceil(sqrt(dx * dx + dy * dy) / step).toInt().coerceAtLeast(1)
                        for (i in 1..n) {
                            val t = i.toFloat() / n
                            val dot = PatternGrid.hit(from.x + dx * t, from.y + dy * t, side)
                            if (dot >= 0 && PatternGrid.touch(state.entry, dot)) {
                                state.revision++
                                if (showTrail) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            }
                        }
                    }
                    pass(down.position, down.position)
                    state.finger = down.position
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        pass(last, change.position)
                        last = change.position
                        state.finger = change.position
                        change.consume()
                    }
                    state.finger = null
                    if (state.entry.length >= PatternGrid.MIN_DOTS) {
                        state.revision++
                        currentOnPattern(state.entry.take())
                    } else {
                        state.clear()
                        currentOnTooShort()
                    }
                }
            },
    ) {
        state.revision // read, so every change redraws
        val cell = size.width / PatternGrid.SIZE
        fun centre(dot: Int) = Offset(
            (PatternGrid.column(dot) + 0.5f) * cell,
            (PatternGrid.row(dot) + 0.5f) * cell,
        )
        val trail = if (state.showError) errorColor else activeColor
        val entry = state.entry
        // A soft light under the finger, so the pad answers the touch even with the trail hidden.
        state.finger?.let { drawCircle(trail.copy(alpha = 0.10f), radius = cell * 0.36f, center = it) }
        if (showTrail && entry.length > 0) {
            val stroke = cell * 0.045f
            for (i in 1 until entry.length) {
                drawLine(trail.copy(alpha = 0.85f), centre(entry.dotAt(i - 1)), centre(entry.dotAt(i)), stroke, StrokeCap.Round)
            }
            state.finger?.let { drawLine(trail.copy(alpha = 0.5f), centre(entry.dotAt(entry.length - 1)), it, stroke, StrokeCap.Round) }
        }
        for (dot in 0 until PatternGrid.DOTS) {
            val on = showTrail && entry.containsDot(dot)
            if (on) {
                drawCircle(trail.copy(alpha = 0.16f), radius = cell * 0.24f, center = centre(dot))
                drawCircle(trail, radius = cell * 0.085f, center = centre(dot))
            } else {
                drawCircle(dotColor.copy(alpha = 0.55f), radius = cell * 0.055f, center = centre(dot))
            }
        }
    }
}

/**
 * The PIN pad (P5.1): the app's own keys, never the system keyboard, so no
 * keyboard app sees the digits (spec §14). Shows one dot per digit, never the
 * digits. OK is enabled from [PinRules.MIN_DIGITS] digits; no more than
 * [PinRules.MAX_DIGITS] can be typed.
 *
 * [onPin] receives the PIN in spec §3.2's encoding and **owns it**: it must
 * close the [SecretBytes]. The pad wipes its own copy at once.
 */
@Composable
fun PinPad(
    state: PinPadState,
    onPin: (SecretBytes) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** False while a wait's countdown ring stands where the dots are (P21.4). */
    showDots: Boolean = true,
    /** P24.9: setup's tighter pad, so the whole entry page fits a phone's screen without scrolling. */
    compact: Boolean = false,
    /** The ✓ turns on from this many digits (P26.8 review: setup's repeat waits for the first PIN's length). */
    okFrom: Int = PinRules.MIN_DIGITS,
) {
    val length = state.length
    val haptic = LocalHapticFeedback.current
    val shake = rememberShake()
    LaunchedEffect(state.showError) {
        if (state.showError) {
            haptic.performHapticFeedback(HapticFeedbackType.Reject)
            shake.shake()
        }
    }
    // P32.12: four rows of keys, each giving up a share of what the page is too tall by.
    val fit = rememberPadFit(KEY_MOST, KEY_LEAST, rows = 4)
    val keySize = fit.size
    Column(modifier = modifier.widthIn(max = 340.dp).onSizeChanged { fit.measured = keySize.value }, horizontalAlignment = Alignment.CenterHorizontally) {
        if (showDots) {
            PinDots(length, state.showError, shake.modifier)
            Spacer(Modifier.height(if (compact) 10.dp else 20.dp))
        }
        // The digits sit in the places of state.order (P15.5); Delete and OK keep their corners.
        val d = state.order.map { it.toString() }
        // One layout everywhere (P26.2, audit L4): Delete bottom-left, 0, then ✓ bottom-right.
        val last = listOf(DELETE, d[9], OK)
        val rows = listOf(d.subList(0, 3), d.subList(3, 6), d.subList(6, 9), last)
        for (row in rows) {
            Row(Modifier.fillMaxWidth().padding(vertical = if (compact) 3.dp else 7.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                for (key in row) {
                    if (key == BLANK) {
                        Spacer(Modifier.size(keySize))
                        continue
                    }
                    val keyEnabled = enabled && when (key) {
                        DELETE -> length > 0
                        OK -> length >= maxOf(okFrom, PinRules.MIN_DIGITS)
                        else -> length < PinRules.MAX_DIGITS
                    }
                    PinKey(label = key, enabled = keyEnabled, quiet = state.shuffled, size = keySize) {
                        haptic.performHapticFeedback(if (key == OK) HapticFeedbackType.Confirm else HapticFeedbackType.VirtualKey)
                        state.showError = false
                        when (key) {
                            DELETE -> state.entry.removeLast()
                            OK -> {
                                val pin = state.entry.take()
                                state.entry.clear()
                                state.revision++
                                onPin(pin)
                                return@PinKey
                            }
                            else -> state.entry.appendDigit(key[0] - '0')
                        }
                        state.revision++
                    }
                }
            }
        }
    }
}

private const val DELETE = "⌫"
private const val OK = "OK"
private const val BLANK = ""

/** P32.12: a PIN key on a tall phone, and the least it shrinks to on a short one (still well over a 48 dp target). */
internal val KEY_MOST = 76.dp
internal val KEY_LEAST = 56.dp

/** P32.12: the pattern pad's side, its 12 dp margin included, and the least it shrinks to. */
internal val PATTERN_MOST = 320.dp
internal val PATTERN_LEAST = 248.dp

/** P32.12: the size a pad's keys (or pattern square) are drawn at; [measured] is what the last layout gave, in dp. */
@Stable
private class PadFit(most: Dp) {
    var size by mutableStateOf(most)
    var measured by mutableFloatStateOf(0f)
}

/**
 * P32.12: fits a pad to its page ([LocalPageRoom]) so a short phone shows the whole pad, the bottom row and the
 * buttons under it, without a scroll. Decided once the page is laid out, and again only when the scrolling area's
 * height changes (the window, the text size): never because something on the page came or went, so a notice under
 * the pad scrolls the page rather than resizing the keys under a finger (P27.10 B2). Outside a [StepColumn] the pad
 * keeps [most].
 */
@Composable
private fun rememberPadFit(most: Dp, least: Dp, rows: Int): PadFit {
    val fit = remember { PadFit(most) }
    val room = LocalPageRoom.current ?: return fit
    val density = LocalDensity.current
    LaunchedEffect(room, density) {
        var fittedFor = -1
        snapshotFlow { Triple(room.viewport, room.content, fit.measured) }.collect { (viewport, content, measured) ->
            if (viewport <= 0 || content <= 0 || measured <= 0f || viewport == fittedFor) return@collect
            fittedFor = viewport
            with(density) {
                val px = fittedSize(viewport, content, measured.dp.toPx(), rows, least.toPx(), most.toPx())
                fit.size = floor(px).toDp()
            }
        }
    }
    return fit
}

/**
 * One dot per digit typed (the count is not secret: it is on screen). New dots spring in. Filled in the text colour,
 * rose after a wrong try (Unlock board, P21.4).
 */
@Composable
private fun PinDots(length: Int, error: Boolean, modifier: Modifier) {
    val filled = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    val empty = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
    // Placeholders up to the minimum, then one more dot per digit.
    val shown = maxOf(length, PinRules.MIN_DIGITS)
    Box(modifier.height(36.dp).semantics { contentDescription = "$length digits entered" }, contentAlignment = Alignment.Center) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(shown) { i ->
                val fill by animateFloatAsState(
                    if (i < length) 1f else 0f,
                    VaultMotion.bounce(),
                    label = "pin dot",
                )
                Canvas(Modifier.size(14.dp)) {
                    val r = size.minDimension / 2
                    drawCircle(empty.copy(alpha = (1f - fill).coerceIn(0f, 1f)), radius = r - 1.dp.toPx(), style = Stroke(1.5.dp.toPx()))
                    if (fill > 0f) drawCircle(filled, radius = r * fill.coerceIn(0f, 1.2f))
                }
            }
        }
    }
}

/**
 * A round key that squares off a little while pressed (the expressive shape
 * morph). Digits are set in the display face.
 */
@Composable
private fun PinKey(label: String, enabled: Boolean, quiet: Boolean, size: Dp = KEY_MOST, onClick: () -> Unit) {
    val isDelete = label == DELETE
    val isOk = label == OK
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val corner by animateFloatAsState(if (pressed) 28f else 50f, VaultMotion.snappy(), label = "key shape")
    val scheme = MaterialTheme.colorScheme
    val container = when {
        isOk && enabled -> scheme.primary
        isOk || isDelete -> Color.Transparent
        // P32.13: a key is an input, so the Raised colour (DESIGN.md, Colour). surfaceContainerHigh was all but the
        // page's own colour in the light theme (#F7EFEA on #FBF5F0), so the keys hardly showed.
        else -> scheme.surfaceContainerHighest
    }
    val content = when {
        !enabled -> scheme.onSurface.copy(alpha = 0.3f)
        isOk -> scheme.onPrimary
        else -> scheme.onSurface
    }
    // P32.12: the ✓ fills in over the theme's colour fade when the PIN is long enough: a change of state, not a
    // jump. Only the ✓ and ⌫ change colour, never a digit, so nothing about which digit was pressed shows (P15.5).
    val okContainer by animateColorAsState(container, VaultMotion.fadeIn(), label = "ok key")
    val okContent by animateColorAsState(content, VaultMotion.fadeIn(), label = "ok mark")
    // P32.12: the digit and the icons keep their share of a smaller key.
    val share = size / KEY_MOST
    val digitStyle = MaterialTheme.typography.headlineMedium.let { it.copy(fontSize = it.fontSize * share, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium) }
    // A shuffled digit key shows no press at all (no ripple, no change of shape), so a pressed place is not shown (P15.5).
    val keyModifier = Modifier.size(size).semantics { contentDescription = if (isDelete) "Delete" else if (isOk) "OK" else label }
    if (quiet && !isDelete && !isOk) {
        Box(
            keyModifier
                .clip(CircleShape)
                .background(container)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = content,
                style = digitStyle,
                modifier = Modifier.clearAndSetSemantics { },
            )
        }
        return
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(percent = corner.roundToInt().coerceIn(0, 50)),
        color = if (isOk || isDelete) okContainer else container,
        contentColor = if (isOk || isDelete) okContent else content,
        interactionSource = interaction,
        modifier = keyModifier,
    ) {
        Box(contentAlignment = Alignment.Center) {
            when {
                isDelete -> Icon(VaultIcons.Backspace, contentDescription = null, modifier = Modifier.size(26.dp * share))
                isOk -> Icon(VaultIcons.Check, contentDescription = null, modifier = Modifier.size(28.dp * share))
                else -> Text(
                    text = label,
                    style = digitStyle,
                    modifier = Modifier.clearAndSetSemantics { },
                )
            }
        }
    }
}
