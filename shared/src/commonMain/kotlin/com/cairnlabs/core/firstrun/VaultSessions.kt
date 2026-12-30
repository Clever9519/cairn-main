package com.cairnlabs.core.firstrun

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.protection.DecoyError
import com.cairnlabs.core.protection.DecoyFindFlow
import com.cairnlabs.core.protection.DecoySetupFlow
import com.cairnlabs.core.protection.DecoyStep
import com.cairnlabs.core.protection.DuressError
import com.cairnlabs.core.protection.DuressSetupFlow
import com.cairnlabs.core.protection.DuressStep
import com.cairnlabs.core.protection.FindStep
import com.cairnlabs.core.recovery.RecoveryWordsFlow
import com.cairnlabs.core.recovery.WordsStep
import com.cairnlabs.core.ui.BackgroundSignal
import com.cairnlabs.core.ui.SecretPurpose
import com.cairnlabs.core.ui.lockedText
import com.cairnlabs.core.ui.wipeWarning
import com.cairnlabs.core.ui.wrongText
import com.cairnlabs.core.unlock.ChangeError
import com.cairnlabs.core.unlock.ChangeSecretFlow
import com.cairnlabs.core.unlock.ChangeStep
import com.cairnlabs.core.unlock.CurrentSecretAsk
import com.cairnlabs.core.unlock.UnlockKind

/*
 * P33.13: the Vault tab's secret pages on iPhone (change the PIN, the 12 words, set up or find a decoy, set up a duress
 * PIN), each one session over the shared flow Android's page uses. A session is closed when its page goes **and at any
 * lock**, whichever comes first; closing wipes the pads and disposes the flow, which wipes what it holds. Every button
 * works only on the step that offers it: the flows `check` their step, and a refusal would end the app on iPhone.
 *
 * `leave()` is Back: true when the page may go; false when it was a step back, or work is running that cannot be left.
 * Main thread.
 */

/** Where these pages hang on the host: told when the app leaves and when the vault locks. Each returns its removal. */
class PageHooks(val background: BackgroundSignal, val onLock: (() -> Unit) -> (() -> Unit))

/** One line over a pad, and whether it is said in rose. */
class AskLine(val text: String, val alarm: Boolean)

/** One page's lifetime: [FlowSession], closed by the lock too. */
internal class PageSession(hooks: PageHooks, start: () -> Unit, onBackground: () -> Unit, dispose: () -> Unit) {
    private val session = FlowSession(hooks.background, start, onBackground, dispose)
    // Only closed there: taking a listener away while the lock calls them all is not ours to rely on.
    private val removeLock = hooks.onLock { session.close() }

    val isClosed: Boolean get() = session.isClosed

    fun close() {
        removeLock()
        session.close()
    }
}

/**
 * The pad for a secret that exists: the current PIN or pattern (counted as on the unlock screen), or a lost decoy's.
 * As Android's `Current` and `FindEntry`.
 */
