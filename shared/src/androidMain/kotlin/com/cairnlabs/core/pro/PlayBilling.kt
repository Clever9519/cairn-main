package com.cairnlabs.core.pro

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams

/**
 * Google Play Billing as a [BillingLink] (P11.1c). It talks to the Play Store app on the phone; the app opens no
 * connection for it (P11.1a). The logic is [PlayPurchases]'s, in commonMain: this only translates.
 *
 * Nothing about the owner is given to Play: no obfuscated account id and no profile id. One client per connection,
 * since a closed client cannot be used again. **Main thread only**; the library's callbacks are moved to it.
 *
 * @param activity the vault's Activity, to open the purchase screen over; null when there is none.
 */
class PlayBilling(
    context: Context,
    private val activity: () -> Activity?,
) : BillingLink {

    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var client: BillingClient? = null
    private var details: ProductDetails? = null

    override fun connect(onUpdate: (BillingCode, List<BillingPurchase>) -> Unit, onConnected: (BillingCode) -> Unit) {
        close()
        var made: BillingClient? = null
        val built = BillingClient.newBuilder(appContext)
            .setListener { result, purchases ->
                val list = purchases.orEmpty().map(::read)
                post(made) { onUpdate(code(result), list) }
            }
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .enableAutoServiceReconnection()
            .build()
        made = built
        client = built
        var answered = false // the library says so again after a reconnection of its own
        fun setUp(code: BillingCode) = post(built) {
            if (!answered) {
                answered = true
                onConnected(code)
            }
        }
        built.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) = setUp(code(result))

            override fun onBillingServiceDisconnected() = setUp(BillingCode.FAILED)
        })
    }

    override fun queryPurchases(onResult: (BillingCode, List<BillingPurchase>) -> Unit) {
        val c = client ?: return fail { onResult(BillingCode.FAILED, emptyList()) }
        val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
        c.queryPurchasesAsync(params) { result, purchases ->
            val list = purchases.map(::read)
            post(c) { onResult(code(result), list) }
        }
    }

    override fun queryPrice(onResult: (String?) -> Unit) {
        val c = client ?: return fail { onResult(null) }
        details?.let { known -> return fail { onResult(price(known)) } }
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(PRO_PRODUCT_ID)
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        c.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()) { result, found ->
            val mine = found.productDetailsList.firstOrNull { it.productId == PRO_PRODUCT_ID }
            post(c) {
                details = mine.takeIf { code(result) == BillingCode.OK }
                onResult(details?.let(::price))
            }
        }
    }

    override fun launch(): BillingCode {
        val c = client ?: return BillingCode.FAILED
        val over = activity() ?: return BillingCode.FAILED
        val what = details ?: return BillingCode.FAILED
        val item = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(what)
        what.oneTimePurchaseOfferDetails?.offerToken?.takeIf { it.isNotEmpty() }?.let { item.setOfferToken(it) }
        val params = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(item.build())).build()
        return code(c.launchBillingFlow(over, params))
    }

    override fun acknowledge(token: String, onResult: (BillingCode) -> Unit) {
        val c = client ?: return fail { onResult(BillingCode.FAILED) }
        c.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(token).build()) { result ->
            post(c) { onResult(code(result)) }
        }
    }

    override fun close() {
        val old = client ?: return
        client = null
        details = null
        runCatching { old.endConnection() }
    }

    /** On the main thread, and only while [of] is still the connection. */
    private fun post(of: BillingClient?, block: () -> Unit) {
        handler.post { if (of != null && client === of) block() }
    }

    private fun fail(block: () -> Unit) {
        handler.post(block)
    }

    private fun price(of: ProductDetails): String? = of.oneTimePurchaseOfferDetails?.formattedPrice

    private fun code(result: BillingResult): BillingCode = when (result.responseCode) {
        BillingClient.BillingResponseCode.OK -> BillingCode.OK
        BillingClient.BillingResponseCode.USER_CANCELED -> BillingCode.CANCELLED
        BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> BillingCode.ALREADY_OWNED
        else -> BillingCode.FAILED
    }

    private fun read(purchase: Purchase) = BillingPurchase(
        products = purchase.products,
        state = when (purchase.purchaseState) {
            Purchase.PurchaseState.PURCHASED -> BillingState.PURCHASED
            Purchase.PurchaseState.PENDING -> BillingState.PENDING
            else -> BillingState.OTHER
        },
        acknowledged = purchase.isAcknowledged,
        token = purchase.purchaseToken,
    )
}
