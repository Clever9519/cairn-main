package app.fl

import android.app.Application
import com.cairnlabs.core.pro.BillingLinkFactory

/** The release build's store is Google Play (null is the real link). The debug build has a pretend one. */
@Suppress("UNUSED_PARAMETER")
internal fun billingLinkFactory(app: Application): BillingLinkFactory? = null