class AskSecretModel(
    private val kind: () -> UnlockKind,
    private val isChecking: () -> Boolean,
    private val waitMs: () -> Long,
    private val isWrong: () -> Boolean,
    private val failed: () -> Long,
    private val say: (waitMs: Long) -> AskLine,
    private val heading: () -> String,
    private val submit: (SecretBytes) -> Unit,
    private val switchPad: () -> Unit,
    private val shuffle: () -> Boolean = { false },
) {
    private var padKind: UnlockKind? = null
    private var pinPad: PinPadModel? = null
    private var patternPad: PatternPadModel? = null
    private var closed = false

    val pattern: Boolean get() = kind() == UnlockKind.PATTERN
    val title: String get() = heading()
    val checking: Boolean get() = isChecking()

    /** The last try was wrong: Swift calls [wrongSeen] when this, or [failures], changes. */
    val wrong: Boolean get() = isWrong()
    val failures: Long get() = failed()

    val pin: PinPadModel? get() = pads().let { pinPad }
    val patternPadModel: PatternPadModel? get() = pads().let { patternPad }

    /** The line over the pad; a wait counts down in it, so read it on a timer. */
    fun line(): AskLine = say(waitMs())

    fun padEnabled(): Boolean = !closed && !isChecking() && waitMs() <= 0

    fun watched(): Any? {
        kind(); isChecking(); isWrong(); failed(); waitMs()
        pin?.watched()
        patternPadModel?.watched()
        return null
    }

    fun press(place: Int) {
        if (padEnabled()) pin?.press(place)
    }

    fun delete() {
        pin?.delete()
    }

    fun ok() {
        if (!padEnabled()) return
        val secret = pin?.take() ?: return
        submit(secret)
    }

    fun patternBegin() {
        if (padEnabled()) patternPadModel?.begin()
    }

    fun patternTouch(dot: Int) {
        patternPadModel?.touch(dot)
    }

    fun patternEnd() {
        val secret = patternPadModel?.end() ?: return
        if (padEnabled()) submit(secret) else secret.close()
    }

    /** A drawing cut short: wiped, and no try is made. */
    fun patternCancel() {
        patternPad?.clear()
    }

    fun wrongSeen() {
        pinPad?.wrong()
        patternPad?.wrong()
    }

    /** "Use a Pattern Instead" / "Use a PIN Instead". */
    fun switchKind() {
        if (closed || isChecking()) return
        switchPad()
        pads()
    }

    /** The app left, or the page went on: what was typed goes. */
    fun clear() {
        pinPad?.clear()
        patternPad?.clear()
    }

    fun close() {
        if (closed) return
        closed = true
        pinPad?.close()
        patternPad?.close()
        pinPad = null
        patternPad = null
    }

    private fun pads() {
        if (closed) return
        val now = kind()
        if (now == padKind) return
        padKind = now
        pinPad?.close()
        patternPad?.close()
        pinPad = if (now == UnlockKind.PIN) PinPadModel(shuffle) else null
        patternPad = if (now == UnlockKind.PATTERN) PatternPadModel() else null
    }

    companion object {
        /** The current PIN or pattern of the open vault, in Android's words. */
        fun current(ask: CurrentSecretAsk, shuffle: () -> Boolean): AskSecretModel {
            fun what() = if (ask.currentPad == UnlockKind.PATTERN) "pattern" else "PIN"
            return AskSecretModel(
                kind = { ask.currentPad },
                isChecking = { ask.checking },
                waitMs = ask::remainingMs,
                isWrong = { ask.wrong },
                failed = { ask.failedAttempts },
                say = { wait ->
                    when {
                        wait > 0 -> AskLine(lockedText(wait, ask.failedAttempts, wipeArmed = false), alarm = true)
                        ask.checking -> AskLine("Checking…", alarm = false)
                        ask.tryAgain -> AskLine(BUSY, alarm = true)
                        ask.wrong -> AskLine(wrongText(what(), ask.failedAttempts), alarm = true)
                        else -> AskLine("Wrong attempts here count the same as on the unlock screen.", alarm = false)
                    }
                },
                heading = { "Enter your current ${what()}" },
                submit = ask::submitCurrent,
                switchPad = ask::switchCurrentPad,
                shuffle = shuffle,
            )
        }

        private const val BUSY = "The phone's secure hardware is busy. Try again."
    }
}

/** Changing the PIN or pattern (P5.4): the current one, the new one, its repeat, then re-sealed. */
class ChangeSecretSession(val flow: ChangeSecretFlow, hooks: PageHooks, shuffle: () -> Boolean) {
    val current = AskSecretModel.current(flow, shuffle)
    val secret = NewSecretModel(
        flow, SecretPurpose.CHANGE, confirming = { flow.step == ChangeStep.CONFIRM }, shuffle = shuffle,
        page = { if (flow.warned) ChangeStep.ENTER else flow.step },
        refused = { flow.inUse },
        firstPageNote = { flow.keptKindNotice },
        waiting = { waitLine(flow.remainingMs(), flow.failedAttempts, wipeArmed = false, inUse = flow.inUse) },
    )
    private val session = PageSession(
        hooks,
        start = flow::start,
        onBackground = {
            current.clear()
            secret.background()
        },
        dispose = {
            current.close()
            secret.close()
            flow.dispose()
        },
    )

