package com.cairnlabs.core.ui.ember

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import com.cairnlabs.core.BackEdge
import com.cairnlabs.core.BackPreview
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.EmptyCoroutineContext

/*
 * P36.4: what decides how a page moves and what may stay on screen while it does (docs/DESIGN.md principle 3, as Owner
 * approved it on 2026-12-23, A1). The page that is left ends at once, as ever. Only a picture of how it last looked may
 * move away, for at most [PICTURE_MAX_MS], and only while the vault is unlocked.
 *
 * Everything here is plain code with no drawing, so it is tested with a clock turned by hand (EmberPicturesTest). The
 * drawing is in EmberStage.kt. A picture is a recorded drawing (a graphics layer), never a bitmap and never a file.
 */

/** The longest a picture of a page that was left may stay (A1). */
internal const val PICTURE_MAX_MS = 500L

/** How one page takes another's place. */
internal enum class EmberMove {
    NONE,

    /** Deeper, or a later tab: the new page comes in from the right and pushes the old one out to the left. */
    PUSH,

    /** Back, or an earlier tab: the other way round. */
    BACK,

    /** The new page grows out of what was tapped, over the old one, which dims. */
    GROW,

    /** The old page goes back into it. */
    SHRINK,
}

/** The places that hold one page at a time. */
internal enum class EmberPlace {
    PAGE, TABS, TAB_BUTTONS, ALBUM, FOLDER, GROUP, EDITOR, READER, RECORDER, CAMERA,

    /** A page of the left menu's rows, over the menu and the tabs (Owner 2026-12-27). */
    OVER_MENU,

    /** A tab's search page, out of the bar's Search button. */
    SEARCH,
}

/** Places inside a tab, whose pictures hold the tab's own picture. */
private val INSIDE_A_TAB = setOf(EmberPlace.ALBUM, EmberPlace.FOLDER, EmberPlace.GROUP)

/** Places around a whole tab: what they leave holds the tab's picture and its floating buttons'. */
private val AROUND_A_TAB = setOf(EmberPlace.OVER_MENU, EmberPlace.SEARCH)

/** Layers over the tabs, which are really there underneath and move with them. */
private val OVER_THE_TABS = setOf(EmberPlace.EDITOR, EmberPlace.READER, EmberPlace.RECORDER)

/** The side the new page comes from: 1 its end (the right, where text runs left to right), -1 its start. */
private fun side(move: EmberMove, rtl: Boolean): Float {
    val way = when (move) {
        EmberMove.PUSH -> 1f
        EmberMove.BACK -> -1f
        else -> 0f
    }
    return if (rtl) -way else way
}

/** Where the new page is at [p], in page widths from its place. */
internal fun emberShiftIn(move: EmberMove, p: Float, rtl: Boolean): Float = side(move, rtl) * (1f - p)

/** Where the old page is at [p]: always exactly one page width from the new one, so no empty strip shows between them. */
internal fun emberShiftOut(move: EmberMove, p: Float, rtl: Boolean): Float = -side(move, rtl) * p

/** Where a page that was pushed in is while a finger pulls it back by [pull]. */
internal fun emberShiftPulled(pull: Float, rtl: Boolean): Float = if (rtl) -pull else pull

/** A tab further along the bar comes from the right, an earlier one from the left (A3). */
internal fun <T : Enum<T>> emberTabMove(from: T?, to: T): EmberMove = when {
    from == null || from == to -> EmberMove.NONE
    to.ordinal > from.ordinal -> EmberMove.PUSH
    else -> EmberMove.BACK
}

/** For a place whose pages are "the list" (an empty key) and one page opened from it: [open] going in, [close] coming back. */
internal fun emberChildMove(from: String?, to: String, open: EmberMove, close: EmberMove): EmberMove = when {
    from == null || from == to -> EmberMove.NONE
    to.isEmpty() -> close
    else -> open
}

/** What actually happens: with nothing on screen to grow out of or go back into, the page is pushed instead. */
internal fun emberResolve(asked: EmberMove, spotOnScreen: Boolean): EmberMove = when {
    spotOnScreen -> asked
    asked == EmberMove.GROW -> EmberMove.PUSH
    asked == EmberMove.SHRINK -> EmberMove.BACK
    else -> asked
}

/** The colour of what was tapped, over the growing page: gone in the first 30 % of the way. */
internal fun emberSkinOpening(p: Float): Float = (1f - p / 0.3f).coerceIn(0f, 1f)

/** And back over it as it closes, over the last 60 %. */
internal fun emberSkinClosing(p: Float): Float = ((p - 0.4f) / 0.6f).coerceIn(0f, 1f)

/** How far a grown page is let go back towards its button by a whole swipe. */
internal const val GROWN_PULL = 0.5f

/** A movement's own time while the phone's "Remove animations" is on: only the short fade runs then. */
private object OwnTime : MotionDurationScale {
    override val scaleFactor: Float get() = 1f
}

