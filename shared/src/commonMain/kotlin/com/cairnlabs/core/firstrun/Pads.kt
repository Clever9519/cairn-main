package com.cairnlabs.core.firstrun

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.protection.KeypadOrder
import com.cairnlabs.core.unlock.Assessment
import com.cairnlabs.core.unlock.PatternGrid
import com.cairnlabs.core.unlock.PinRules
import com.cairnlabs.core.unlock.SecretEntry

/*
 * P33.9: the PIN pad and the pattern pad for the iPhone's SwiftUI screens (Phase 33 plan §3.4). SwiftUI draws the keys
 * and dots and sends one key or one dot at a time; the digits and dots go straight into a [SecretEntry] here, in
 * Kotlin, so Swift only ever knows how many are in (and, for the pattern, which dots to draw the trail through, as
 * Android's pad draws it). The same rules as Android's `PinPadState` and `PatternPadState` in `ui/SecretPads.kt`.
 *
 * Their fields are snapshot state, so a Swift `KotlinWatch` that reads [PinPadModel.length] or [PatternPadModel.length]
 * redraws at each key. Main thread only. [close] wipes the entry; a closed pad takes nothing.
 */

/** One PIN pad. [shuffle] is read each time the keys are drawn in new places ("Shuffle the PIN keypad", P15.5). */
class PinPadModel(private val shuffle: () -> Boolean = { false }) {
    private val entry = SecretEntry.pin()
    private var revision by mutableIntStateOf(0)
    private var closed = false

    /** The digit in each of the ten places, top left to bottom (the last is the place beside Delete). */
    var order: List<Int> by mutableStateOf(KeypadOrder.USUAL)
        private set

    /** True when the digits are in new places: a press then shows no change at all (plan §4.5 asks it always). */
    var shuffled: Boolean by mutableStateOf(false)
        private set

    /** The dots in the error colour, after a wrong or mismatched PIN; cleared by the next key. */
    var showError: Boolean by mutableStateOf(false)
        private set

    init {
        draw()
    }

    /** Digits in so far. Not secret: the pad shows it as dots. */
    val length: Int get() = revision.let { if (closed) 0 else entry.length }

    /** The key at [place] (0 to 9, as [order]) was pressed. False when the pad is full or closed. */
    fun press(place: Int): Boolean {
        if (closed || place !in 0..9) return false
        showError = false
        val added = entry.appendDigit(order[place])
        revision++
        return added
    }

    /** Delete: the last digit goes. */
    fun delete() {
        if (closed) return
        showError = false
        entry.removeLast()
        revision++
    }

    /**
     * The digits, for the receiver to own and close, and the pad emptied, as Android's OK key does. Null under
     * [least] digits (by default the shortest PIN there is).
     */
    fun take(least: Int = PinRules.MIN_DIGITS): SecretBytes? {
        if (closed || entry.length < least || entry.length == 0) return null
        val pin = entry.take()
        entry.clear()
        revision++
        return pin
    }

    /** What the digits so far are worth, for a **new** PIN's hint: lengths and warnings only, never the digits. */
    fun assessment(): Assessment? = revision.let { if (closed || entry.length == 0) null else PinRules.assess(entry) }

    /** A wrong or mismatched PIN: the dots turn rose and the digits move, if shuffling is on. */
    fun wrong() {
        if (closed) return
        entry.clear()
        draw()
        showError = true
        revision++
    }

    /** Empties the pad (leaving the app, a new step). */
    fun clear() {
        if (closed) return
        entry.clear()
        showError = false
        draw()
        revision++
    }

    fun close() {
        if (closed) return
        closed = true
        entry.close()
        revision++
    }

    /** Reads every field Swift draws, so a `KotlinWatch` on it redraws at each change. Nothing secret is returned. */
    fun watched(): Any? {
        length; order; shuffled; showError
        return null
    }

    private fun draw() {
        shuffled = runCatching { shuffle() }.getOrDefault(false)
        order = if (shuffled) KeypadOrder.shuffled() else KeypadOrder.USUAL
    }
}

/**
 * One 3×3 pattern pad. Swift finds the dot under the finger ([PatternGrid.hit] has the same geometry) and calls
 * [touch]; a dot passed straight over is picked up as on Android ([PatternGrid.touch]).
 */
class PatternPadModel {
    private val entry = SecretEntry.pattern()
    private var revision by mutableIntStateOf(0)
    private var closed = false

    /** A finger is on the pad: the unlock cat covers its eyes from this alone (DESIGN principle 4). */
    var touching: Boolean by mutableStateOf(false)
        private set

    /** The trail in the error colour, after a wrong pattern or a mismatch; cleared by the next touch. */
    var showError: Boolean by mutableStateOf(false)
        private set

    /** Dots in so far. */
    val length: Int get() = revision.let { if (closed) 0 else entry.length }

    /** The dot at [position] in the order touched, to draw the trail through. */
    fun dotAt(position: Int): Int = revision.let { entry.dotAt(position) }

    /** Reads every field Swift draws (the trail's dots too, through the revision). */
    fun watched(): Any? {
        length; touching; showError
        return null
    }

    /** A finger came down: the last pattern leaves the pad. */
    fun begin() {
        if (closed) return
        entry.clear()
        showError = false
        touching = true
        revision++
    }

    /** The finger is over [dot] (0 to 8). True when anything was added. */
    fun touch(dot: Int): Boolean {
        if (closed || !touching || dot !in 0 until PatternGrid.DOTS) return false
        val added = PatternGrid.touch(entry, dot)
        if (added) revision++
        return added
    }

    /**
     * The finger lifted. At [PatternGrid.MIN_DOTS] or more the pattern is handed over for the receiver to own and
     * close, and stays drawn until the next touch; fewer dots wipe it and give null ("too short").
     */
    fun end(): SecretBytes? {
        if (closed || !touching) return null
        touching = false
        revision++
        if (entry.length < PatternGrid.MIN_DOTS) {
            entry.clear()
            revision++
            return null
        }
        return entry.take()
    }

    /** A wrong pattern or a mismatch: the trail stays, in rose, until the next touch. */
    fun wrong() {
        if (closed) return
        showError = true
    }

    fun clear() {
        if (closed) return
        entry.clear()
        touching = false
        showError = false
        revision++
    }

    fun close() {
        if (closed) return
        closed = true
        entry.close()
        touching = false
        revision++
    }
}

/** The cat covers its eyes while anything is typed or a finger is on the pattern (DESIGN principle 4). */
fun catCovers(pin: PinPadModel?, pattern: PatternPadModel?): Boolean =
    (pin?.length ?: 0) > 0 || pattern?.touching == true