    val asksCurrent: Boolean get() = flow.step == ChangeStep.CURRENT || flow.step == ChangeStep.CHECKING
    val choosing: Boolean
        get() = flow.step in setOf(ChangeStep.CHOOSE_KIND, ChangeStep.ENTER, ChangeStep.WARNINGS, ChangeStep.CONFIRM)
    val saving: Boolean get() = flow.step == ChangeStep.SAVING
    val done: Boolean get() = flow.step == ChangeStep.DONE

    /** "pattern" or "PIN": what was set. */
    val what: String get() = if (flow.choice.kind == UnlockKind.PATTERN) "pattern" else "PIN"

    val canRetry: Boolean get() = flow.step == ChangeStep.FAILED && flow.error != ChangeError.LOCKED
    val failureText: String
        get() = when (flow.error) {
            ChangeError.KEYSTORE_BUSY -> HARDWARE_BUSY
            ChangeError.LOCKED -> "The vault locked before the change was saved. Your old one still works."
            else -> "Something went wrong. Your old one still works, and trying again is safe."
        }

    fun retry() {
        if (!session.isClosed && canRetry) flow.retry()
    }

    fun leave(): Boolean = when {
        session.isClosed -> true
        flow.warned -> {
            flow.tryAnother()
            false
        }
        else -> flow.step != ChangeStep.CHECKING && flow.step != ChangeStep.SAVING
    }

    fun watched(): Any? {
        flow.step; flow.error; flow.inUse
        if (asksCurrent) current.watched()
        if (choosing) secret.watched()
        return null
    }

    fun close() = session.close()
}

/**
 * The words page's buttons and questions, the same for a decoy's words and this vault's own. A word is read one at a
 * time, where it is drawn, and only after Show (iPhone rule 2).
 */
interface ShowsWords {
    val wordsShown: Boolean
    val savingFile: Boolean
    val saveFailed: Boolean

    /** The recovery word in place [i] (from 0), or null while they are hidden or gone. */
    fun wordAt(i: Int): String?
    fun showWords()
    fun wroteDown()

    /** Opens the folder picker; the page asks first (whoever has the file can open the vault). */
    fun saveAsFile()
}

/** Settings > Recovery words (P19.4): the current PIN first, then the words. */
class RecoveryWordsSession(val flow: RecoveryWordsFlow, hooks: PageHooks, shuffle: () -> Boolean) : ShowsWords {
    val current = AskSecretModel.current(flow, shuffle)
    private val session = PageSession(
        hooks,
        start = flow::start,
        onBackground = current::clear,
        dispose = {
            current.close()
            flow.dispose()
        },
    )

    val asksCurrent: Boolean get() = flow.step == WordsStep.CURRENT || flow.step == WordsStep.CHECKING
    val showsWords: Boolean get() = (flow.step == WordsStep.SHOW || flow.step == WordsStep.SAVING_FILE) && flow.words != null
    val notKept: Boolean get() = flow.step == WordsStep.NOT_KEPT
    val removed: Boolean get() = flow.step == WordsStep.REMOVED

    /** The words are marked saved. */
    val done: Boolean get() = flow.step == WordsStep.DONE
    val secretName: String get() = flow.secretName

    override val wordsShown: Boolean get() = flow.wordsShown
    override val savingFile: Boolean get() = flow.step == WordsStep.SAVING_FILE
    override val saveFailed: Boolean get() = flow.saveFailed

