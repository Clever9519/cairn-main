package com.cairnlabs.core.pro

/** The one product Pro is bought as (plan §1): non-consumable, US$30 once. */
const val PRO_PRODUCT_ID = "cairn_pro"

/** A billing library answer, reduced to what changes what the app does. */
enum class BillingCode { OK, CANCELLED, ALREADY_OWNED, FAILED }

/** A purchase's state. [OTHER] is Play's "unspecified". */
enum class BillingState { PURCHASED, PENDING, OTHER }

/** What the app reads of a purchase. No order id and no account id is taken. */
class BillingPurchase(
    val products: List<String>,
    val state: BillingState,
    val acknowledged: Boolean,
    val token: String,
)

/**
 * One connection to the store, as thin as the billing library allows (P11.1c): Android's is `PlayBilling`, tests use
 * a fake. Every callback comes on the main thread, and none comes after [close].
 */
interface BillingLink {
    /**
     * Opens a new connection. [onConnected] is called once. [onUpdate] gets the purchase screen's results, and
     * purchases that change while connected.
     */
    fun connect(onUpdate: (BillingCode, List<BillingPurchase>) -> Unit, onConnected: (BillingCode) -> Unit)

    /** The account's one-time purchases. */
    fun queryPurchases(onResult: (BillingCode, List<BillingPurchase>) -> Unit)

    /** The localized price of [PRO_PRODUCT_ID], or null when it cannot be had. Needed before [launch]. */
    fun queryPrice(onResult: (String?) -> Unit)

    /** Opens the purchase screen. */
    fun launch(): BillingCode

    fun acknowledge(token: String, onResult: (BillingCode) -> Unit)

    fun close()
}

/**
 * Google Play behind [PurchaseStore] (P11.1c, plan §5 and §6.2).
 *
 * - **Connected only while there is something to do** (CLAUDE.md rule 3's second exception): a check of the
 *   purchases, an acknowledgement, the open paywall or an open purchase. The connection closes with the last of them.
 * - **Pro is taken away only by an OK answer to [restorePurchases] that does not list it.** An error, no Play Store,
 *   or the purchase screen's own result never does.
 * - **A bought purchase is acknowledged** as soon as it is seen, and again at every later check until Play says it is
 *   (Play refunds one left unacknowledged for 3 days). A pending one is not, until it turns bought.
 * - **[beginGrace] is taken just before the purchase screen opens** and released on its result, on every failure,
 *   and after [PURCHASE_LIMIT_MS] if no result ever comes. Nothing else here takes it.
 *
 * State lives on the thread [main] runs on; calls may come from any thread. Answers go out through [deliver], since
 * they write the `pro` file.
 *
 * @param hash BLAKE2b-256 (`VaultCrypto.hash`): the purchase token leaves this class only as its hash.
 * @param beginGrace takes rule 5's `PLAY_PURCHASE` grace; returns its release.
 * @param schedule runs a task on the main thread after a delay; returns its cancel.
 */
