package com.cairnlabs.core.pro

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P11.1c: the Play store logic over a fake billing connection (plan §5, §6.2). */
class PlayPurchasesTest {

    /** A Play Store as numbers: it answers at once unless told to [hold] its answers. */
    private class FakeLink : BillingLink {
        var connectCode = BillingCode.OK
        var connectThrows = false
        var queryCode = BillingCode.OK
        var owned = mutableListOf<BillingPurchase>()
        var price: String? = "$30.00"
        var launchCode = BillingCode.OK
        var ackCode = BillingCode.OK
        var hold = false
        val held = mutableListOf<() -> Unit>()

        var open = false
        var connects = 0
        var priceReads = 0
        var launches = 0
        val acknowledged = mutableListOf<String>()
        var update: (BillingCode, List<BillingPurchase>) -> Unit = { _, _ -> }

        private fun later(block: () -> Unit) {
            if (hold) held += block else block()
        }

        fun release() {
            hold = false
            val run = held.toList()
            held.clear()
            run.forEach { it() }
        }

        override fun connect(onUpdate: (BillingCode, List<BillingPurchase>) -> Unit, onConnected: (BillingCode) -> Unit) {
            connects++
            if (connectThrows) error("no Play Store")
            open = true
            update = onUpdate
            later { onConnected(connectCode) }
        }

        override fun queryPurchases(onResult: (BillingCode, List<BillingPurchase>) -> Unit) {
            val code = queryCode
            val list = owned.toList()
            later { onResult(code, list) }
        }

        override fun queryPrice(onResult: (String?) -> Unit) {
            priceReads++
            later { onResult(price) }
        }

        override fun launch(): BillingCode {
            launches++
            return launchCode
        }

        override fun acknowledge(token: String, onResult: (BillingCode) -> Unit) {
            acknowledged += token
            later { onResult(ackCode) }
        }

        override fun close() {
            open = false
        }
    }

    private val link = FakeLink()
    private var graces = 0
    private var held = 0
    private var limit: (() -> Unit)? = null
    private var limitMs = 0L
    private val answers = mutableListOf<PlayAnswer>()
    private val keep: (PlayAnswer) -> Unit = { answers += it }

    private val store = PlayPurchases(
        link,
        main = { it() },
        deliver = { it() },
        hash = VaultCrypto::hash,
        beginGrace = {
            graces++
            held++
            { held-- }
        },
        schedule = { ms, task ->
            limitMs = ms
            limit = task
            { limit = null }
        },
    )

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun purchase(
        state: BillingState = BillingState.PURCHASED,
        acknowledged: Boolean = false,
        product: String = PRO_PRODUCT_ID,
    ) = BillingPurchase(listOf(product), state, acknowledged, "token-1")

    private fun status() = (answers.last() as PlayAnswer.Ok).status

    private fun assertClosedAndFree() {
        assertFalse(link.open, "disconnected when there is nothing to do")
        assertEquals(0, held, "no grace left behind")
    }

    // ---- checks ---------------------------------------------------------------------------

    @Test
    fun aCheckConnectsReadsAndDisconnectsWithNoPriceAndNoGrace() {
        store.restorePurchases(keep)
        assertEquals(PlayStatus.NONE, status())
        assertEquals(0, link.priceReads, "the price is read only for the paywall or a purchase")
        assertEquals(0, graces)
        assertClosedAndFree()
    }

    @Test
    fun anOwnedPurchaseIsAcknowledgedAndOnlyItsHashGoesOut() {
        link.owned += purchase()
        store.restorePurchases(keep)
        val ok = answers.single() as PlayAnswer.Ok
        assertEquals(PlayStatus.OWNED, ok.status)
        assertContentEquals(VaultCrypto.hash("token-1".encodeToByteArray()), ok.tokenHash!!.toByteArray())
        assertEquals(listOf("token-1"), link.acknowledged)
        assertClosedAndFree()
    }

    @Test
    fun anAcknowledgedPurchaseIsNotAcknowledgedAgain() {
        link.owned += purchase(acknowledged = true)
        store.restorePurchases(keep)
        assertTrue(link.acknowledged.isEmpty())
    }

    @Test
    fun aFailedAcknowledgementIsTriedAtTheNextCheck() {
        link.owned += purchase()
        link.ackCode = BillingCode.FAILED
        store.restorePurchases(keep)
        store.restorePurchases(keep)
        assertEquals(listOf("token-1", "token-1"), link.acknowledged)
        assertEquals(PlayStatus.OWNED, status(), "Pro is not held back by it")
        assertClosedAndFree()
    }

    @Test
    fun theConnectionStaysUntilTheAcknowledgementAnswers() {
        link.owned += purchase()
        link.hold = true
        store.restorePurchases(keep)
        link.held.removeAt(0)() // connected
        link.held.removeAt(0)() // purchases
        assertTrue(link.open)
        link.release()
        assertClosedAndFree()
    }