    override fun wordAt(i: Int): String? = if (flow.wordsShown) flow.words?.getOrNull(i) else null

    override fun showWords() {
        if (flow.step == WordsStep.SHOW) flow.showWords()
    }

    override fun wroteDown() {
        if (flow.step == WordsStep.SHOW && flow.wordsShown) flow.wroteDown()
    }

    override fun saveAsFile() {
        if (flow.step == WordsStep.SHOW) flow.saveAsFile()
    }

    /** "Don't keep them on this phone": after both questions, and only once they were shown. */
    fun dontKeep() {
        if (flow.step == WordsStep.SHOW && flow.wordsShown) flow.dontKeep()
    }

    fun leave(): Boolean = session.isClosed || (flow.step != WordsStep.CHECKING && flow.step != WordsStep.SAVING_FILE)

    fun watched(): Any? {
        flow.step; flow.words; flow.wordsShown; flow.saveFailed
        if (asksCurrent) current.watched()
        return null
    }

    fun close() = session.close()
}

/** Setting up a decoy (P15.1): what it is, its PIN or pattern, its own 12 words, made. */
class DecoySetupSession(
    val flow: DecoySetupFlow,
    hooks: PageHooks,
    shuffle: () -> Boolean,
    /** Asks whether Face ID opens the vault that is open now ([com.cairnlabs.core.AppHost.fingerprintOpens]), once the decoy is ready. */
    private val faceIdNote: (onNote: (String?) -> Unit) -> Unit = { it(null) },
) : ShowsWords {
    val secret = NewSecretModel(
        flow, SecretPurpose.DECOY, confirming = { flow.step == DecoyStep.CONFIRM }, shuffle = shuffle,
        page = { if (flow.warned) DecoyStep.ENTER else flow.step },
        otherKindAllowed = { flow.fixedKind == null },
        refused = { flow.inUse },
        waiting = { waitLine(flow.status.remainingMs(), flow.status.failedAttempts, wipeArmed = false, inUse = flow.inUse) },
    )
    private val session = PageSession(
        hooks,
        start = flow::start,
        onBackground = secret::background,
        dispose = {
            secret.close()
            flow.dispose()
        },
    )
    private var asked = false

    /** On the last page: "Face ID opens this vault, not the decoy", when it does. */
    var note by mutableStateOf<String?>(null)
        private set

    val explains: Boolean get() = flow.step == DecoyStep.EXPLAIN

    /** Only while the unlock screen has no kind of its own yet. */
    val choosesKind: Boolean get() = flow.step == DecoyStep.CHOOSE
    val choosing: Boolean get() = flow.step == DecoyStep.ENTER || flow.step == DecoyStep.WARNINGS || flow.step == DecoyStep.CONFIRM
    val showsWords: Boolean get() = (flow.step == DecoyStep.PHRASE || flow.step == DecoyStep.SAVING_FILE) && flow.words != null
    val checking: Boolean get() = flow.step == DecoyStep.CHECKING
    val creating: Boolean get() = flow.step == DecoyStep.CREATING
    val done: Boolean get() = flow.step == DecoyStep.DONE
    val secretName: String get() = if (flow.choice.kind == UnlockKind.PATTERN) "pattern" else "PIN"

    val canRetry: Boolean
        get() = flow.step == DecoyStep.FAILED && (flow.error == DecoyError.KEYSTORE_BUSY || flow.error == DecoyError.FAILED)
    val failureText: String
        get() = when (flow.error) {
            DecoyError.KEYSTORE_BUSY -> HARDWARE_BUSY
            DecoyError.LOCKED -> "The vault locked before the decoy was ready. Nothing of it is kept; set it up again."
            DecoyError.NO_ROOM -> "This vault can't set up a decoy now."
            else -> "Something went wrong. Nothing of it is kept, and trying again is safe."
        }

    fun begin() {
        if (!session.isClosed && flow.step == DecoyStep.EXPLAIN) flow.begin()
    }

    fun chooseKind(pattern: Boolean) {
        if (flow.step == DecoyStep.CHOOSE) flow.choose(if (pattern) UnlockKind.PATTERN else UnlockKind.PIN)
    }

    override val wordsShown: Boolean get() = flow.wordsShown
    override val savingFile: Boolean get() = flow.step == DecoyStep.SAVING_FILE
    override val saveFailed: Boolean get() = flow.saveFailed

    override fun wordAt(i: Int): String? = if (flow.wordsShown) flow.words?.getOrNull(i) else null

    override fun showWords() {
        if (flow.step == DecoyStep.PHRASE) flow.showWords()
    }

    override fun wroteDown() {
        if (flow.step == DecoyStep.PHRASE && flow.wordsShown && flow.keepAsk == null) flow.wroteDown()
    }

    override fun saveAsFile() {
        if (flow.step == DecoyStep.PHRASE && flow.keepAsk == null) flow.saveAsFile()
    }

    /** "Keep a copy in the app?" is up. */
    val asksToKeep: Boolean get() = flow.keepAsk != null

    fun keepWords() {
        if (flow.step == DecoyStep.PHRASE && flow.keepAsk != null) flow.keepWords()
    }

    fun removeWords() {
        if (flow.step == DecoyStep.PHRASE && flow.keepAsk != null) flow.removeWords()
    }

    fun dismissKeepAsk() = flow.dismissKeepAsk()

    /** "Later", after its question. */
    fun skipWords() {
        if (flow.step == DecoyStep.PHRASE && flow.keepAsk == null) flow.skipPhrase()
    }

    fun retry() {
        if (!session.isClosed && canRetry) flow.retry()
    }

    fun leave(): Boolean = when {
        session.isClosed -> true
        flow.warned -> {
            flow.tryAnother()
            false
        }
        else -> flow.step != DecoyStep.CREATING && flow.step != DecoyStep.CHECKING && flow.step != DecoyStep.SAVING_FILE
    }

    /** The last page is up: [note] is asked for, once. */
    fun doneSeen() {
        if (asked || session.isClosed || flow.step != DecoyStep.DONE) return
        asked = true
        faceIdNote { if (!session.isClosed) note = it }
    }

    fun watched(): Any? {
        flow.step; flow.error; flow.words; flow.wordsShown; flow.keepAsk; flow.saveFailed; flow.inUse; note
        flow.status.failedAttempts
        if (choosing) secret.watched()
        return null
    }

    fun close() = session.close()
}

