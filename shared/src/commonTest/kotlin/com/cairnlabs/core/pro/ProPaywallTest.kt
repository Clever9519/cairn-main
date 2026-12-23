package com.cairnlabs.core.pro

import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P11.3c: the Pro sheet's connection and price, Restore purchase, and the trial's messages (plan §6.3). */
class ProPaywallTest {

    private val fs = MemoryFileSystem()
    private val clock = FakeProClock()
    private val play = FakePurchaseStore()
    private val model = ProModel(ProStore(fs), clock, play)
    private val paywall = ProPaywall(model, main = { it() }, io = { it() })

    private fun passTrial(ms: Long) {
        model.startTrial()
        clock.pass(ms)
        model.checkpoint()
    }

    @Test
    fun theStoreIsHeldOnlyWhileASheetIsOpen() {
        assertFalse(play.paywallOpen)
        paywall.open()
        assertTrue(play.paywallOpen)
        assertEquals(ProPrice.Known("$30.00"), paywall.price)
        paywall.open()
        paywall.close()
        assertTrue(play.paywallOpen, "the other sheet is still open")
        paywall.close()
        assertFalse(play.paywallOpen)
        paywall.close()
        assertFalse(play.paywallOpen)
    }

    @Test
    fun noPlayMeansThePriceIsUnavailable() {
        play.price = null
        paywall.open()
        assertEquals(ProPrice.Unavailable, paywall.price)
    }

    @Test
    fun buyingTurnsTheViewToPro() {
        passTrial(ProRules.TRIAL_MS)
        paywall.open()
        paywall.buy()
        assertEquals(ProView(ProStatus.Pro, pending = false), paywall.view.value)
    }

    @Test
    fun aPendingPurchaseShowsDuringTheTrialToo() {
        model.startTrial()
        play.onBuy = PlayAnswer.Ok(PlayStatus.PENDING, List(32) { 1.toByte() })
        paywall.buy()
        assertEquals(ProView(ProStatus.Trial(ProRules.TRIAL_MS), pending = true), paywall.view.value)
    }

    @Test
    fun restoreSaysWhatTheStatusCannot() {
        paywall.restore()
        assertEquals(ProPaywall.NO_ANSWER, paywall.message)
        play.onRestore = PlayAnswer.Ok(PlayStatus.NONE)
        paywall.restore()
        assertEquals(ProPaywall.NOT_FOUND, paywall.message)
        play.onRestore = PlayAnswer.Ok(PlayStatus.OWNED, List(32) { 1.toByte() })
        paywall.restore()
        assertNull(paywall.message)
        assertEquals(ProStatus.Pro, paywall.view.value.status)
    }

    @Test
    fun theLastDayIsSaidOnce() {
        passTrial(ProRules.TRIAL_MS - ProRules.DAY_MS - 1)
        assertEquals(ProUnlock(false, trialEnded = false), paywall.atUnlock(), "more than a day left")
        clock.pass(1)
        assertEquals(ProUnlock(true, trialEnded = false), paywall.atUnlock())
        assertEquals(ProUnlock(false, trialEnded = false), paywall.atUnlock())
    }

    @Test
    fun theEndIsAskedAtEveryUnlockUntilItIsAnswered() {
        passTrial(ProRules.TRIAL_MS)
        assertEquals(ProUnlock(false, trialEnded = true), paywall.atUnlock())
        assertEquals(ProUnlock(false, trialEnded = true), paywall.atUnlock(), "a lock before an answer asks again")
        paywall.trialEndSeen()
        assertEquals(ProUnlock(false, trialEnded = false), paywall.atUnlock())
    }

    @Test
    fun aTrialNotStartedSaysNothing() {
        assertEquals(ProUnlock(false, trialEnded = false), paywall.atUnlock())
    }

    @Test
    fun aBuyerIsNeverToldTheirTrialEndedNotEvenAfterARefund() {
        model.startTrial()
        paywall.buy()
        clock.pass(ProRules.TRIAL_MS)
        model.checkpoint()
        play.onRestore = PlayAnswer.Ok(PlayStatus.NONE)
        paywall.restore()
        assertEquals(ProStatus.Free, paywall.view.value.status)
        assertEquals(ProUnlock(false, trialEnded = false), paywall.atUnlock())
    }

    @Test
    fun aPaymentOnItsWayHoldsTheEndSheetUntilItFallsThrough() {
        passTrial(ProRules.TRIAL_MS)
        play.onBuy = PlayAnswer.Ok(PlayStatus.PENDING, List(32) { 1.toByte() })
        paywall.buy()
        assertFalse(paywall.atUnlock().trialEnded)
        play.onRestore = PlayAnswer.Ok(PlayStatus.NONE)
        paywall.restore()
        assertTrue(paywall.atUnlock().trialEnded)
    }

    /** Review fix: a Restore answer that comes after its sheet closed says nothing later, on the Pro row. */
    @Test
    fun aRestoreAnswerAfterItsSheetClosedIsDropped() {
        var waiting: ((PlayAnswer) -> Unit)? = null
        val slow = object : PurchaseStore {
            override fun buy(onAnswer: (PlayAnswer) -> Unit) = Unit

            override fun restorePurchases(onAnswer: (PlayAnswer) -> Unit) {
                waiting = onAnswer
            }
        }
        val sheet = ProPaywall(ProModel(ProStore(MemoryFileSystem()), clock, slow), main = { it() }, io = { it() })
        sheet.open()
        sheet.restore()
        sheet.close()
        waiting!!(PlayAnswer.NoAnswer)
        assertNull(sheet.message, "closed before Play answered")
        sheet.restore()
        waiting!!(PlayAnswer.NoAnswer)
        assertEquals(ProPaywall.NO_ANSWER, sheet.message, "answered while still shown")
        sheet.restore()
        sheet.clearMessage()
        waiting!!(PlayAnswer.Ok(PlayStatus.NONE))
        assertEquals(null, sheet.message, "the Pro row left the screen")
    }
}