    @Test
    fun aMissingPlayStoreGivesNoAnswer() {
        link.connectCode = BillingCode.FAILED
        store.restorePurchases(keep)
        assertEquals(listOf<PlayAnswer>(PlayAnswer.NoAnswer), answers)
        assertClosedAndFree()
    }

    @Test
    fun aConnectionThatThrowsGivesNoAnswerAndTheNextOneWorks() {
        link.connectThrows = true
        store.restorePurchases(keep)
        assertEquals(listOf<PlayAnswer>(PlayAnswer.NoAnswer), answers)
        link.connectThrows = false
        store.restorePurchases(keep)
        assertEquals(PlayStatus.NONE, status())
        assertEquals(2, link.connects)
    }

    @Test
    fun aFailedReadGivesNoAnswer() {
        link.queryCode = BillingCode.FAILED
        store.restorePurchases(keep)
        assertEquals(listOf<PlayAnswer>(PlayAnswer.NoAnswer), answers)
        assertClosedAndFree()
    }

    @Test
    fun checksAtTheSameTimeShareOneConnection() {
        link.hold = true
        store.restorePurchases(keep)
        store.restorePurchases(keep)
        link.release()
        assertEquals(1, link.connects)
        assertEquals(2, answers.size)
        assertClosedAndFree()
    }

    @Test
    fun anotherProductOrAnUnnamedStateIsNotPro() {
        link.owned += purchase(product = "something_else")
        store.restorePurchases(keep)
        assertEquals(PlayStatus.NONE, status())
        assertTrue(link.acknowledged.isEmpty())
        link.owned = mutableListOf(purchase(BillingState.OTHER))
        store.restorePurchases(keep)
        assertEquals(PlayAnswer.NoAnswer, answers.last())
    }

    @Test
    fun pendingThenOwnedThenRefundedThroughProModel() {
        val model = ProModel(ProStore(MemoryFileSystem()), FakeProClock(), store)
        link.owned += purchase(BillingState.PENDING)
        model.restorePurchases()
        assertEquals(ProStatus.Pending, model.status.value)
        assertTrue(link.acknowledged.isEmpty(), "a pending purchase is not acknowledged")
        link.owned = mutableListOf(purchase())
        model.restorePurchases()
        assertEquals(ProStatus.Pro, model.status.value)
        assertEquals(listOf("token-1"), link.acknowledged)
        link.queryCode = BillingCode.FAILED
        link.owned.clear()
        model.restorePurchases()
        assertEquals(ProStatus.Pro, model.status.value, "an error never removes Pro")
        link.queryCode = BillingCode.OK
        model.restorePurchases()
        assertEquals(ProStatus.Free, model.status.value, "an OK answer without it does: refunded or revoked")
    }

    // ---- the paywall ----------------------------------------------------------------------

    @Test
    fun thePaywallHoldsTheConnectionAndGetsThePrice() {
        val prices = mutableListOf<String?>()
        store.openPaywall { prices += it }
        assertEquals(listOf<String?>("$30.00"), prices)
        assertTrue(link.open)
        assertEquals(0, graces, "reading a price opens no window")
        store.closePaywall()
        assertClosedAndFree()
    }

    @Test
    fun thePaywallWithNoPlayStoreHasNoPrice() {
        link.connectCode = BillingCode.FAILED
        val prices = mutableListOf<String?>()
        store.openPaywall { prices += it }
        assertEquals(listOf<String?>(null), prices)
        store.closePaywall()
        assertClosedAndFree()
    }

    // ---- buying ---------------------------------------------------------------------------

    @Test
    fun buyingTakesTheGraceUntilTheResultAndAcknowledges() {
        store.buy(keep)
        assertEquals(1, link.launches)
        assertEquals(1, held, "the grace is held while the purchase screen is open")
        assertTrue(link.open)
        assertTrue(answers.isEmpty())
        link.update(BillingCode.OK, listOf(purchase()))
        assertEquals(PlayStatus.OWNED, status())
        assertEquals(listOf("token-1"), link.acknowledged)
        assertNull(limit, "the time limit is cancelled")
        assertClosedAndFree()
    }

    @Test
    fun theGraceIsNotTakenBeforeThePurchaseScreenOpens() {
        link.hold = true
        store.buy(keep)
        assertEquals(0, graces)
        link.held.removeAt(0)() // connected
        assertEquals(0, graces)
        link.release()
        assertEquals(1, held)
        assertEquals(1, link.launches)
    }