/**
 * Runs one movement from [from] to 1. It always ends at 1: when it is done, when it is cancelled, and after
 * [maxMs] even if no frame ever comes (the app in the background). [calm]: the short fade, which also runs
 * with the phone's "Remove animations" on.
 */
internal suspend fun emberRun(from: Float, spec: AnimationSpec<Float>, calm: Boolean, maxMs: Long = PICTURE_MAX_MS, onValue: (Float) -> Unit) {
    try {
        withTimeoutOrNull(maxMs) {
            withContext(if (calm) OwnTime else EmptyCoroutineContext) {
                animate(from, 1f, animationSpec = spec) { value, _ -> onValue(value) }
            }
        }
    } finally {
        onValue(1f)
    }
}

/**
 * Every picture of the open vault, so that one call takes them all. The app's lock listener calls [locked], which runs
 * inside the lock itself, before anything is drawn again. Main thread.
 */
@Stable
internal class EmberPictures {
    private val places = HashMap<EmberPlace, EmberMovement<*>>()
    private var unlocked by mutableStateOf(false)
    private var holds by mutableIntStateOf(0)

    /** A picture may be made: the vault is open and neither the camera nor the scanner is on screen. */
    val allowed: Boolean get() = unlocked && holds == 0

    /** The layer over the tabs that moved last: the tabs under it move with it. */
    var over: EmberMovement<*>? by mutableStateOf(null)
        private set

    fun opened() {
        unlocked = true
    }

    /** A lock, for any reason: every picture and every reference to one goes now, and none is made until the next unlock. */
    fun locked() {
        unlocked = false
        for (movement in places.values.toList()) movement.locked()
        over = null
    }

    /**
     * The camera or the scanner is on screen: nothing is pictured until the function returned is called, and what
     * there was goes. (The page under them would have them in its picture.)
     */
    fun hold(): () -> Unit {
        holds++
        for (movement in places.values.toList()) movement.forget()
        var held = true
        return {
            if (held) holds--
            held = false
        }
    }

    internal fun add(place: EmberPlace, movement: EmberMovement<*>) {
        places[place] = movement
    }

    internal fun remove(place: EmberPlace, movement: EmberMovement<*>) {
        if (places[place] === movement) places.remove(place)
        if (over === movement) over = null
    }

    internal fun moved(movement: EmberMovement<*>) {
        if (movement.place in OVER_THE_TABS) over = movement
        // The page that is left shows the tab's picture inside its own: the new page must not be drawn into that one.
        if (movement.place in INSIDE_A_TAB || movement.place in AROUND_A_TAB) places[EmberPlace.TABS]?.renew()
        if (movement.place in AROUND_A_TAB) places[EmberPlace.TAB_BUTTONS]?.renew()
    }

    /** The Back gesture on [place], while [leaves] says that Back would leave it. */
    fun preview(place: EmberPlace, leaves: () -> Boolean = { true }): BackPreview = object : BackPreview {
        override fun started(edge: BackEdge) {
            if (leaves()) places[place]?.started(edge)
        }

        override fun progress(fraction: Float) {
            places[place]?.progress(fraction)
        }

        override fun cancelled() {
            places[place]?.cancelled()
        }

        override fun committed() {
            places[place]?.committed()
        }
    }
}

/**
 * One place's movement: the picture being kept of the page now shown ([layer]), and the one that may be moving away
 * ([left]). [L] is a graphics layer; tests use a stand-in. [make] and [free] create and release one.
 */