/** Setting up or changing the duress PIN (P15.2). What it erases is said, and ticked, before anything is chosen. */
class DuressSetupSession(val flow: DuressSetupFlow, hooks: PageHooks, shuffle: () -> Boolean) {
    val secret = NewSecretModel(
        flow, SecretPurpose.DURESS, confirming = { flow.step == DuressStep.CONFIRM }, shuffle = shuffle,
        page = { if (flow.warned) DuressStep.ENTER else flow.step },
        otherKindAllowed = { flow.fixedKind == null },
        refused = { flow.inUse },
        waiting = { waitLine(flow.status.remainingMs(), flow.status.failedAttempts, wipeArmed = false, inUse = flow.inUse) },
    )
    private val session = PageSession(
        hooks,
        start = flow::start,
        onBackground = secret::background,
        dispose = {
            secret.close()
            flow.dispose()
        },
    )

    val explains: Boolean get() = flow.step == DuressStep.EXPLAIN
    val choosesKind: Boolean get() = flow.step == DuressStep.CHOOSE
    val choosing: Boolean get() = flow.step == DuressStep.ENTER || flow.step == DuressStep.WARNINGS || flow.step == DuressStep.CONFIRM
    val saving: Boolean get() = flow.step == DuressStep.SAVING
    val done: Boolean get() = flow.step == DuressStep.DONE