    @Test
    fun aPendingPurchaseIsReportedAndNotAcknowledged() {
        store.buy(keep)
        link.update(BillingCode.OK, listOf(purchase(BillingState.PENDING)))
        assertEquals(PlayStatus.PENDING, status())
        assertTrue(link.acknowledged.isEmpty())
        assertClosedAndFree()
    }

    @Test
    fun closingTheSheetOrAnErrorReleasesTheGraceAndAnswersNothing() {
        for (code in listOf(BillingCode.CANCELLED, BillingCode.FAILED)) {
            store.buy(keep)
            link.update(code, emptyList())
            assertEquals(PlayAnswer.NoAnswer, answers.last())
            assertClosedAndFree()
        }
    }

    @Test
    fun anUpdateWithoutOurProductNeverRemovesPro() {
        store.buy(keep)
        link.update(BillingCode.OK, emptyList())
        assertEquals(listOf<PlayAnswer>(PlayAnswer.NoAnswer), answers)
        assertClosedAndFree()
    }

    @Test
    fun everyFailureBeforeTheSheetLeavesNoGrace() {
        link.connectCode = BillingCode.FAILED
        store.buy(keep)
        assertEquals(0, graces)
        link.connectCode = BillingCode.OK
        link.price = null // no such product, or offline
        store.buy(keep)
        assertEquals(0, graces)
        link.price = "$30.00"
        link.launchCode = BillingCode.FAILED
        store.buy(keep)
        assertEquals(1, graces)
        assertEquals(List<PlayAnswer>(3) { PlayAnswer.NoAnswer }, answers)
        assertClosedAndFree()
    }

    @Test
    fun alreadyOwnedAtTheLaunchOrInTheResultReadsThePurchases() {
        link.owned += purchase()
        link.launchCode = BillingCode.ALREADY_OWNED
        store.buy(keep)
        assertEquals(PlayStatus.OWNED, status())
        assertClosedAndFree()
        link.launchCode = BillingCode.OK
        store.buy(keep)
        link.update(BillingCode.ALREADY_OWNED, emptyList())
        assertEquals(PlayStatus.OWNED, status())
        assertClosedAndFree()
    }

    /**
     * P11.2: Play says "already owned" but its cached list does not have the purchase yet. That is no answer, so a
     * Pro (or pending) status already known is not taken away by it.
     */
    @Test
    fun alreadyOwnedWithAStaleListGivesNoAnswer() {
        link.launchCode = BillingCode.ALREADY_OWNED
        store.buy(keep)
        assertEquals(listOf<PlayAnswer>(PlayAnswer.NoAnswer), answers)
        assertClosedAndFree()
        link.launchCode = BillingCode.OK
        store.buy(keep)
        link.update(BillingCode.ALREADY_OWNED, emptyList())
        assertEquals(listOf<PlayAnswer>(PlayAnswer.NoAnswer, PlayAnswer.NoAnswer), answers)
        assertClosedAndFree()
        // An ordinary check still reads an OK list without the product as "none": a refund still takes Pro away.
        store.restorePurchases(keep)
        assertEquals(PlayStatus.NONE, status())
    }

    @Test
    fun aPurchaseThatNeverAnswersEndsAtTheGracesLimit() {
        store.buy(keep)
        assertEquals(300_000, limitMs)
        limit!!()
        assertEquals(listOf<PlayAnswer>(PlayAnswer.NoAnswer), answers)
        assertClosedAndFree()
    }

    @Test
    fun aSecondTapWhileOpeningOpensOneSheet() {
        link.hold = true
        store.buy(keep)
        store.buy(keep)
        link.release()
        assertEquals(1, link.launches)
        assertEquals(1, held)
    }

    @Test
    fun aTapAfterALostSheetStartsAgainWithOneGrace() {
        store.buy(keep)
        store.buy(keep)
        assertEquals(2, link.launches)
        assertEquals(1, held)
        link.update(BillingCode.CANCELLED, emptyList())
        assertClosedAndFree()
    }

    @Test
    fun aReadAskedBeforeThePurchaseCannotUndoIt() {
        store.openPaywall {}
        link.hold = true
        store.restorePurchases(keep) // asked while nothing is owned
        link.hold = false
        store.buy(keep)
        link.update(BillingCode.OK, listOf(purchase()))
        link.release()
        assertEquals(listOf(PlayStatus.OWNED), answers.filterIsInstance<PlayAnswer.Ok>().map { it.status })
        store.closePaywall()
        assertClosedAndFree()
    }

    @Test
    fun aPendingPurchasePaidWhileConnectedReachesTheApp() {
        store.restorePurchases(keep)
        store.openPaywall {}
        link.update(BillingCode.OK, listOf(purchase()))
        assertEquals(PlayStatus.OWNED, status())
        assertEquals(listOf("token-1"), link.acknowledged)
        store.closePaywall()
        assertClosedAndFree()
    }
}
