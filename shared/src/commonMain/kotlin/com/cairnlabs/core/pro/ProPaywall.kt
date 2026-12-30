package com.cairnlabs.core.pro

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.StateFlow

/** What the Pro sheet knows of the price. */
sealed interface ProPrice {
    data object Loading : ProPrice

    /** Play's localized price. */
    data class Known(val text: String) : ProPrice

    /** Buying is not possible: no Play services, or Play cannot be reached. */
    data object Unavailable : ProPrice
}

/** What an unlock says about the trial (plan §6.3, P27.7): whether it is the last day (a card on Photos), and whether to show the end sheet. */
data class ProUnlock(val lastDay: Boolean, val trialEnded: Boolean)

/**
 * What the screens do with Pro (P11.3c): the Pro sheet, the Pro row and the trial's messages, over [ProModel]. One per
 * process, the same in every area. **Main thread**, except as said.
 *
 * It opens no connection of its own (CLAUDE.md rule 3): the store is connected while a sheet is open ([open] to
 * [close]), while a purchase is, and for the one check a Restore purchase is.
 *
 * @param main runs on the main thread: the store's answers come from elsewhere.
 * @param io where the `pro` file is written.
 */
class ProPaywall(
    private val model: ProModel,
    private val main: (() -> Unit) -> Unit,
    private val io: (() -> Unit) -> Unit,
) {
    val view: StateFlow<ProView> get() = model.view

    var price by mutableStateOf<ProPrice>(ProPrice.Loading)
        private set

    /** How the last Restore purchase ended, when the status alone does not say it. */
    var message by mutableStateOf<String?>(null)
        private set

    private var sheets = 0

    /** Counts clearings of [message], so a Restore answer that comes after its sheet or row is gone is dropped. */
    private var said = 0

    private fun forget() {
        said++
        message = null
    }

    /** Counts openings, so a price that arrives after its sheet closed is dropped. */
    private var opening = 0

    /** A Pro sheet opened. The first one connects and reads the price. */
    fun open() {
        if (sheets++ > 0) return
        forget()
        price = ProPrice.Loading
        val mine = ++opening
        model.openPaywall { text ->
            main { if (mine == opening) price = if (text == null) ProPrice.Unavailable else ProPrice.Known(text) }
        }
    }

    /** A Pro sheet closed. The last one lets the store go. */
    fun close() {
        if (sheets == 0) return
        if (--sheets > 0) return
        opening++
        forget()
        model.closePaywall()
    }

    fun buy() {
        forget()
        model.buy()
    }

    /** The Pro row left the screen: what it last said is not kept for a later visit. */
    fun clearMessage() {
        forget()
    }

    fun restore() {
        forget()
        val mine = said
        model.restorePurchases { answer -> main { if (mine == said) message = restoreMessage(answer) } }
    }

    /** At every unlock. The last day's line is marked as said here; the end sheet when it is answered. */
    fun atUnlock(): ProUnlock {
        val due = model.atUnlock()
        if (due.lastDay) io { model.lastDayNoticeShown() }
        return ProUnlock(due.lastDay, due.trialEnded)
    }

    fun trialEndSeen() = io { model.trialEndShown() }

    companion object {
        const val NOT_FOUND = "Google Play lists no Pro purchase for this account."
        const val NO_ANSWER = "Google Play didn't answer. Try again."

        /** Bought and pending show in the status; only the other two need words. */
        fun restoreMessage(answer: PlayAnswer): String? = when {
            answer !is PlayAnswer.Ok -> NO_ANSWER
            answer.status == PlayStatus.NONE -> NOT_FOUND
            else -> null
        }
    }
}
