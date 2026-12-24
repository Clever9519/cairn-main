package com.cairnlabs.core.show

import android.content.Context
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.pro.AndroidProClock
import com.cairnlabs.core.pro.BillingCode
import com.cairnlabs.core.pro.BillingLink
import com.cairnlabs.core.pro.BillingPurchase
import com.cairnlabs.core.pro.BillingState
import com.cairnlabs.core.pro.PRO_PRODUCT_ID
import com.cairnlabs.core.pro.PlayStatus
import com.cairnlabs.core.pro.ProRules
import com.cairnlabs.core.pro.ProState
import com.cairnlabs.core.pro.ProStore

/**
 * `tools/show.sh pro=<state>`: the trial and Pro as they stand in one state, with a pretend store that never opens a
 * purchase screen and never connects anywhere. States: `trial` (6 days left), `last` (its last day), `ended`, `owned`,
 * `pending`, `noprice` (ended, Google Play cannot be reached) and `loading` (ended, Play never answers the price).
 */
class ShowPro(private val state: String) : BillingLink {

    init {
        require(state in setOf("trial", "last", "ended", "owned", "pending", "noprice", "loading")) { "pro=$state is not a state" }
    }

    /** The `pro` file as this state would have left it, before the app reads it. */
    fun prepare(context: Context, noBackup: VaultFileSystem) {
        val clock = AndroidProClock(context)
        val used = when (state) {
            "trial" -> ProRules.DAY_MS
            "last" -> ProRules.TRIAL_MS - ProRules.DAY_MS / 2
            else -> ProRules.TRIAL_MS
        }
        ProStore(noBackup).write(
            ProState(
                trialStartWall = clock.wallMs() - used,
                trialUsedMs = used,
                lastWall = clock.wallMs(),
                lastElapsed = clock.elapsedMs(),
                lastBoot = clock.bootCount(),
                playStatus = when (state) { "owned" -> PlayStatus.OWNED; "pending" -> PlayStatus.PENDING; else -> PlayStatus.NONE },
            ),
        )
    }

    private val up = state != "noprice"

    override fun connect(onUpdate: (BillingCode, List<BillingPurchase>) -> Unit, onConnected: (BillingCode) -> Unit) =
        onConnected(if (up) BillingCode.OK else BillingCode.FAILED)

    override fun queryPurchases(onResult: (BillingCode, List<BillingPurchase>) -> Unit) {
        val bought = when (state) { "owned" -> BillingState.PURCHASED; "pending" -> BillingState.PENDING; else -> null }
        onResult(BillingCode.OK, listOfNotNull(bought?.let { BillingPurchase(listOf(PRO_PRODUCT_ID), it, acknowledged = true, token = "show") }))
    }

    /** A made-up price in a currency of no country, so no picture passes for the real one. */
    override fun queryPrice(onResult: (String?) -> Unit) {
        if (state != "loading") onResult("XXX 00.00")
    }

    override fun launch(): BillingCode = BillingCode.FAILED

    override fun acknowledge(token: String, onResult: (BillingCode) -> Unit) = onResult(BillingCode.OK)

    override fun close() = Unit
}
