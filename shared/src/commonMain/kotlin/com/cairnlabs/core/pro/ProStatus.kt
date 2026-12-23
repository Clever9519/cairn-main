package com.cairnlabs.core.pro

import com.cairnlabs.core.crypto.UseGuard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the app is entitled to now (plan §3.5). The same in every area: nothing here depends on which is open. */
sealed interface ProStatus {
    data class Trial(val msLeft: Long) : ProStatus

    data object Pro : ProStatus

    /** A purchase waiting for cash or UPI, with no trial left: not Pro until Play confirms it. */
    data object Pending : ProStatus

    data object Free : ProStatus

    val hasPro: Boolean get() = this is Trial || this is Pro

    companion object {
        /** A bought Pro first, then what is left of the trial, then a purchase on its way. */
        fun of(state: ProState): ProStatus {
            if (state.playStatus == PlayStatus.OWNED) return Pro
            val left = TrialClock.msLeft(state)
            return when {
                left > 0 -> Trial(left)
                state.playStatus == PlayStatus.PENDING -> Pending
                else -> Free
            }
        }
    }
}

/**
 * Pro is over for this install: the trial has started, and neither it nor a purchase gives Pro. **A trial not started
 * has not ended**, though it reads as [ProStatus.Free]: a vault older than the trial keeps its features until its first
 * unlock starts it (plan §3.3). What switches a feature off, or refuses it while locked, asks this (plan §6.1).
 */
val ProState.proEnded: Boolean get() = trialStartWall != 0L && !ProStatus.of(this).hasPro

/** What Pro adds (plan §1.3). */
enum class ProFeature {
    UNLIMITED_ITEMS,
    DISGUISE,
    CAPTURE_WHILE_LOCKED,
    SAVE_WHILE_LOCKED,
    INTRUDER_PHOTO,
    UNLOCK_HISTORY,

    /** Setting a decoy up. One already set up keeps working, and can be deleted, without Pro (P23.1). */
    DECOY,

    /** Setting a duress PIN up, or changing it. One already set keeps working, and can be removed (P23.1). */
    DURESS_PIN,
}

/** The one question every gate asks. */
class ProGate(private val status: () -> ProStatus) {
    /** Today every feature comes with Pro and the trial; [feature] says which gate is asking. */
    fun allows(feature: ProFeature): Boolean = status().hasPro
}

/** What the store answered about `cairn_pro`. */
sealed interface PlayAnswer {
    /**
     * Play answered OK, and this is how it lists the purchase. [PlayStatus.NONE] means the purchases were read and
     * `cairn_pro` is not among them (refunded, revoked or never bought): only that takes Pro away.
     */
    data class Ok(val status: PlayStatus, val tokenHash: List<Byte>? = null) : PlayAnswer

    /** No answer: an error, offline, no Play services, or a purchase the owner closed. The last status stands. */
    data object NoAnswer : PlayAnswer
}

/**
 * What the screens show (plan §6.3): the status, and whether a purchase is waiting for its money, which the status
 * does not say while trial time is left.
 */
data class ProView(val status: ProStatus, val pending: Boolean) {
    companion object {
        fun of(state: ProState) = ProView(ProStatus.of(state), state.playStatus == PlayStatus.PENDING)
    }
}

/** Which of §6.3's messages are due at an unlock. */
data class ProAtUnlock(val lastDay: Boolean, val trialEnded: Boolean)

/** The store behind Pro. Android plugs in Play Billing (P11.1c), tests a fake, iOS later StoreKit. */
interface PurchaseStore {
    /** Opens the store's purchase screen; [onAnswer] gets what came of it. */
    fun buy(onAnswer: (PlayAnswer) -> Unit)

    /** Reads the account's purchases: "Restore purchase", and the check at launch, unlock and foreground. */
    fun restorePurchases(onAnswer: (PlayAnswer) -> Unit)

    /** The Pro sheet opened: [onPrice] gets the localized price, or null where buying is not possible. */
    fun openPaywall(onPrice: (String?) -> Unit) = onPrice(null)