@Stable
internal class EmberMovement<L : Any>(
    val place: EmberPlace,
    private val pictures: EmberPictures,
    private val scope: CoroutineScope,
    private val make: () -> L?,
    private val free: (L) -> Unit,
) : BackPreview {
    private var live: L? = null

    /** The picture of the page that was left. */
    var left: L? by mutableStateOf(null)
        private set
    var move by mutableStateOf(EmberMove.NONE)
        private set
    var progress by mutableFloatStateOf(1f)
        private set

    /** How far a finger has pulled the page back, 0 to 1. */
    var pull by mutableFloatStateOf(0f)
        private set

    /** The page shown grew out of a spot, so it is pulled back towards it; else it was pushed. */
    var grown = false
        private set

    /** The key and the place on screen of what the page grew out of. */
    var spot: String? = null
        private set
    var source: Rect? = null
        private set

    /** Less movement: a short fade, and no page that follows the finger. */
    var calm = false

    private var step = 0
    private var fresh by mutableIntStateOf(0)
    private var pulling = false
    private var settling: Job? = null

    /**
     * The layer to record the shown page into, or null when it must not be pictured: [pictured] is false for a page
     * with a secret on it, and [EmberPictures.allowed] for a locked vault, the camera and the scanner.
     */
    fun layer(pictured: Boolean = true): L? {
        fresh // Read while drawing, so that [renew] has the page drawn into a new one.
        if (!pictures.allowed || !pictured) {
            live?.let(free)
            live = null
            return null
        }
        return live ?: make()?.also { live = it }
    }

    /**
     * The shown page has just been replaced. [asked] is how; [key] is the origin it grows out of or goes back into and
     * [rect] where that is now. A page let go of under a finger carries on from where it was.
     */
    fun begin(asked: EmberMove, key: String? = null, rect: Rect? = null) {
        // A page that was pushed in goes back the same way.
        val to = emberResolve(asked, spotOnScreen = if (asked == EmberMove.GROW) rect != null else grown)
        val pulledTo = when (to) {
            EmberMove.BACK -> pull
            EmberMove.SHRINK -> pull * GROWN_PULL
            else -> 0f
        }
        stop()
        step++
        left?.let(free)
        left = null
        if (to != EmberMove.NONE && pictures.allowed) left = live else live?.let(free)
        live = null
        grown = to == EmberMove.GROW
        if (to == EmberMove.GROW) source = rect else if (to != EmberMove.SHRINK) source = null
        spot = key
        progress = if (to == EmberMove.NONE) 1f else pulledTo.coerceIn(0f, 1f)
        move = to
        if (to != EmberMove.NONE) pictures.moved(this)
    }

    /** [begin] for a place whose old page is not really there any more: with no picture of it the new one just stands. */
    fun turn(asked: EmberMove, key: String? = null, rect: Rect? = null) {
        begin(asked, key, rect)
        if (left == null) land()
    }

    /**
     * Moves the pages, then lets the picture go. [spotOnScreen]: asked a frame later, once the page underneath is laid
     * out; with nothing there to go back into, the page is pushed out instead.
     */
    suspend fun run(spec: (EmberMove) -> AnimationSpec<Float>, spotOnScreen: () -> Boolean = { true }) {
        if (move == EmberMove.NONE) return
        val mine = step
        try {
            withTimeoutOrNull(PICTURE_MAX_MS) {
                if (!calm) {
                    // P36.16: the new page is built and drawn first, so the movement's time is not spent on that.
                    withFrameNanos { }
                    if (move == EmberMove.SHRINK && step == mine) move = emberResolve(move, spotOnScreen())
                }
                if (step == mine) emberRun(progress, spec(move), calm) { if (step == mine) progress = it }
            }
        } finally {
            if (step == mine) land()
        }
    }

    /** The shown page is drawn into a new picture from here on. */
    fun renew() {
        live?.let(free)
        live = null
        fresh++
    }

    /** The movement is over: the picture of the page that was left goes. */
    fun land() {
        left?.let(free)
        left = null
        move = EmberMove.NONE
        progress = 1f
    }

    /** Both pictures go now, and whatever was moving is over. */
    fun forget() {
        stop()
        step++
        land()
        live?.let(free)
        live = null
    }

    /** [forget], and what the page came out of too. */
    fun locked() {
        forget()
        spot = null
        source = null
        grown = false
    }

    private fun stop() {
        settling?.cancel()
        settling = null
        pulling = false
        pull = 0f
    }

    // ---- The Back gesture (Android 14 and later) ----

    override fun started(edge: BackEdge) {
        if (calm || move != EmberMove.NONE) return
        stop()
        pulling = true
        pictures.moved(this)
    }

    override fun progress(fraction: Float) {
        if (pulling) pull = fraction.coerceIn(0f, 1f)
    }

    /** The finger went back: so does the page. */
    override fun cancelled() {
        if (!pulling) return
        pulling = false
        settle(waitMs = 0)
    }

    /**
     * The finger let go to leave. The page itself goes in the Back handler, and [begin] carries on from here; if it
     * does not go (it is busy, or saving takes long), it comes back to its place.
     */
    override fun committed() {
        if (!pulling) return
        pulling = false
        settle(waitMs = PICTURE_MAX_MS)
    }

    private fun settle(waitMs: Long) {
        val from = pull
        if (from <= 0f) return
        val mine = step
        settling = scope.launch {
            if (waitMs > 0) delay(waitMs)
            emberRun(0f, EmberMotion.page(EmberMotion.PopMs), calm = false) { if (step == mine && !pulling) pull = from * (1f - it) }
        }
    }
}

/** Where the tabs are while a layer over them is pushed in, pushed out or pulled back, in page widths. */
internal fun emberUnderShift(over: EmberMovement<*>?, rtl: Boolean): Float = when {
    over == null || over.calm -> 0f
    over.move == EmberMove.PUSH -> emberShiftOut(EmberMove.PUSH, over.progress, rtl)
    over.move == EmberMove.BACK -> emberShiftIn(EmberMove.BACK, over.progress, rtl)
    over.move == EmberMove.NONE && over.pull > 0f && !over.grown -> emberShiftIn(EmberMove.BACK, over.pull, rtl)
    else -> 0f
}
