package com.cairnlabs.core.pro

/**
 * A store with no Play behind it, for tests of what is above [PurchaseStore]. It answers at once with what it was
 * last told to. In test sources only (P11.4): the phone checks use the debug build's `FakePlayLink` instead, which
 * stands below [PlayPurchases] so that the real connection, acknowledgement and grace code runs.
 */
class FakePurchaseStore(
    var onBuy: PlayAnswer = PlayAnswer.Ok(PlayStatus.OWNED),
    var onRestore: PlayAnswer = PlayAnswer.NoAnswer,
    var price: String? = "$30.00",
) : PurchaseStore {
    /** Whether the Pro sheet holds the store open now. */
    var paywallOpen = false
        private set

    override fun buy(onAnswer: (PlayAnswer) -> Unit) = onAnswer(onBuy)

    override fun restorePurchases(onAnswer: (PlayAnswer) -> Unit) = onAnswer(onRestore)

    override fun openPaywall(onPrice: (String?) -> Unit) {
        paywallOpen = true
        onPrice(price)
    }

    override fun closePaywall() {
        paywallOpen = false
    }
}