    /** The Pro sheet closed. */
    fun closePaywall() {}
}

/**
 * Pro for the whole install: the `pro` file, the trial clock and the store (plan §3). One per process, so its lock
 * covers every change of the file. Calls may come from any thread. A file that cannot be written does not throw:
 * [status] still moves, and the next call starts again from what is on disk.
 */
class ProModel(
    private val store: ProStore,
    clock: ProClock,
    private val purchases: PurchaseStore,
) {
    private val trial = TrialClock(clock)
    private val lock = UseGuard()
    private val first = store.read()
    private val flow = MutableStateFlow(ProStatus.of(first))
    private val viewFlow = MutableStateFlow(ProView.of(first))

    val status: StateFlow<ProStatus> = flow.asStateFlow()

    val view: StateFlow<ProView> = viewFlow.asStateFlow()

    val gate = ProGate { flow.value }

    /** At app start, every return to the foreground and once a minute while open (plan §3.2). */
    fun checkpoint() = change(trial::checkpoint)

    /** A vault was just made or restored (plan §3.3). Does nothing if the trial has started before. */
    fun startTrial() = change(trial::start)

    /** A restore made the vault (P28.1): the trial counts from [anchorWall], the vault's first item. */
    fun startTrialAt(anchorWall: Long) = change { trial.startAt(it, anchorWall) }

    /** Every unlock, of any area: the checkpoint, and the trial's start for a vault older than the trial (§3.3). */
    fun onVaultOpened() = change { trial.checkpoint(trial.start(it)) }

    fun buy() = purchases.buy(::answered)

    fun restorePurchases(after: (PlayAnswer) -> Unit = {}) = purchases.restorePurchases {
        answered(it)
        after(it)
    }

    fun openPaywall(onPrice: (String?) -> Unit) = purchases.openPaywall(onPrice)

    fun closePaywall() = purchases.closePaywall()

    /**
     * §6.3's messages due **now** (the file read and the clock applied, nothing written): the trial in its last day,
     * or ended with nothing bought or on its way. Each until it is marked as seen.
     */
    fun atUnlock(): ProAtUnlock = lock.exclusive {
        val state = trial.checkpoint(store.read())
        val status = ProStatus.of(state)
        ProAtUnlock(
            lastDay = status is ProStatus.Trial && status.msLeft <= ProRules.DAY_MS && !state.lastDayNoticeSeen,
            trialEnded = state.proEnded && state.playStatus == PlayStatus.NONE && !state.trialEndSeen,
        )
    }

    fun lastDayNoticeShown() = change { it.copy(lastDayNoticeSeen = true) }

    fun trialEndShown() = change { it.copy(trialEndSeen = true) }

    /**
     * [proEnded] **now**: the file read and the clock applied, nothing written. For the checks that run while locked
     * (plan §6.1), where the last checkpoint may be days old.
     */
    fun hasEnded(): Boolean = lock.exclusive { trial.checkpoint(store.read()).proEnded }

    fun turnedOffNoticeSeen(): Boolean = lock.exclusive { store.read().turnedOffSeen }

    fun turnedOffNoticeShown() = change { it.copy(turnedOffSeen = true) }

    private fun answered(answer: PlayAnswer) {
        if (answer !is PlayAnswer.Ok) return
        change { state ->
            state.copy(
                playStatus = answer.status,
                purchaseTokenHash = answer.tokenHash.takeIf { answer.status != PlayStatus.NONE },
                // A buyer is never told their trial ended, not even after a refund.
                trialEndSeen = state.trialEndSeen || answer.status == PlayStatus.OWNED,
            )
        }
    }

    private fun change(next: (ProState) -> ProState): Unit = lock.exclusive {
        val old = store.read()
        val new = next(old)
        if (new != old) runCatching { store.write(new) }
        flow.value = ProStatus.of(new)
        viewFlow.value = ProView.of(new)
    }
}
