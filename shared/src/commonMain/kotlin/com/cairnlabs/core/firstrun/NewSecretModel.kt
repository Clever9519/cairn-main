package com.cairnlabs.core.firstrun

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.ui.EntryHint
import com.cairnlabs.core.ui.SecretPurpose
import com.cairnlabs.core.ui.choosesKindHere
import com.cairnlabs.core.ui.choosingCircles
import com.cairnlabs.core.ui.freshEntryHint
import com.cairnlabs.core.ui.repeatAutoSubmits
import com.cairnlabs.core.ui.secretEyebrow
import com.cairnlabs.core.ui.setupEntryBody
import com.cairnlabs.core.ui.setupEntryTitle
import com.cairnlabs.core.unlock.ChoosesNewSecret
import com.cairnlabs.core.unlock.PinRules
import com.cairnlabs.core.unlock.UnlockKind

/**
 * P33.9: choosing a new PIN or pattern and entering it again, on the iPhone's SwiftUI page, for setup, restore and the
 * recovery-words reset. The same steps as Android's `EnterSecret` (`ui/SetupScreens.kt`), on the same
 * [ChoosesNewSecret] flows: the first entry, its warnings ("Use This Anyway"), the repeat, which goes on by itself
 * once it is as long as the first PIN, and "Start Over".
 *
 * [confirming] is read from the flow's own step each time (true on its CONFIRM step). The pads are made for the kind
 * on screen and made again when it changes, so a switch wipes what was typed. Main thread. [close] wipes both pads.
 */