    /** It was on already: this is a change. */
    val changing: Boolean get() = flow.changing

    val canRetry: Boolean
        get() = flow.step == DuressStep.FAILED && (flow.error == DuressError.KEYSTORE_BUSY || flow.error == DuressError.FAILED)
    val failureText: String
        get() = when (flow.error) {
            DuressError.KEYSTORE_BUSY -> HARDWARE_BUSY
            DuressError.LOCKED -> "The vault locked before it was saved. Set it up again."
            DuressError.NO_DECOY -> "This vault has no decoy now."
            else -> "Something went wrong. Trying again is safe."
        }

    /** Only with the box ticked ([understood]): "this erases this vault, and it can't be undone". */
    fun begin(understood: Boolean) {
        if (understood && !session.isClosed && flow.step == DuressStep.EXPLAIN) flow.begin()
    }

    fun chooseKind(pattern: Boolean) {
        if (flow.step == DuressStep.CHOOSE) flow.choose(if (pattern) UnlockKind.PATTERN else UnlockKind.PIN)
    }

    fun retry() {
        if (!session.isClosed && canRetry) flow.retry()
    }

    fun leave(): Boolean = when {
        session.isClosed -> true
        flow.warned -> {
            flow.tryAnother()
            false
        }
        else -> flow.step != DuressStep.SAVING
    }

    fun watched(): Any? {
        flow.step; flow.error; flow.inUse; flow.status.failedAttempts
        if (choosing) secret.watched()
        return null
    }

    fun close() = session.close()
}

/** "Find my decoy" (spec §10.4), after a repair that lost the index. Each try counts as one on the unlock screen. */
class DecoyFindSession(val flow: DecoyFindFlow, hooks: PageHooks, shuffle: () -> Boolean) {
    val ask = AskSecretModel(
        kind = { flow.pad },
        isChecking = { flow.step == FindStep.CHECKING },
        waitMs = { flow.status.remainingMs() },
        isWrong = { flow.notFound },
        failed = { flow.status.failedAttempts },
        say = { wait ->
            val failed = flow.status.failedAttempts
            val armed = flow.status.wipeArmed
            when {
                flow.step == FindStep.CHECKING -> AskLine("Checking…", alarm = false)
                wait > 0 -> AskLine(lockedText(wait, failed, armed), alarm = true)
                flow.tryAgain -> AskLine("That could not be checked just now. Try again.", alarm = true)
                flow.notFound -> AskLine(listOfNotNull(DecoyFindFlow.NOT_FOUND, wipeWarning(failed, armed)).joinToString(" "), alarm = true)
                else -> AskLine(
                    "The repair could not read which decoy this vault had. Enter the decoy's pattern or PIN to take it back. " +
                        "Each try counts as a try on the unlock screen.",
                    alarm = false,
                )
            }
        },
        heading = { "Find your decoy" },
        submit = flow::submit,
        switchPad = flow::switchPad,
        shuffle = shuffle,
    )
    private val session = PageSession(hooks, start = flow::start, onBackground = ask::clear, dispose = ask::close)

    val found: Boolean get() = flow.step == FindStep.FOUND

    fun leave(): Boolean = session.isClosed || flow.step != FindStep.CHECKING

    fun watched(): Any? {
        flow.step; flow.tryAgain; flow.notFound; flow.status.wipeArmed
        ask.watched()
        return null
    }

    fun close() = session.close()
}

/** Under a new secret's pad (Android's `NewSecretNotice`): the wait while one runs. The auto-wipe is not named: a refusal never erases. */
internal fun waitLine(remainingMs: Long, failed: Long, wipeArmed: Boolean, inUse: Boolean): String? = when {
    remainingMs > 0 -> lockedText(remainingMs, failed, wipeArmed)
    inUse -> wipeWarning(failed, wipeArmed)
    else -> null
}

private const val HARDWARE_BUSY = "The phone's secure hardware is busy. Try again in a moment."
