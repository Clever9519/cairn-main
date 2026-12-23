package app.fl.fakeplay

import com.cairnlabs.core.pro.BillingCode
import com.cairnlabs.core.pro.BillingLink
import com.cairnlabs.core.pro.BillingPurchase
import com.cairnlabs.core.pro.BillingState
import com.cairnlabs.core.pro.PRO_PRODUCT_ID

/**
 * A pretend Google Play for the **debug build only** (P11.4): the phone checks run without a Play track. It stands
 * below `PlayPurchases`, so the real connection, acknowledgement, grace and 300 s limit code runs.
 *
 * What it answers comes from a small text file, read at every call, so a check can change it while the app runs
 * (docs/TEST_PLAN.md "The fake store"). No network, no money, no Play. Plain Kotlin on purpose: the JVM tests of
 * `:shared` compile this file.
 *
 * @param read the file's text, "" when there is none.
 * @param post runs a task on the main thread, later.
 * @param openScreen opens another app's screen standing for Play's, and calls back when the app is back; false when
 * it could not.
 */
class FakePlayLink(
    private val read: () -> String,
    private val write: (String) -> Unit,
    private val post: (() -> Unit) -> Unit,
    private val openScreen: (onBack: () -> Unit) -> Boolean,
    private val log: (String) -> Unit = {},
) : BillingLink {

    private var onUpdate: ((BillingCode, List<BillingPurchase>) -> Unit)? = null

    /** Counts connections; a callback of an earlier one is dropped, as the real link drops it. */
    private var connection = 0

    private fun config() = FakePlayConfig.parse(read())

    private fun later(from: Int, task: () -> Unit) = post { if (from == connection) task() }

    override fun connect(onUpdate: (BillingCode, List<BillingPurchase>) -> Unit, onConnected: (BillingCode) -> Unit) {
        this.onUpdate = onUpdate
        val mine = ++connection
        val on = config().playOn
        log("connect play=$on")
        later(mine) { onConnected(if (on) BillingCode.OK else BillingCode.FAILED) }
    }

    override fun queryPurchases(onResult: (BillingCode, List<BillingPurchase>) -> Unit) {
        val now = config()
        log("queryPurchases account=${now.account}")
        later(connection) {
            if (!now.playOn) onResult(BillingCode.FAILED, emptyList()) else onResult(BillingCode.OK, now.purchases())
        }
    }

    override fun queryPrice(onResult: (String?) -> Unit) {
        val price = PRICE.takeIf { config().playOn }
        later(connection) { onResult(price) }
    }

    override fun launch(): BillingCode {
        val now = config()
        log("launch buy=${now.buy} screen=${now.screen} account=${now.account}")
        if (!now.playOn) return BillingCode.FAILED
        if (now.account == Account.OWNED) return BillingCode.ALREADY_OWNED
        val mine = connection
        if (!now.screen) {
            post { finishPurchase(mine) }
            return BillingCode.OK
        }
        return if (openScreen { finishPurchase(mine) }) BillingCode.OK else BillingCode.FAILED
    }

    /** The purchase screen closed: the account changes whether or not anyone still listens, as with Play. */
    private fun finishPurchase(from: Int) {
        val now = config()
        val after = when (now.buy) {
            Buy.OWNED -> now.copy(account = Account.OWNED, acknowledged = false)
            Buy.PENDING -> now.copy(account = Account.PENDING, acknowledged = false)
            Buy.CANCEL -> now
        }
        if (after != now) write(after.text())
        log("screen closed buy=${now.buy} listening=${from == connection}")
        if (from != connection) return
        if (now.buy == Buy.CANCEL) onUpdate?.invoke(BillingCode.CANCELLED, emptyList())
        else onUpdate?.invoke(BillingCode.OK, after.purchases())
    }

    override fun acknowledge(token: String, onResult: (BillingCode) -> Unit) {
        val now = config()
        log("acknowledge")
        if (now.playOn) write(now.copy(acknowledged = true).text())
        later(connection) { onResult(if (now.playOn) BillingCode.OK else BillingCode.FAILED) }
    }

    override fun close() {
        log("close")
        connection++
        onUpdate = null
    }

    enum class Buy { OWNED, PENDING, CANCEL }

    enum class Account { NONE, OWNED, PENDING }

    private fun FakePlayConfig.purchases(): List<BillingPurchase> = when (account) {
        Account.NONE -> emptyList()
        Account.OWNED -> listOf(purchase(BillingState.PURCHASED, acknowledged))
        Account.PENDING -> listOf(purchase(BillingState.PENDING, false))
    }

    private fun purchase(state: BillingState, acknowledged: Boolean) =
        BillingPurchase(listOf(PRO_PRODUCT_ID), state, acknowledged, TOKEN)

    /** One line per key, `key=value`; a missing or unknown value is the default. */
    data class FakePlayConfig(
        val playOn: Boolean = true,
        val buy: Buy = Buy.OWNED,
        val account: Account = Account.NONE,
        val screen: Boolean = false,
        val acknowledged: Boolean = false,
    ) {
        fun text(): String = "play=${if (playOn) "on" else "off"}\nbuy=${buy.name.lowercase()}\n" +
            "account=${account.name.lowercase()}\nscreen=${if (screen) "settings" else "none"}\nack=$acknowledged\n"

        companion object {
            fun parse(text: String): FakePlayConfig {
                val values = text.lineSequence().map { it.trim() }.filter { '=' in it }
                    .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
                return FakePlayConfig(
                    playOn = values["play"] != "off",
                    buy = Buy.entries.firstOrNull { it.name.lowercase() == values["buy"] } ?: Buy.OWNED,
                    account = Account.entries.firstOrNull { it.name.lowercase() == values["account"] } ?: Account.NONE,
                    screen = values["screen"] == "settings",
                    acknowledged = values["ack"] == "true",
                )
            }
        }
    }

    companion object {
        const val PRICE = "$30.00"
        private const val TOKEN = "debug-fake-token"
    }
}