class PlayPurchases(
    private val link: BillingLink,
    private val main: (() -> Unit) -> Unit,
    private val deliver: (() -> Unit) -> Unit,
    private val hash: (ByteArray) -> ByteArray,
    private val beginGrace: () -> (() -> Unit),
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
) : PurchaseStore {

    private class Buying(val onAnswer: (PlayAnswer) -> Unit) {
        var launched = false
        var releaseGrace: (() -> Unit)? = null
        var cancelLimit: (() -> Unit)? = null
    }

    private var opened = false
    private var connected = false
    private var connecting = false
    private val waiting = mutableListOf<(Boolean) -> Unit>()

    /** Calls under way; the connection stays while there is one. */
    private var busy = 0
    private var paywallOpen = false
    private var buying: Buying? = null

    /** Purchase-screen results seen: a read asked before one is out of date. */
    private var updates = 0

    /** Where a purchase that changes outside a [buy] goes. */
    private var latest: ((PlayAnswer) -> Unit)? = null

    override fun restorePurchases(onAnswer: (PlayAnswer) -> Unit) = main {
        latest = onAnswer
        whenConnected { ok -> if (ok) read(onAnswer) else done(onAnswer, PlayAnswer.NoAnswer) }
    }

    override fun buy(onAnswer: (PlayAnswer) -> Unit) = main {
        latest = onAnswer
        val old = buying
        if (old != null && !old.launched) { // a second tap while the first is still opening
            answer(onAnswer, PlayAnswer.NoAnswer)
            return@main
        }
        // A tap in the app means the earlier purchase screen is gone, whether or not it ever said so.
        if (old != null) endBuying(PlayAnswer.NoAnswer)
        val mine = Buying(onAnswer)
        buying = mine
        whenConnected { ok ->
            when {
                buying !== mine -> finished()
                !ok -> {
                    endBuying(PlayAnswer.NoAnswer)
                    finished()
                }
                else -> runCatching {
                    link.queryPrice { price ->
                        if (buying === mine) {
                            if (price == null) endBuying(PlayAnswer.NoAnswer) else launch(mine)
                        }
                        finished()
                    }
                }.onFailure {
                    endBuying(PlayAnswer.NoAnswer)
                    finished()
                }
            }
        }
    }

    /**
     * The paywall opened: holds the connection until [closePaywall] and loads the price, which is read at no
     * other time. [onPrice] gets null where buying is not possible (no Play Store, offline with nothing cached).
     */
    override fun openPaywall(onPrice: (String?) -> Unit): Unit = main {
        paywallOpen = true
        whenConnected { ok ->
            fun priced(price: String?) {
                onPrice(price)
                finished()
            }
            if (!ok) priced(null) else runCatching { link.queryPrice(::priced) }.onFailure { priced(null) }
        }
    }

    override fun closePaywall(): Unit = main {
        paywallOpen = false
        closeIfIdle()
    }

    private fun launch(mine: Buying) {
        mine.launched = true
        mine.releaseGrace = beginGrace()
        mine.cancelLimit = schedule(PURCHASE_LIMIT_MS) { if (buying === mine) endBuying(PlayAnswer.NoAnswer) }
        when (runCatching { link.launch() }.getOrDefault(BillingCode.FAILED)) {
            BillingCode.OK -> Unit // the result comes to updated()
            BillingCode.ALREADY_OWNED -> readForBuyer()
            else -> endBuying(PlayAnswer.NoAnswer)
        }
    }

    private fun updated(code: BillingCode, purchases: List<BillingPurchase>) {
        when (code) {
            BillingCode.OK -> {
                // Only what changed is listed here, so a missing product says nothing.
                val found = answerFrom(purchases)
                if (found is PlayAnswer.Ok && found.status != PlayStatus.NONE) {
                    updates++
                    (buying?.onAnswer ?: latest)?.let { answer(it, found) }
                    acknowledge(purchases)
                    endBuying(null)
                } else {
                    endBuying(PlayAnswer.NoAnswer)
                }
            }
            BillingCode.ALREADY_OWNED -> readForBuyer()
            else -> endBuying(PlayAnswer.NoAnswer)
        }
        closeIfIdle()
    }

    /**
     * Play says it is owned already: the account's list is the answer to this purchase. A list without it (the Play
     * Store's cache not caught up yet) contradicts Play's own answer, so it is no answer and takes nothing away (P11.2).
     */
    private fun readForBuyer() {
        val buyer = buying?.onAnswer ?: return
        busy++
        endBuying(null)
        read(buyer, ownedSaid = true)
    }

    /** One read of the purchases, on a live connection; counted in [busy] already. */
    private fun read(onAnswer: (PlayAnswer) -> Unit, ownedSaid: Boolean = false) {
        val asOf = updates
        runCatching {
            link.queryPurchases { code, purchases ->
                val current = code == BillingCode.OK && asOf == updates
                if (current) acknowledge(purchases)
                val found = if (current) answerFrom(purchases) else PlayAnswer.NoAnswer
                val none = found is PlayAnswer.Ok && found.status == PlayStatus.NONE
                done(onAnswer, if (ownedSaid && none) PlayAnswer.NoAnswer else found)
            }
        }.onFailure { done(onAnswer, PlayAnswer.NoAnswer) }
    }

    private fun answerFrom(purchases: List<BillingPurchase>): PlayAnswer {
        val ours = purchases.filter { PRO_PRODUCT_ID in it.products }
        if (ours.isEmpty()) return PlayAnswer.Ok(PlayStatus.NONE)
        ours.firstOrNull { it.state == BillingState.PURCHASED }?.let { return listed(PlayStatus.OWNED, it) }
        ours.firstOrNull { it.state == BillingState.PENDING }?.let { return listed(PlayStatus.PENDING, it) }
        return PlayAnswer.NoAnswer // listed in a state Play does not name: neither given nor taken
    }

    private fun listed(status: PlayStatus, purchase: BillingPurchase): PlayAnswer =
        runCatching { PlayAnswer.Ok(status, hash(purchase.token.encodeToByteArray()).toList()) }
            .getOrDefault(PlayAnswer.NoAnswer)

    private fun acknowledge(purchases: List<BillingPurchase>) {
        for (p in purchases) {
            if (PRO_PRODUCT_ID !in p.products || p.state != BillingState.PURCHASED || p.acknowledged) continue
            busy++
            // A failure needs nothing here: the next check still sees it unacknowledged.
            runCatching { link.acknowledge(p.token) { finished() } }.onFailure { finished() }
        }
    }

    private fun endBuying(result: PlayAnswer?) {
        val ended = buying ?: return
        buying = null
        ended.cancelLimit?.invoke()
        ended.releaseGrace?.invoke()
        if (result != null) answer(ended.onAnswer, result)
        closeIfIdle()
    }

    private fun answer(to: (PlayAnswer) -> Unit, result: PlayAnswer) = deliver { to(result) }

    private fun done(to: (PlayAnswer) -> Unit, result: PlayAnswer) {
        answer(to, result)
        finished()
    }

    /** Runs [work] with whether there is a connection; [work] ends with [finished]. */
    private fun whenConnected(work: (Boolean) -> Unit) {
        busy++
        if (connected) {
            work(true)
            return
        }
        waiting += work
        if (connecting) return
        connecting = true
        opened = true
        runCatching { link.connect(::updated) { setUp(it == BillingCode.OK) } }.onFailure { setUp(false) }
    }

    private fun setUp(ok: Boolean) {
        connecting = false
        connected = ok
        val run = waiting.toList()
        waiting.clear()
        for (work in run) work(ok)
    }

    private fun finished() {
        busy--
        closeIfIdle()
    }

    private fun closeIfIdle() {
        if (!opened || busy > 0 || paywallOpen || buying != null) return
        opened = false
        connected = false
        connecting = false
        runCatching { link.close() }
    }

    companion object {
        /** As long as the purchase grace lasts. A purchase finished later is picked up at the next check. */
        const val PURCHASE_LIMIT_MS = com.cairnlabs.core.session.LockManager.MAX_PLAY_GRACE_MS
    }
}