class NewSecretModel(
    private val flow: ChoosesNewSecret,
    val purpose: SecretPurpose,
    private val confirming: () -> Boolean,
    private val shuffle: () -> Boolean = { false },
    /**
     * The page the pad belongs to, as Android keys its pads (`key(if (flow.warned) ENTER else flow.step)`): when it
     * changes, both pads are wiped and made again, so the first entry is never still drawn, or held, on the repeat.
     */
    private val page: () -> Any? = { confirming() },
    /** P33.13: false where the kind is fixed (a decoy or duress secret in the kind the unlock screen shows). */
    private val otherKindAllowed: () -> Boolean = { true },
    /** P33.13: the last one was refused (it opens a vault here): said by the dots until a key or the pad is touched. */
    private val refused: () -> Boolean = { false },
    /** P33.13: a line only the first page has (changing the PIN: the kind stays the same). */
    private val firstPageNote: () -> String? = { null },
    /** P33.13: what is said under the pad while a wait from counted tries runs; read again for the countdown. */
    private val waiting: () -> String? = { null },
) {
    private var padKind: UnlockKind? = null
    private var padPage: Any? = null
    private var pinPad: PinPadModel? = null
    private var patternPad: PatternPadModel? = null
    private var closed = false

    /** The last pattern had fewer than the fewest dots. Cleared by the next touch. */
    var tooShort by mutableStateOf(false)
        private set

    val isConfirming: Boolean get() = confirming()
    val pattern: Boolean get() = flow.choice.kind == UnlockKind.PATTERN

    /** The PIN pad while the kind is a PIN; null for a pattern. */
    val pin: PinPadModel? get() = pads().let { pinPad }

    /** The pattern pad while the kind is a pattern; null for a PIN. */
    val patternPadModel: PatternPadModel? get() = pads().let { patternPad }

    /** Setup's cat covers its eyes: digits typed, or a finger on the pattern. Nothing else (DESIGN principle 4). */
    val catCovers: Boolean get() = catCovers(pin, patternPadModel)

    /** The first entry was easy to guess: the page says why and offers "Use This Anyway" (patterns; a PIN says it as it is typed). */
    val warned: Boolean get() = flow.warned && pattern && !confirming()

    val eyebrow: String? get() = secretEyebrow(purpose, pattern)
    val title: String get() = setupEntryTitle(purpose, confirming(), pattern)
    val body: String get() = setupEntryBody(purpose, confirming(), pattern)

    /** P33.22: the circles a new PIN shows: six, then one more per digit, up to the longest. */
    val pinCircles: Int get() = choosingCircles(pin?.length ?: 0).first

    /** P33.22: a plus follows the circles while more digits fit. */
    val pinPlus: Boolean get() = choosingCircles(pin?.length ?: 0).second

    /** The line under the dots, or null. */
    val hint: EntryHint?
        get() {
            val c = confirming()
            val untouched = (pin?.length ?: 0) == 0 && patternPadModel?.touching != true
            if (refused() && !c && !warned && !tooShort && untouched) {
                return EntryHint(com.cairnlabs.core.protection.DecoySetupFlow.IN_USE, com.cairnlabs.core.ui.Tone.ERROR)
            }
            return freshEntryHint(
                mismatch = flow.choice.mismatch,
                tooShort = tooShort,
                confirming = c,
                pattern = pattern,
                drawn = if (warned) flow.choice.assessment else null,
                typed = if (!c) pin?.assessment() else null,
            )
        }

    /** "Use a Pattern Instead" / "Use a PIN Instead" is offered: not on the repeat, and not while VoiceOver is on (it cannot draw). */
    val offersOtherKind: Boolean get() = otherKindAllowed() && !confirming() && !flow.screenReaderOn

    /** Lines under the title on the first page: why the kind is fixed, or that it stays the same. Null: none. */
    val note: String?
        get() = when {
            confirming() -> null
            !otherKindAllowed() -> com.cairnlabs.core.ui.fixedKindReason(purpose, pattern)
            else -> firstPageNote()
        }

    /** The wait and the erase warning after counted tries, or null; time alone changes it, so read it on a timer. */
    fun waitingLine(): String? = if (confirming()) null else waiting()

    /** VoiceOver is on where the page offers the kinds: say why only a PIN is offered (Android's line). */
    val screenReaderNote: String?
        get() = if (flow.screenReaderOn && !confirming() && pattern && !otherKindAllowed()) {
            SCREEN_READER_NO_PATTERN
        } else if (flow.screenReaderOn && !confirming() && otherKindAllowed() && (purpose.choosesKindHere() || purpose == SecretPurpose.SETUP)) {
            SCREEN_READER_PIN_ONLY
        } else {
            null
        }

    /** The PIN repeat goes on by itself at the first PIN's length (P24.3); null otherwise. */
    val repeatContinuesAt: Int? get() = if (confirming() && !pattern) flow.repeatContinuesAt else null

    /** The OK key works from this many digits. */
    val okFrom: Int get() = repeatContinuesAt ?: PinRules.MIN_DIGITS

    val okEnabled: Boolean get() = (pin?.length ?: 0) >= okFrom

    /** Reads every field the SwiftUI page draws, for its `KotlinWatch`. */
    fun watched(): Any? {
        flow.choice.kind; flow.choice.mismatch; flow.choice.assessment; flow.warned; tooShort; confirming(); refused()
        pin?.watched()
        patternPadModel?.watched()
        return null
    }

    /** A key of the PIN pad, by place. The repeat is compared as soon as it is as long as the first. */
    fun press(place: Int) {
        val pad = pin ?: return
        pad.press(place)
        if (repeatAutoSubmits(pad.length, repeatContinuesAt)) ok()
    }

    fun delete() {
        pin?.delete()
    }

    /** The OK key (P26.2: it is the Continue). */
    fun ok() {
        val pad = pin ?: return
        val secret = pad.take(okFrom) ?: return
        if (confirming()) {
            flow.confirmed(secret)
            if (flow.choice.mismatch) pad.wrong()
        } else {
            flow.entered(secret)
            // The warning was under the dots while it was typed: OK means "use it" (P21.33).
            if (flow.choice.hasFirst && flow.choice.assessment?.warnings?.isNotEmpty() == true) flow.useAnyway()
        }
    }

    /** A finger came down on the pattern pad. */
    fun patternBegin() {
        val pad = patternPadModel ?: return
        tooShort = false
        if (!confirming() && flow.warned) flow.tryAnother()
        pad.begin()
    }

    fun patternTouch(dot: Int) {
        patternPadModel?.touch(dot)
    }

    /** The finger lifted. */
    fun patternEnd() {
        val pad = patternPadModel ?: return
        val drew = pad.length > 0
        val secret = pad.end()
        if (secret == null) {
            if (drew) tooShort = true
            return
        }
        if (confirming()) {
            flow.confirmed(secret)
            // Accepted: the pad does not keep the pattern through the pages after this one.
            if (flow.choice.mismatch) pad.wrong() else pad.clear()
        } else {
            flow.entered(secret)
        }
    }

    /** "Use This Anyway" under an easy pattern. */
    fun useAnyway() {
        if (flow.warned) flow.useAnyway()
    }

    /** "Start Over" on the repeat. */
    fun startOver() {
        clearPads()
        flow.startOver()
    }

    /** "Use a Pattern Instead" / "Use a PIN Instead". */
    fun switchKind() {
        if (!offersOtherKind) return
        tooShort = false
        // The warning page is still the entry page: drop the easy first entry before the kind changes (the flows
        // take a new kind only on the entry page).
        if (flow.warned) flow.tryAnother()
        flow.choose(if (pattern) UnlockKind.PIN else UnlockKind.PATTERN)
        pads()
    }

    /** The app went to the background: what was typed or drawn goes, and so does an easy first pattern held on screen. */
    fun background() {
        clearPads()
        tooShort = false
        if (!confirming() && flow.warned) flow.tryAnother()
    }

    fun close() {
        if (closed) return
        closed = true
        pinPad?.close()
        patternPad?.close()
        pinPad = null
        patternPad = null
    }

    private fun clearPads() {
        pinPad?.clear()
        patternPad?.clear()
    }

    /** A drawing cut short (a system alert, leaving the app): it is wiped and nothing is handed over. */
    fun patternCancel() {
        patternPad?.clear()
    }

    /** Makes the pad for the kind and page on screen, wiping the one before. */
    private fun pads() {
        if (closed) return
        val kind = flow.choice.kind
        val now = page()
        if (kind == padKind && now == padPage && (pinPad != null || patternPad != null)) return
        padKind = kind
        padPage = now
        pinPad?.close()
        patternPad?.close()
        pinPad = if (kind == UnlockKind.PIN) PinPadModel(shuffle) else null
        patternPad = if (kind == UnlockKind.PATTERN) PatternPadModel() else null
    }

    companion object {
        /** Android's line, said where the kind is chosen while a screen reader is on. */
        const val SCREEN_READER_NO_PATTERN = "A screen reader is on. The pattern pad cannot be used with a screen reader."
        const val SCREEN_READER_PIN_ONLY = "A screen reader is on. The pattern pad cannot be used with a screen reader, so choose a PIN."
    }
}
